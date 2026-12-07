"""PostgreSQL persistence for Vercel. SQL here adapts the existing, bounded SQLite query set.
No local database or process-global connection is used in serverless deployments.
"""
from contextvars import ContextVar
from contextlib import contextmanager, asynccontextmanager
import asyncio
import re
import logging
import threading
from urllib.parse import urlsplit
import sqlite3
import time
import psycopg
from psycopg.rows import dict_row

log = logging.getLogger("nosce.database")


class DatabaseUnavailable(RuntimeError):
    pass


class Row(dict):
    def __getitem__(self,key):
        return list(self.values())[key] if isinstance(key,int) else super().__getitem__(key)


class Result:
    def __init__(self,rows): self.rows=rows
    def fetchone(self): return self.rows[0] if self.rows else None
    def fetchall(self): return self.rows
    def __iter__(self): return iter(self.rows)


def translate(query):
    query=query.strip().rstrip(";")
    query=re.sub(r"\bINSERT OR IGNORE INTO\b","INSERT INTO",query,flags=re.I) + (" ON CONFLICT DO NOTHING" if re.search(r"\bINSERT OR IGNORE\b",query,re.I) else "")
    if re.search(r"INSERT OR REPLACE INTO reconciliations",query,re.I):
        query=re.sub("INSERT OR REPLACE","INSERT",query,flags=re.I)+" ON CONFLICT(original_id) DO UPDATE SET checked=excluded.checked"
    elif re.search(r"INSERT OR REPLACE INTO limits",query,re.I):
        query=re.sub("INSERT OR REPLACE","INSERT",query,flags=re.I)+" ON CONFLICT(key) DO UPDATE SET bucket=excluded.bucket,count=excluded.count,updated=excluded.updated"
    query=query.replace("max(created,last_seen)","greatest(created,last_seen)")
    # Preserve JSON API camel-case aliases under PostgreSQL's case-folding rules.
    query=re.sub(r"\bAS ([a-zA-Z_][a-zA-Z_0-9]*)",lambda m:'AS "'+m[1]+'"' if any(c.isupper() for c in m[1]) and any(c.islower() for c in m[1]) else m[0],query)
    return query.replace("%","%%").replace("?","%s")


