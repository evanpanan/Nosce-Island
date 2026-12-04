"""Public marketing pages and an explicit, credential-free release projection."""
import json
import re
from pathlib import Path
from urllib.parse import urlsplit
from fastapi import HTTPException
from fastapi.responses import FileResponse
from .plans import plan_catalog

PUBLIC = Path(__file__).with_name('public')
ASSETS = {'site.css': 'text/css', 'site.js': 'text/javascript', 'market-feed.js': 'text/javascript', 'mark.svg': 'image/svg+xml'}
ASSETS.update({f'asset-{symbol}.svg': 'image/svg+xml' for symbol in ('btc', 'eth', 'sol', 'bnb', 'xrp', 'doge', 'ada', 'avax', 'link', 'usdt', 'usdc', 'aapl', 'tsla', 'msft', 'googl', 'amzn', 'meta', 'nvda')})
ASSETS['asset-xmax.png'] = 'image/png'
CSP = ("default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
       "connect-src 'self' https://api.hyperliquid.xyz wss://api.hyperliquid.xyz; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")


def public_url(value):
    """Ignore invalid environment defaults as well as malformed stored links."""
    if not isinstance(value, str) or not value or len(value) > 1000:
        return None
    try:
        url = urlsplit(value)
        if url.scheme != 'https' or not url.hostname or url.username or url.password:
            return None
        if any(ord(char) <= 32 or char == '\\' for char in value):
            return None
        return value
    except ValueError:
        return None


def mac_release(path=None):
    """Only expose a verified, explicitly published release; never invent a download."""
    try:
        value = json.loads((path or (PUBLIC / 'mac-release.json')).read_text())
        prefix = 'https://github.com/evanpanan/Nosce-Island/releases/download/'
        if not isinstance(value, dict) or value.get('architectures') != ['arm64', 'x86_64']:
            return None
        if value.get('minimum_macos') != '14.0' or value.get('channel') != 'beta' or value.get('notarized') is not False:
            return None
        if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+-beta\.[0-9]+', value.get('version', '')):
            return None
        tag = 'mac-v' + value['version']
        expected = prefix + tag + '/Nosce-Island-' + value['version'] + '-mac-universal'
        if value.get('url') != expected + '.dmg' or value.get('zip_url') != expected + '.zip':
            return None
        if value.get('checksums_url') != prefix + tag + '/SHA256SUMS.txt':
            return None
        if not re.fullmatch(r'[a-f0-9]{64}', value.get('sha256', '')):
            return None
        return {key: value[key] for key in ('version', 'minimum_macos', 'architectures', 'channel', 'notarized', 'url', 'zip_url', 'checksums_url', 'sha256')}
    except (OSError, ValueError, TypeError, KeyError):
        return None


def mount_public_site(app, settings):
    @app.get('/', include_in_schema=False)
    async def website():
        return FileResponse(PUBLIC / 'index.html', media_type='text/html', headers={
            'Content-Security-Policy': CSP, 'Referrer-Policy': 'strict-origin-when-cross-origin',
            'Permissions-Policy': 'camera=(), microphone=(), geolocation=()',
        })

    @app.get('/site-assets/{name}', include_in_schema=False)
    async def asset(name: str):
        if name not in ASSETS:
            raise HTTPException(404, 'Asset not found')
        return FileResponse(PUBLIC / name, media_type=ASSETS[name], headers={
            'Cache-Control': 'public, max-age=3600', 'Content-Security-Policy': CSP,
        })

    @app.get('/api/public/plans', include_in_schema=False)
    async def plans():
        return plan_catalog()

    @app.get('/api/public/downloads', include_in_schema=False)
    async def downloads():
        # Never serialize Settings or operator configuration to a public visitor.
        return {
            'mac': mac_release(),
            'ios': public_url(settings.ios_download_url),
            'android': public_url(settings.android_download_url),
            'privacy': public_url(settings.privacy_url),
            'terms': public_url(settings.terms_url),
        }
