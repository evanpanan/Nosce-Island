"""Render the marketing site as crawlable pages using one HTML template."""
import csv
from functools import lru_cache
from html import escape, unescape
from html.parser import HTMLParser
import json
from pathlib import Path
import re

PUBLIC = Path(__file__).with_name('public')
ORIGIN = 'https://island.nosce.xyz'
# Follow the order and labels shown in NOSCE's primary language menu.
LANGUAGES = {
    'en': ('en-US', 'English'),
    'zh': ('zh-CN', '简体中文'),
    'fr': ('fr-FR', 'Français'),
    'ko': ('ko-KR', '한국어'),
    'es': ('es-ES', 'Español'),
}
SOURCE_LANGUAGE = 'zh'
TRANSLATED_FIELDS = tuple(code for code in LANGUAGES if code != SOURCE_LANGUAGE)
ATTRIBUTES = re.compile(r'(\b(?:aria-label|title|content)=")([^"]*)(")')
HAN = re.compile(r'[\u3400-\u9fff]')
# Browser-managed states share the catalog with their static equivalents.
SCRIPT_MESSAGES = re.compile(r"\bcopy\('([^']+)'")

@lru_cache(maxsize=1)
def catalog():
    messages = {code: {} for code in LANGUAGES}
    with Path(__file__).with_name('website-copy.tsv').open(encoding='utf-8', newline='') as file:
        for source, *translations in csv.reader(file, delimiter='\t'):
            if source in messages[SOURCE_LANGUAGE] or len(translations) != len(TRANSLATED_FIELDS) or not all(translations):
                raise ValueError(f'Incomplete or duplicate website copy: {source}')
            messages[SOURCE_LANGUAGE][source] = source
            for code, translation in zip(TRANSLATED_FIELDS, translations):
                if set(re.findall(r'\{\d+\}', source)) != set(re.findall(r'\{\d+\}', translation)):
                    raise ValueError(f'Website copy placeholder mismatch ({code}): {source}')
                messages[code][source] = translation
    return messages

class LocalizedHTML(HTMLParser):
    def __init__(self, messages):
        super().__init__(convert_charrefs=False)
        self.messages = messages
        self.parts = []

    def translate(self, value):
        key = value.strip()
        if not HAN.search(key):
            return value
        if key not in self.messages:
            raise ValueError(f'Missing website translation: {key}')
        start = len(value) - len(value.lstrip())
        end = len(value.rstrip())
        return value[:start] + self.messages[key] + value[end:]

    def handle_starttag(self, tag, attributes):
        def translate_attribute(match):
            value = unescape(match[2])
            return match[1] + escape(self.translate(value), quote=True) + match[3] if HAN.search(value) else match[0]
        self.parts.append(ATTRIBUTES.sub(translate_attribute, self.get_starttag_text()))

    handle_startendtag = handle_starttag

    def handle_endtag(self, tag):
        self.parts.append(f'</{tag}>')

    def handle_data(self, value):
        self.parts.append(escape(self.translate(value), quote=False) if HAN.search(value) else value)

    def handle_comment(self, value):
        self.parts.append(f'<!--{value}-->')

    def handle_entityref(self, name):
        self.parts.append(f'&{name};')

    def handle_charref(self, name):
        self.parts.append(f'&#{name};')

    def handle_decl(self, declaration):
        self.parts.append(f'<!{declaration}>')

def site_template(name):
    html = (PUBLIC / name).read_text(encoding='utf-8')
    return html.replace('<!-- SITE_ACCOUNT -->', (PUBLIC / 'account.html').read_text(encoding='utf-8'))


def language_menu(code, label, page=''):
    native = LANGUAGES[code][1]
    links = []
    for key, (locale, name) in LANGUAGES.items():
        current = ' aria-current="page"' if key == code else ''
        links.append(f'<li><a href="/{key}/{page}" lang="{locale}" hreflang="{locale}"{current}>{name}</a></li>')
    return (f'<details class="site-languages"><summary aria-label="{escape(label + " · " + native, quote=True)}">'
            '<svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round">'
            '<circle cx="12" cy="12" r="9"/><path d="M3 12h18"/><ellipse cx="12" cy="12" rx="4" ry="9"/></svg>'
            f'</summary><ul aria-label="{escape(label, quote=True)}">{"".join(links)}</ul></details>')


