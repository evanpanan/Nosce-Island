"""Build only reviewed, credential-free website files for Vercel's static CDN."""
from pathlib import Path
import importlib.util
import json
import shutil

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'Server/nosce/public'
OUTPUT = ROOT / 'public'
OUTPUT.mkdir(exist_ok=True)
assets = OUTPUT / 'site-assets'
assets.mkdir(exist_ok=True)
shutil.copyfile(ROOT / 'Shared/us_listings.deflate', assets / 'us-listings.deflate')
for name in ('market_logo_index.json', 'market_logo_atlas.png'):
    shutil.copyfile(ROOT / 'Shared' / name, assets / name)

languages_spec = importlib.util.spec_from_file_location('website_languages', ROOT / 'Server/nosce/website_languages.py')
website_languages = importlib.util.module_from_spec(languages_spec)
languages_spec.loader.exec_module(website_languages)
for key in website_languages.ISSUER_ICONS:
    name = f'issuer-{key}.png'
    shutil.copyfile(ROOT / 'Shared/IssuerLogos' / name, assets / name)
for code in website_languages.LANGUAGES:
    folder = OUTPUT / code
    folder.mkdir(exist_ok=True)
    (folder / 'index.html').write_text(website_languages.render_home(code), encoding='utf-8')
(OUTPUT / 'index.html').write_text(website_languages.render_home(website_languages.SOURCE_LANGUAGE), encoding='utf-8')

shutil.copyfile(SOURCE / 'coin-logos.json', assets / 'coin-logos.json')
for file in SOURCE.iterdir():
    if file.is_file() and file.suffix in {'.css', '.js', '.svg', '.png'}:
        shutil.copyfile(file, assets / file.name)
spec = importlib.util.spec_from_file_location('public_release', ROOT / 'Server/nosce/public_release.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
release = module.mac_release()
if (SOURCE / 'mac-release.json').read_text().strip() != 'null' and release is None:
    raise ValueError('Invalid Mac release manifest; refusing to publish download links')
(assets / 'mac-release.json').write_text(json.dumps(release, ensure_ascii=False) + '\n')
android = module.android_release()
if android is None:
    raise ValueError('Invalid Android release manifest; refusing to publish download links')
android_name = Path(android['path']).name
shutil.copyfile(SOURCE / android_name, assets / android_name)
(assets / 'android-release.json').write_text(json.dumps(android, ensure_ascii=False) + '\n')
for code in ('', *website_languages.LANGUAGES):
    folder = OUTPUT / code / 'chart'
    folder.mkdir(exist_ok=True)
    (folder / 'index.html').write_text(website_languages.render_chart(code or website_languages.SOURCE_LANGUAGE), encoding='utf-8')
    folder = OUTPUT / code / 'invite'
    folder.mkdir(exist_ok=True)
    page = website_languages.render_invite(code or website_languages.SOURCE_LANGUAGE, android, release)
    (folder / 'index.html').write_text(page, encoding='utf-8')
print('Built all website languages and verified Mac and Android releases without database access')
