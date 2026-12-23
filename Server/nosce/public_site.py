"""Public marketing pages and an explicit, credential-free release projection."""
from pathlib import Path
from urllib.parse import urlsplit
from fastapi import HTTPException
from fastapi.responses import FileResponse, HTMLResponse
from .public_candles import mount_candles
from .market_rankings import mount_market_rankings
from .plans import plan_catalog
from .public_release import android_release, mac_release
from .website_languages import ISSUER_ICONS, LANGUAGES, SOURCE_LANGUAGE, render_home, render_invite, render_chart

PUBLIC = Path(__file__).with_name('public')
ASSETS = {'site.css': 'text/css', 'site.js': 'text/javascript', 'site-language.js': 'text/javascript', 'hero-texture.js': 'text/javascript', 'market-feed.js': 'text/javascript', 'mark.svg': 'image/svg+xml'}
ASSETS.update({f'asset-{symbol}.svg': 'image/svg+xml' for symbol in ('btc', 'eth', 'sol', 'hype', 'bnb', 'xrp', 'doge', 'ada', 'avax', 'link', 'usdt', 'usdc', 'aapl', 'tsla', 'msft', 'googl', 'amzn', 'meta', 'nvda')})
ASSETS.update({'upgrade.css': 'text/css', 'upgrade.js': 'text/javascript',
               'mobile-trend.css': 'text/css', 'mobile-trend.js': 'text/javascript',
               'demo-playback.js': 'text/javascript', 'widget-deck.js': 'text/javascript'})
ASSETS.update({'island-touch.png': 'image/png', 'island-tide.svg': 'image/svg+xml'})
ASSETS.update({'invite.css': 'text/css', 'invite.js': 'text/javascript',
               'invite-art.svg': 'image/svg+xml', 'qr.min.js': 'text/javascript'})
ASSETS.update({'session.css': 'text/css', 'session.js': 'text/javascript', 'nosce-owl.png': 'image/png'})
ASSETS.update({f'nosce-avatar-{name}.png': 'image/png' for name in ('coral', 'sage', 'mist', 'plum', 'sand', 'teal')})
ASSETS.update({'chart.css': 'text/css', 'chart.js': 'text/javascript',
               'coin-logos.json': 'application/json', 'coin-logos.png': 'image/png'})
SHARED_ASSETS = {
    **{f'issuer-{key}.png': (f'IssuerLogos/issuer-{key}.png', 'image/png') for key in ISSUER_ICONS},
    'us-listings.deflate': ('us_listings.deflate', 'application/octet-stream'),
    'market_logo_index.json': ('market_logo_index.json', 'application/json'),
    'market_logo_atlas.png': ('market_logo_atlas.png', 'image/png'),
}
ASSETS['mac-release.json'] = 'application/json'
for published in ('0.1.0-beta.1', '0.1.0-beta.4', '0.1.0-beta.14', '0.1.0-beta.15', '0.1.0-beta.16', '0.1.0-beta.18',
                  '0.1.0-beta.20', '0.1.0-beta.21', '0.1.0-beta.22', '0.1.0-beta.23', '0.1.0-beta.24', '0.1.0-beta.25',
                  '0.1.0-beta.26', '0.1.0-beta.27', '0.1.0-beta.28', '0.1.0-beta.29', '0.1.0-beta.30', '0.1.0-beta.31', '0.1.0-beta.32', '0.1.0-beta.33', '0.1.0-beta.34', '0.1.0-beta.35', '0.1.0-beta.36', '0.1.0-beta.37', '0.1.0-beta.38', '0.1.0-beta.39', '0.1.0-beta.40', '0.1.0-beta.41', '0.1.0-beta.42', '0.1.0-beta.43'):
    ASSETS[f'Nosce-Island-Android-{published}.apk'] = 'application/vnd.android.package-archive'
ANDROID_RELEASE = android_release()
if ANDROID_RELEASE:
    ASSETS['android-release.json'] = 'application/json'
    ASSETS[Path(ANDROID_RELEASE['path']).name] = 'application/vnd.android.package-archive'
CSP = ("default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: https://www.nosce.xyz/api/island/avatar; "
       "connect-src 'self' https://www.nosce.xyz/api/island/session https://api.hyperliquid.xyz wss://api.hyperliquid.xyz; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")


INVITE_CSP = CSP.replace("https://api.hyperliquid.xyz wss://api.hyperliquid.xyz",
                         "https://www.nosce.xyz/api/island/invitations")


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


def mount_public_site(app, settings):
    mount_market_rankings(app)
    mount_candles(app)

    def chart(locale):
        chart_csp = CSP.replace("connect-src 'self'", "connect-src 'self' https://www.nosce.xyz/api/island/watchlist https://fapi.binance.com/fapi/v1/klines")
        chart_csp = chart_csp.replace("img-src 'self'", "img-src 'self' https://images.financialmodelingprep.com/symbol/ https://app.hyperliquid.xyz/coins/ https://bin.bnbstatic.com/static/assets/logos/")
        async def show():
            return HTMLResponse(render_chart(locale), headers={'Content-Security-Policy': chart_csp})
        return show

    app.add_api_route('/chart/', chart(SOURCE_LANGUAGE), include_in_schema=False)
    for code in LANGUAGES:
        app.add_api_route(f'/{code}/chart/', chart(code), include_in_schema=False)

    def website(locale, invite=False):
        async def show():
            if invite:
                return HTMLResponse(render_invite(locale, ANDROID_RELEASE, mac_release()), headers={
                    'Content-Security-Policy': INVITE_CSP, 'Referrer-Policy': 'no-referrer',
                })
            return HTMLResponse(render_home(locale), headers={
                'Content-Security-Policy': CSP, 'Referrer-Policy': 'strict-origin-when-cross-origin',
                'Permissions-Policy': 'camera=(), microphone=(), geolocation=()',
            })
        return show

    app.add_api_route('/', website(SOURCE_LANGUAGE), include_in_schema=False, name='website')
    app.add_api_route('/invite', website(SOURCE_LANGUAGE, True), include_in_schema=False, name='invite')
    for code in LANGUAGES:
        app.add_api_route(f'/{code}/invite', website(code, True), include_in_schema=False, name=f'invite_{code}')
        app.add_api_route(f'/{code}/', website(code), include_in_schema=False, name=f'website_{code}')

    @app.get('/site-assets/{name}', include_in_schema=False)
    async def asset(name: str):
        if name in SHARED_ASSETS:
            filename, media_type = SHARED_ASSETS[name]
            return FileResponse(PUBLIC.parents[2] / 'Shared' / filename, media_type=media_type)
        if name not in ASSETS:
            raise HTTPException(404, 'Asset not found')
        return FileResponse(PUBLIC / name, media_type=ASSETS[name],
                            filename=name if name.endswith('.apk') else None, headers={
            'Cache-Control': 'no-store' if name == 'android-release.json' else 'public, max-age=3600',
            'Content-Security-Policy': CSP,
        })

    @app.get('/api/public/plans', include_in_schema=False)
    async def plans():
        return plan_catalog(nosce_available=settings.nosce_login_available)

    @app.get('/api/public/downloads', include_in_schema=False)
    async def downloads():
        # Never serialize Settings or operator configuration to a public visitor.
        android = public_url(settings.android_download_url)
        if settings.serverless and ANDROID_RELEASE:
            android = 'https://island.nosce.xyz' + ANDROID_RELEASE['path']
        return {
            'mac': mac_release(),
            'ios': public_url(settings.ios_download_url),
            'android': android,
            'privacy': public_url(settings.privacy_url),
            'terms': public_url(settings.terms_url),
        }
