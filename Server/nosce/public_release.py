"""Credential-free release metadata shared by FastAPI and the static CDN build."""
from hashlib import sha256
import json
import re
from pathlib import Path

PUBLIC = Path(__file__).with_name("public")

def mac_release(path=None):
    """Only expose a verified, explicitly published release; never invent a download."""
    try:
        value = json.loads((path or (PUBLIC / 'mac-release.json')).read_text())
        prefix = 'https://github.com/evanpanan/Nosce-Island/releases/download/'
        if not isinstance(value, dict) or value.get('architectures') != ['arm64', 'x86_64']:
            return None
        if value.get('minimum_macos') not in ('13.0', '14.0') or value.get('channel') != 'beta' or value.get('notarized') is not False:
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
        release = {key: value[key] for key in ('version', 'minimum_macos', 'architectures', 'channel', 'notarized', 'url', 'zip_url', 'checksums_url', 'sha256')}
        if 'zip_sha256' in value:
            if not re.fullmatch(r'[a-f0-9]{64}', value['zip_sha256']):
                return None
            release['zip_sha256'] = value['zip_sha256']
        return release
    except (OSError, ValueError, TypeError, KeyError):
        return None


def android_release(path=None):
    """Expose only the signed, versioned APK present in the published assets."""
    try:
        manifest = path or PUBLIC / 'android-release.json'
        value = json.loads(manifest.read_text())
        version = value['version']
        code = value['version_code']
        if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+-beta\.[0-9]+', version):
            return None
        if type(code) is not int or code <= 0:
            return None
        name = f'Nosce-Island-Android-{version}.apk'
        if value['path'] != f'/site-assets/{name}' or not re.fullmatch(r'[a-f0-9]{64}', value['sha256']):
            return None
        if sha256((manifest.parent / name).read_bytes()).hexdigest() != value['sha256']:
            return None
        release = {key: value[key] for key in ('version', 'version_code', 'path', 'sha256')}
        notes = value.get('notes')
        if isinstance(notes, list):
            release['notes'] = _release_notes(notes)
        translations = value.get('notes_i18n')
        if isinstance(translations, dict):
            release['notes_i18n'] = {language: _release_notes(translations[language])
                                     for language in ('en', 'fr', 'ko', 'es')
                                     if isinstance(translations.get(language), list)}
        return release
    except (OSError, ValueError, TypeError, KeyError):
        return None

def _release_notes(notes):
    return [note.strip() for note in notes
            if isinstance(note, str) and 0 < len(note.strip()) <= 160][:5]
