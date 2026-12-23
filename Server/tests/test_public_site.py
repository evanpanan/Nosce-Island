from dataclasses import replace
from hashlib import sha256
from types import SimpleNamespace
import re
from fastapi.testclient import TestClient
from nosce.main import create_app
from nosce.database import Store
from nosce.operator_settings import RuntimeSettings
from nosce.public_release import android_release
from nosce.website_languages import ISSUER_ICONS
from nosce.public_site import public_url, mac_release
from test_commerce import cfg


def test_public_home_assets_and_live_downloads_are_separate_from_admin(tmp_path):
    settings = replace(cfg(tmp_path), alpaca_secret='never-public-fixture')
    store = Store(':memory:', settings.token_key)
    app = create_app(settings, injected_store=store, run_workers=False)
    with TestClient(app) as client:
        home = client.get('/')
        assert home.status_code == 200 and '菜单栏里的' in home.text
        assert home.text.index('id="mac"') < home.text.index('id="phone"')
        assert 'class="nav-download" href="#download"' in home.text
        assert 'class="nav-download-full">下载 Island</span>' in home.text
        assert 'id="android-phone-download" class="button primary" href="#android-download-card">下载 Android 测试版' in home.text
        assert 'id="invite-benefits"' in home.text
        assert 'href="/zh/invite"' in home.text
        assert '其他设备需分别邀请' in home.text and '会员到期后仍可使用' in home.text
        invite = client.get('/invite?invite=012345abcdef')
        assert invite.status_code == 200 and '012345abcdef' not in invite.text
        assert invite.headers['Referrer-Policy'] == 'no-referrer'
        assert 'id="open-island"' in invite.text and 'id="invite-code"' in invite.text
        for asset in ['invite-art.svg', 'invite.js', 'qr.min.js', 'invite.css']:
            assert client.get('/site-assets/' + asset).status_code == 200
        assert 'demo-checkout' not in home.text and '$30' not in home.text
        assert 'iPhone 版暂未开放' in home.text
        assert 'iOS 下载准备中' in home.text
        assert 'data-phone-mode="android"' in home.text
        assert 'data-android-asset="BTC"' in home.text
        assert '下载 Android 测试版' in home.text
        assert re.search(r'<script src="/site-assets/hero-texture\.js\?v=\d+" defer></script>', home.text)
        assert home.text.index('id="phone-demo-screen"') < home.text.index('class="phone-mode-switch"')
        assert 'aria-pressed="true">灵动岛</button>' in home.text
        assert 'aria-pressed="false">悬浮窗</button>' in home.text
        assert 'href="/admin"' not in home.text
        assert not home.history and 'Location' not in home.headers
        assert "script-src 'self'" in home.headers['Content-Security-Policy']
        assert "wss://api.hyperliquid.xyz" in home.headers['Content-Security-Policy']
        for name in ['site.css', 'site.js', 'site-language.js', 'hero-texture.js', 'market-feed.js', 'mark.svg', 'island-touch.png', 'island-tide.svg', 'asset-btc.svg', 'asset-eth.svg', 'asset-sol.svg', 'asset-nvda.svg']:
            response = client.get('/site-assets/' + name)
            assert response.status_code == 200
            assert 'public, max-age=' in response.headers['Cache-Control']
        for name in ('market_logo_atlas.png', 'market_logo_index.json', 'coin-logos.json', 'coin-logos.png', 'asset-hype.svg'):
            assert client.get('/site-assets/' + name).status_code == 200
        chart = client.get('/zh/chart/').text
        assert ISSUER_ICONS
        for key in ISSUER_ICONS:
            assert key in chart
            logo = client.get(f'/site-assets/issuer-{key}.png')
            assert logo.status_code == 200 and logo.content.startswith(b'\x89PNG')
        release = android_release()
        assert release is not None
        path = release['path']
        assert f'href="{path}"' in home.text
        assert f'>{release["version"]}<' in home.text
        apk = client.get(path)
        assert apk.status_code == 200
        assert apk.headers['content-type'] == 'application/vnd.android.package-archive'
        assert 'attachment' in apk.headers['content-disposition']
        assert apk.content.startswith(b'PK')
        manifest = client.get('/site-assets/android-release.json')
        assert manifest.status_code == 200
        assert manifest.headers['Cache-Control'] == 'no-store'
        assert manifest.json() == release
        assert release['sha256'] == sha256(apk.content).hexdigest()
        assert client.get('/site-assets/config.py').status_code == 404
        assert client.get('/admin').status_code == 200
        assert client.get('/api/public/downloads').json() == dict(mac=mac_release(), ios=None, android=None, privacy=None, terms=None)
        runtime = RuntimeSettings(settings, store)
        result = runtime.save({'ios_download_url':'https://testflight.apple.com/join/fixture',
                              'android_download_url':'https://example.com/app.apk',
                              'privacy_url':'https://example.com/privacy'},0,[])
        public = client.get('/api/public/downloads')
        assert public.json()['ios'] == 'https://testflight.apple.com/join/fixture'
        assert set(public.json()) == {'mac','ios','android','privacy','terms'}
        assert 'never-public-fixture' not in public.text
        assert 'no-store' in public.headers['Cache-Control']
        runtime.save({'ios_download_url':''}, result['revision'], [])
        assert client.get('/api/public/downloads').json()['ios'] is None


