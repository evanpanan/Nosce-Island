'use strict';

(() => {
  const byId = id => document.getElementById(id);
  const origin = 'https://island.nosce.xyz';
  const params = new URLSearchParams(location.search);
  const field = byId('entry');
  const valid = value => /^[a-f0-9]{12}$/i.test(value || '');
  const link = code => origin + '/invite?invite=' + code;

  function parseEntry() {
    const raw = field.value.trim();
    if (valid(raw)) return raw.toLowerCase();
    try {
      const url = new URL(raw);
      const code = url.searchParams.get('invite');
      if (url.origin === origin && valid(code)) return code.toLowerCase();
    } catch { /* A partially entered link is not a code. */ }
    return null;
  }

  function readCode() {
    const code = parseEntry();
    if (!code) {
      byId('invalid').hidden = false;
      field.setAttribute('aria-invalid', 'true');
      field.focus();
    }
    return code;
  }

  function chooseSide(guest) {
    document.querySelectorAll('[data-host]').forEach(el => { el.hidden = guest; });
    document.querySelectorAll('[data-guest]').forEach(el => { el.hidden = !guest; });
  }

  function renderCode(code, guest) {
    chooseSide(guest);
    byId('ticket-title').hidden = true;
    byId('ticket-code').hidden = false;
    byId('compose').hidden = true;
    byId('invite-code').textContent = code;
    byId('share-card').hidden = guest;
    if (guest) {
      byId('activate').hidden = false;
      byId('open-island').href = 'nosceisland://invite/' + code;
      return;
    }
    byId('share-url').value = link(code);
    // Only encode the public referral URL. No remote QR service or device credentials.
    const qr = qrcode(0, 'M');
    qr.addData(link(code));
    qr.make();
    const size = qr.getModuleCount();
    const canvas = byId('qr');
    canvas.width = canvas.height = (size + 8) * 10;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#0c2932';
    for (let y = 0; y < size; y++) {
      for (let x = 0; x < size; x++) {
        if (qr.isDark(y, x)) ctx.fillRect((4 + x) * 10, (4 + y) * 10, 10, 10);
      }
    }
    byId('copy-link').focus({preventScroll:true});
  }

  function saveCard() {
    const canvas = document.createElement('canvas');
    canvas.width = 900;
    canvas.height = 1130;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#0c2932';
    ctx.fillRect(0, 0, 900, 1130);
    ctx.textAlign = 'center';
    ctx.fillStyle = '#fff';
    ctx.font = 'bold 62px sans-serif';
    ctx.fillText('Nosce Island', 450, 130);
    ctx.fillStyle = '#a8f6dc';
    ctx.font = '500 36px sans-serif';
    ctx.fillText(document.querySelector('meta[property="og:title"]').content, 450, 212, 790);
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(byId('qr'), 140, 270, 620, 620);
    ctx.fillStyle = '#fff';
    ctx.font = 'bold 52px monospace';
    ctx.fillText(byId('invite-code').textContent, 450, 990);
    ctx.fillStyle = '#b2cfcc';
    ctx.font = '32px sans-serif';
    ctx.fillText('island.nosce.xyz', 450, 1060);
    const anchor = document.createElement('a');
    anchor.download = 'Nosce-Island.png';
    anchor.href = canvas.toDataURL('image/png');
    anchor.click();
  }

  let timer;
  async function copy(el) {
    const notice = byId('notice');
    clearTimeout(timer);
    try {
      await navigator.clipboard.writeText(el.value || el.textContent);
      notice.textContent = byId('copied').content.textContent;
      timer = setTimeout(() => { notice.textContent = ''; }, 2400);
    } catch {
      if (el.select) el.select();
      else getSelection().selectAllChildren(el);
      notice.textContent = byId('manual').content.textContent;
    }
  }

  field.addEventListener('input', () => {
    byId('invalid').hidden = true;
    field.removeAttribute('aria-invalid');
  });
  byId('invite-form').addEventListener('submit', event => {
    event.preventDefault();
    const code = readCode();
    if (!code) return;
    if (params.has('join')) location.assign(location.pathname + '?invite=' + code);
    else renderCode(code, false);
  });
  byId('accept').addEventListener('click', () => {
    const code = parseEntry();
    if (code) location.assign(location.pathname + '?invite=' + code);
    else if (field.value.trim()) readCode();
    else location.assign(location.pathname + '?join=1');
  });
  byId('edit').addEventListener('click', () => {
    byId('ticket-title').hidden = false;
    byId('ticket-code').hidden = true;
    byId('share-card').hidden = true;
    byId('compose').hidden = false;
    byId('notice').textContent = '';
    field.select();
  });
  byId('copy-link').addEventListener('click', () => copy(byId('share-url')));
  byId('copy-code').addEventListener('click', () => copy(byId('invite-code')));
  byId('save').addEventListener('click', saveCard);
  if (navigator.share) {
    byId('share').hidden = false;
    byId('share').addEventListener('click', async () => {
      try {
        await navigator.share({title:'Nosce Island', url:byId('share-url').value});
      } catch (error) {
        if (error.name !== 'AbortError') await copy(byId('share-url'));
      }
    });
  }
  byId('mac-link').addEventListener('click', () => { byId('mac-note').hidden = false; });
  if (navigator.platform.startsWith('Mac') && navigator.maxTouchPoints < 2) {
    byId('platforms').prepend(byId('mac-link'));
    byId('mac-note').hidden = false;
  }
  if (params.has('invite')) {
    const code = params.get('invite');
    if (valid(code)) renderCode(code.toLowerCase(), true);
    else location.replace(location.pathname + '?join=1&invalid=1');
  } else if (params.has('join')) {
    chooseSide(true);
    byId('ticket-title').textContent = document.querySelector('#ticket-code [data-guest]').textContent;
    byId('invalid').hidden = !params.has('invalid');
  }
})();