def language_links(code):
    links = [f'<link rel="canonical" href="{ORIGIN}/{code}/">']
    links.extend(f'<link rel="alternate" hreflang="{locale}" href="{ORIGIN}/{key}/">'
                 for key, (locale, _) in LANGUAGES.items())
    links.append(f'<link rel="alternate" hreflang="x-default" href="{ORIGIN}/">')
    return '\n'.join(links)

@lru_cache(maxsize=len(LANGUAGES))
def render_home(code):
    locale = LANGUAGES[code][0]
    messages = catalog()[code]
    renderer = LocalizedHTML(messages)
    renderer.feed(site_template('index.html'))
    renderer.close()
    output = ''.join(renderer.parts)
    script_messages = set(SCRIPT_MESSAGES.findall((PUBLIC / 'site.js').read_text(encoding='utf-8')))
    localized = {message: messages[message] for message in sorted(script_messages)} if code != SOURCE_LANGUAGE else {}
    return (output.replace('href="/chart/"', f'href="/{code}/chart/"').replace('<html lang="zh-CN">', f'<html lang="{locale}">', 1)
            .replace('<!-- SITE_LANGUAGE_MENU -->', language_menu(code, messages['语言']))
            .replace('<!-- SITE_LOCALIZED_METADATA -->', language_links(code))
            .replace('href="/invite"', f'href="/{code}/invite"')
            .replace('<!-- SITE_LOCALIZED_STRINGS -->', f'<template id="site-copy">{escape(json.dumps(localized, ensure_ascii=False), quote=False)}</template>')
            .replace('support.apple.com/zh-cn/102445', f'support.apple.com/{locale.lower()}/102445'))

def render_invite(code, android, mac):
    """Use the same validated downloads as the home page, without requiring a database."""
    messages = catalog()[code]
    renderer = LocalizedHTML(messages)
    renderer.feed(site_template('invite.html'))
    renderer.close()
    return (''.join(renderer.parts)
            .replace('<html lang="zh-CN">', f'<html lang="{LANGUAGES[code][0]}">', 1)
            .replace('<!-- SITE_LANGUAGE_MENU -->', language_menu(code, messages['语言'], 'invite'))
            .replace('href="/"', f'href="/{code}/"')
            .replace('href="/#download"', f'href="/{code}/#download"')
            .replace('href="/invite"', f'href="/{code}/invite"')
            .replace('<!-- INVITE_ART -->', (PUBLIC / 'invite-art.svg').read_text(encoding='utf-8').strip())
            .replace('ANDROID_URL', escape(android['path']) if android else f'/{code}/#download')
            .replace('MAC_URL', escape(mac['url']) if mac else f'/{code}/#download'))

# Issuer artwork is keyed by the first 24 hex characters of SHA-256(market:ticker).
ISSUER_ICONS = tuple(sorted(path.stem[7:] for path in (PUBLIC.parents[2] / 'Shared/IssuerLogos').glob('issuer-*.png')
                            if re.fullmatch(r'issuer-[0-9a-f]{24}', path.stem)))


@lru_cache(maxsize=len(LANGUAGES))
def render_chart(code):
    messages = catalog()[code]
    renderer = LocalizedHTML(messages)
    renderer.feed(site_template('chart.html'))
    renderer.close()
    return (''.join(renderer.parts)
            .replace('<html lang="zh-CN">', f'<html lang="{LANGUAGES[code][0]}">')
            .replace('ISSUER_ICONS', ' '.join(ISSUER_ICONS))
            .replace('<!-- SITE_LANGUAGE_MENU -->', language_menu(code, messages['语言'], 'chart/'))
            .replace('href="/invite"', f'href="/{code}/invite"')
            .replace('href="/"', f'href="/{code}/"')
            .replace('href="/#download"', f'href="/{code}/#download"'))