def test_localized_home_pages_have_static_copy_and_shared_downloads(tmp_path):
    settings = cfg(tmp_path)
    app = create_app(settings, injected_store=Store(':memory:', settings.token_key), run_workers=False)
    release = android_release()
    with TestClient(app) as client:
        for code, locale, downloads in [
            ('en', 'en-US', 'Downloads and compatibility'),
            ('zh', 'zh-CN', '下载与兼容性'),
            ('fr', 'fr-FR', 'Téléchargements et compatibilité'),
            ('ko', 'ko-KR', '다운로드 및 호환성'),
            ('es', 'es-ES', 'Descargas y compatibilidad'),
        ]:
            response = client.get(f'/{code}/')
            assert response.status_code == 200
            assert f'<html lang="{locale}">' in response.text
            assert f'id="download-title">{downloads}</h2>' in response.text
            assert f'href="{release["path"]}" download' in response.text
            assert f'rel="canonical" href="https://island.nosce.xyz/{code}/"' in response.text
            assert response.text.count('rel="alternate" hreflang=') == 6
            assert f'id="invite-benefits" href="/{code}/invite"' in response.text
            invite = client.get(f'/{code}/invite')
            assert f'<html lang="{locale}">' in invite.text
            assert f'href="{release["path"]}" download' in invite.text
            assert f'href="{mac_release()["url"]}"' in invite.text
            steps = invite.text.split('id="open-island"', 1)[1].split('</p>', 1)[0]
            assert 'Telegram' in steps and '24' in steps
            assert '好友无需登录' not in invite.text and 'No sign-in needed' not in invite.text
            assert 'id="invite-form"' in invite.text and 'id="qr"' in invite.text
            assert "script-src 'self'" in response.headers['Content-Security-Policy']


def test_public_links_ignore_unsafe_values():
    for value in ['',None,'http://example.com/a','javascript:alert(1)',
                  'https://user:pass@example.com','https://example.com/\nfoo',
                  'https://example.com\\@evil.test','https://[bad']:
        assert public_url(value) is None
    assert public_url('https://example.com/download?a=1') == 'https://example.com/download?a=1'


def test_mac_download_manifest_fails_closed_and_preserves_intel(tmp_path):
    import json
    target = tmp_path / 'mac-release.json'
    assert mac_release(target) is None
    target.write_text('null')
    assert mac_release(target) is None
    version = '0.9.0-beta.1'
    root = 'https://github.com/evanpanan/Nosce-Island/releases/download/mac-v' + version + '/'
    valid = dict(version=version, minimum_macos='14.0', architectures=['arm64','x86_64'], channel='beta', notarized=False,
                 url=root+'Nosce-Island-'+version+'-mac-universal.dmg', zip_url=root+'Nosce-Island-'+version+'-mac-universal.zip',
                 checksums_url=root+'SHA256SUMS.txt', sha256='a'*64)
    target.write_text(json.dumps(valid))
    assert mac_release(target) == valid
    valid_ventura = dict(valid, minimum_macos='13.0')
    target.write_text(json.dumps(valid_ventura))
    assert mac_release(target) == valid_ventura
    with_update = dict(valid_ventura, zip_sha256='b' * 64)
    target.write_text(json.dumps(with_update))
    assert mac_release(target) == with_update
    for bad in [dict(valid, zip_sha256='invalid'), dict(valid, minimum_macos='12.0'), dict(valid, architectures=['arm64']), dict(valid, url='https://example.com/app.dmg'),
                dict(valid, notarized=True), dict(valid, sha256='not-a-checksum'), dict(valid, url=valid['url']+'?token=private')]:
        target.write_text(json.dumps(bad))
        assert mac_release(target) is None


def test_cdn_website_build_never_opens_database(tmp_path):
    import json
    import subprocess
    import sys
    from pathlib import Path
    root = Path(__file__).resolve().parents[2]
    # Invalid database/auth settings must not affect the public CDN build.
    import os
    environment = dict(os.environ, DATABASE_URL='postgresql://unreachable.invalid:5432/missing', TOKEN_ENCRYPTION_KEY='invalid')
    subprocess.run([sys.executable, str(root / 'Scripts/build-public-site.py')], cwd=root, env=environment, check=True, timeout=10)
    assert (root / 'public/index.html').is_file()
    data = json.loads((root / 'public/site-assets/mac-release.json').read_text())
    assert data is None or data['architectures'] == ['arm64','x86_64']
    published = json.loads((root / 'Server/nosce/public/mac-release.json').read_text())
    if published and 'zip_sha256' in published:
        assert data['zip_sha256'] == published['zip_sha256']
    assert not (root / 'public/site-assets/admin.html').exists()
    assert not (root / 'public/site-assets/config.py').exists()


def test_serverless_downloads_avoid_db_even_when_configured(tmp_path, monkeypatch):
    settings = replace(cfg(tmp_path), database='postgresql://offline.invalid/island', serverless=True,
                       privacy_url='https://example.org/privacy', terms_url='javascript:invalid')
    store = Store(':memory:', settings.token_key)
    app = create_app(settings, injected_store=store)

    def unavailable(*args, **kwargs):
        raise AssertionError('downloads must not query the database')

    monkeypatch.setattr(store, 'db', SimpleNamespace(request_session=unavailable, close=store.db.close))
    monkeypatch.setattr(store, 'get_cache', unavailable)
    with TestClient(app) as client:
        response = client.get('/api/public/downloads')
        assert response.status_code == 200
        assert response.json() == dict(mac=mac_release(), ios=None,
                                       android='https://island.nosce.xyz' + android_release()['path'],
                                       privacy='https://example.org/privacy', terms=None)