class PostgresDB:
    def __init__(self,url):
        self.url=url
        self.timing=ContextVar("nosce_db_timing_"+str(id(self)),default=None)
        self.current=ContextVar("nosce_postgres_"+str(id(self)),default=None)
        endpoint = urlsplit(url)
        self.host = endpoint.hostname or "unknown"
        self.port = endpoint.port or 5432
        shared_pooler = self.host.endswith(".pooler.supabase.com")
        self.pool_fallback = shared_pooler and self.port == 6543
        project = re.fullmatch(r"postgres\.([a-z0-9]{20})", endpoint.username or "") if shared_pooler else None
        self.supabase_project = project.group(1) if project else "-"
        self.preferred_port = None
        self.schema = None
        self.schema_lock = threading.Lock()

    def configure_schema(self, *schema):
        self.schema = schema

    def ensure_schema(self):
        if self.schema is None:
            return
        with self.schema_lock:
            if self.schema is not None:
                self.initialize(*self.schema)
                self.schema = None

    def connect(self):
        preferred = self.preferred_port
        alternate = (None if preferred == 5432 else 5432) if self.pool_fallback else preferred
        for attempt, port in enumerate((preferred, alternate)):
            options = dict(autocommit=True, row_factory=dict_row, connect_timeout=3, prepare_threshold=None)
            if port is not None:
                options["port"] = port
            try:
                connection = psycopg.connect(self.url, **options)
            except psycopg.OperationalError as error:
                if attempt or (self.pool_fallback and not isinstance(error, psycopg.errors.ConnectionTimeout)):
                    log.warning(
                        "PostgreSQL connection unavailable (%s), host=%s, port=%s, supabase_project=%s",
                        type(error).__name__, self.host, port or self.port, self.supabase_project,
                    )
                    raise DatabaseUnavailable("Database temporarily unavailable") from None
                time.sleep(0.05)
            else:
                self.preferred_port = port
                return connection

    @asynccontextmanager
    async def request_session(self,metrics):
        start=time.perf_counter()
        connection=await asyncio.to_thread(self.connect)
        metrics['connect_ms']=(time.perf_counter()-start)*1000
        token=self.current.set(connection);timing=self.timing.set(metrics)
        try:
            await asyncio.to_thread(self.ensure_schema)
            yield connection
        finally:
            self.current.reset(token);self.timing.reset(timing)
            await asyncio.to_thread(connection.close)

    @contextmanager
    def session(self):
        if self.current.get() is not None:
            yield self.current.get();return
        connection=self.connect()
        with connection:
            token=self.current.set(connection)
            try: yield connection
            finally:self.current.reset(token)

    @contextmanager
    def atomic(self):
        with self.session() as connection:
            with connection.transaction():
                # Bound synchronous critical sections only, never hold this across provider network calls.
                connection.execute("SELECT pg_advisory_xact_lock(1948736201)")
                yield

    def execute(self,query,params=()):
        start=time.perf_counter()
        try:
            with self.session() as connection:
                cursor=connection.execute(translate(query),params)
                return Result([Row(row) for row in cursor.fetchall()] if cursor.description else [])
        except psycopg.IntegrityError as error:
            raise sqlite3.IntegrityError("Database constraint violation") from error
        finally:
            metrics=self.timing.get()
            if metrics is not None:
                metrics['query_ms']=metrics.get('query_ms',0)+(time.perf_counter()-start)*1000
                metrics['queries']=metrics.get('queries',0)+1

    def initialize(self,schema,indexes=(),feedback_schema="",benefits_schema=""):
        with self.atomic():
            self.execute("CREATE TABLE IF NOT EXISTS schema_version(version INTEGER PRIMARY KEY)")
            if not self.execute("SELECT version FROM schema_version WHERE version=1").fetchone():
                for statement in schema.split(";"):
                    statement=statement.strip()
                    if not statement or statement.startswith("PRAGMA"):continue
                    statement=re.sub(r"\bBLOB\b","BYTEA",statement)
                    statement=re.sub(r"\bREAL\b","DOUBLE PRECISION",statement)
                    statement=statement.replace("audit(id INTEGER PRIMARY KEY","audit(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY")
                    self.execute(statement)
                self.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS app_store_hash TEXT")
                self.execute("CREATE UNIQUE INDEX IF NOT EXISTS app_store_identity ON users(app_store_hash)")
                self.execute("ALTER TABLE installs ADD COLUMN IF NOT EXISTS user_id TEXT")
                self.execute("ALTER TABLE installs ADD COLUMN IF NOT EXISTS last_seen DOUBLE PRECISION NOT NULL DEFAULT 0")
                self.execute("CREATE TABLE IF NOT EXISTS runtime_cache(key TEXT PRIMARY KEY,payload TEXT NOT NULL,updated DOUBLE PRECISION NOT NULL)")
                self.execute("INSERT INTO schema_version VALUES(1)")
            if not self.execute("SELECT version FROM schema_version WHERE version=2").fetchone():
                for statement in indexes:self.execute(statement)
                self.execute("INSERT INTO schema_version VALUES(2)")

            if feedback_schema and not self.execute("SELECT version FROM schema_version WHERE version=3").fetchone():
                for statement in feedback_schema.split(";"):
                    if statement.strip():
                        self.execute(statement)
                self.execute("INSERT INTO schema_version VALUES(3)")
            if benefits_schema and not self.execute("SELECT version FROM schema_version WHERE version=4").fetchone():
                for statement in benefits_schema.split(";"):
                    if statement.strip():
                        self.execute(re.sub(r"\bREAL\b","DOUBLE PRECISION",re.sub(r"\bBLOB\b","BYTEA",statement)))
                self.execute("INSERT INTO schema_version VALUES(4)")

    def close(self): pass
