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
shutil.copyfile(SOURCE / 'index.html', OUTPUT / 'index.html')
for file in SOURCE.iterdir():
    if file.is_file() and file.suffix in {'.css', '.js', '.svg', '.png'}:
        shutil.copyfile(file, assets / file.name)
# Publish only the versioned, release-signed Android install package.
android = 'Nosce-Island-Android-0.1.0-beta.1.apk'
shutil.copyfile(SOURCE / android, assets / android)
spec = importlib.util.spec_from_file_location('public_release', ROOT / 'Server/nosce/public_release.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
release = module.mac_release()
if (SOURCE / 'mac-release.json').read_text().strip() != 'null' and release is None:
    raise ValueError('Invalid Mac release manifest; refusing to publish download links')
(assets / 'mac-release.json').write_text(json.dumps(release, ensure_ascii=False) + '\n')
print('Built public website and verified Mac metadata without database access')
