'use strict';

(() => {
  const byId = id => document.getElementById(id);
  const origin = 'https://island.nosce.xyz';
  const field = byId('entry');
  const ticket = byId('ticket');
  const poster = byId('poster');
  const art = document.querySelector('.invite-art');
  const reduced = matchMedia('(prefers-reduced-motion: reduce)');
  const title = byId('ticket-title').textContent;
  const valid = value => /^[a-f0-9]{12}$/i.test(value || '');
  const link = code => origin + '/invite?invite=' + code;
  let guest = false;
  let lookup;
  let automatic = false;
  let selectedCode = null;

  // The illustration can be replayed without disturbing the form or the QR code.
  function replay(flightOnly = false) {
    if (reduced.matches) return;
    for (const animation of art.getAnimations({subtree:true})) {
      if (animation.effect.getTiming().iterations !== 1) continue;
      if (flightOnly && !animation.effect.target.matches('.plane,.flight-path')) continue;
      animation.currentTime = 0;
    }
  }
  function syncMotion() {
    art.disabled = reduced.matches;
    if (reduced.matches) ticket.getAnimations({subtree:true}).forEach(a => a.cancel());
  }
  syncMotion();
  reduced.addEventListener('change', syncMotion);
  art.addEventListener('click', () => replay());
  if ('IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => {
      art.classList.toggle('resting', !entry.isIntersecting);
    }).observe(art);
  }

  function parseEntry() {
    const raw = field.value.trim();
    if (valid(raw)) return raw.toLowerCase();
    try {
      const url = new URL(raw);
      const code = url.searchParams.get('invite');
      if (url.origin === origin && valid(code)) return code.toLowerCase();
    } catch { /* Incomplete input. */ }
    return null;
  }

  const canPaste = Boolean(navigator.clipboard?.readText);
  function updateEntry(invalid = false) {
    const ready = Boolean(parseEntry());
    byId('paste').hidden = !canPaste || Boolean(field.value);
    byId('clear').hidden = !field.value;
    field.parentElement.classList.toggle('ready', ready);
    field.setAttribute('aria-invalid', String(invalid));
    byId('invalid').hidden = !invalid;
  }

  function readCode() {
    const code = parseEntry();
    if (!code) {
      updateEntry(true);
      field.focus();
    }
    return code;
  }

  let timer;
  function notify(message) {
    clearTimeout(timer);
    const notice = byId('notice');
    notice.textContent = message ? byId(message).content.textContent : '';
    if (message) timer = setTimeout(() => { notice.textContent = ''; }, 2400);
  }

  async function copy(el) {
    try {
      await navigator.clipboard.writeText(el.value || el.textContent);
      if (el.closest('[hidden]')) return;
      notify('copied');
      const button = el === byId('share-url') ? byId('copy-link') : byId('copy-code');
      button.classList.add('copied');
      setTimeout(() => button.classList.remove('copied'), 1500);
      replay(true);
    } catch {
      if (el.select) el.select();
      else getSelection().selectAllChildren(el);
      notify('manual');
    }
  }

  // Keep the QR still and at full module contrast, including during card transitions.
  function drawQR(code) {
    byId('share-url').value = link(code);
    const qr = qrcode(0, 'M');
    qr.addData(link(code));
    qr.make();
    const size = qr.getModuleCount();
    const canvas = byId('qr');
    canvas.width = canvas.height = (size + 8) * 14;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#0c2932';
    for (let y = 0; y < size; y++) {
      for (let x = 0; x < size; x++) {
        if (qr.isDark(y, x)) ctx.fillRect((4 + x) * 14, (4 + y) * 14, 14, 14);
      }
    }
    byId('poster-image').removeAttribute('src');
  }

  // Preview and download use the same locally rendered ticket.
  function posterURL() {
    const image = byId('poster-image');
    if (image.hasAttribute('src')) return image.src;
    const canvas = document.createElement('canvas');
    canvas.width = 900;
    canvas.height = 1130;
    const ctx = canvas.getContext('2d');
    const palette = getComputedStyle(ticket);
    const color = name => palette.getPropertyValue('--brand-' + name).trim();
    const ink = color('surface');
    ctx.fillStyle = ink;
    ctx.fillRect(0, 0, 900, 1130);
    ctx.fillStyle = color('wave');
    ctx.fill(new Path2D('M0 114 Q280 365 600 145 Q740 38 900 35 V1130 H0Z'));
    ctx.fillStyle = color('crest');
    ctx.fill(new Path2D('M0 180 Q300 377 600 168 Q740 66 900 85 V1130 H0Z'));
    ctx.fillStyle = color('deep');
    ctx.fill(new Path2D('M0 240 Q260 378 604 190 Q740 106 900 124 V1130 H0Z'));
    ctx.fillStyle = '#fff';
    ctx.font = 'bold 50px sans-serif';
    ctx.fillText('Nosce Island', 146, 108);
    ctx.strokeStyle = '#baffec';
    ctx.lineWidth = 7;
    ctx.lineCap = ctx.lineJoin = 'round';
    ctx.stroke(new Path2D('M52 90H66L75 65L88 110L100 79L107 90H116'));
    ctx.fillStyle = '#91f2d0';
    ctx.font = 'bold 26px monospace';
    ctx.fillText('INVITE PASS', 664, 98);
    ctx.textAlign = 'center';
    ctx.fillStyle = '#fff';
    ctx.font = 'bold 37px sans-serif';
    ctx.fillText(document.querySelector('meta[property="og:title"]').content, 450, 213, 790);
    ctx.beginPath();
    if (ctx.roundRect) ctx.roundRect(75, 270, 750, 734, 32);
    else ctx.rect(75, 270, 750, 734);
    ctx.fill();
    const qr = byId('qr');
    ctx.drawImage(qr, (900 - qr.width) / 2, 285);
    ctx.strokeStyle = '#cfdfdd';
    ctx.lineWidth = 3;
    ctx.setLineDash([7, 12]);
    ctx.stroke(new Path2D('M94 878H806'));
    ctx.fillStyle = color('deep');
    for (const x of [75, 825]) {
      ctx.beginPath();
      ctx.arc(x, 878, 18, 0, 2 * Math.PI);
      ctx.fill();
    }
    ctx.font = 'bold 52px monospace';
    ctx.fillText(byId('invite-code').textContent, 450, 956);
    ctx.fillStyle = '#b2cfcc';
    ctx.font = '30px sans-serif';
    ctx.fillText('island.nosce.xyz', 450, 1080);
    image.src = canvas.toDataURL('image/png');
    return image.src;
  }

  function saveCard() {
    const anchor = document.createElement('a');
    anchor.download = 'Nosce-Island.png';
    anchor.href = posterURL();
    anchor.click();
    if (poster.open) poster.close();
    notify('saving');
  }

  // Explicit height only during the short reveal. A second input cancels the first.
  let reveal;
  function show(side, code, {animate = true, invalid = false} = {}) {
    const height = ticket.offsetHeight;
    if (poster.open) poster.close();
    reveal?.cancel();
    notify();
    guest = side === 'guest';
    const sharing = !guest && Boolean(code);
    document.querySelectorAll('[data-host]').forEach(el => { el.hidden = guest; });
    document.querySelectorAll('[data-guest]').forEach(el => { el.hidden = !guest; });
    byId('ticket-title').textContent = guest ? document.querySelector('#ticket-code [data-guest]').textContent : title;
    byId('ticket-title').hidden = Boolean(code);
    byId('ticket-code').hidden = !code;
    byId('compose').hidden = Boolean(code);
    byId('invite-code').textContent = code || '';
    byId('share-card').hidden = !sharing;
    byId('activate').hidden = !guest || !code;
    if (guest && code) byId('open-island').href = 'nosceisland://invite/' + code;
    else byId('open-island').removeAttribute('href');
    if (sharing) drawQR(code);
    updateEntry(invalid);
    if (!animate) return;
    if (!reduced.matches) {
      const easing = 'cubic-bezier(.2,.78,.24,1)';
      reveal = ticket.animate([{height:height + 'px'}, {height:ticket.offsetHeight + 'px'}],
        {duration:330, easing});
      const view = byId(sharing ? 'share-card' : code ? 'activate' : 'compose');
      view.animate([{opacity:0, transform:sharing ? 'none' : 'translateY(10px)'}, {opacity:1, transform:'none'}],
        {duration:270, easing});
      if (code) replay();
    }
    if (sharing) byId('copy-link').focus({preventScroll:true});
    else if (code) byId('copy-code').focus({preventScroll:true});
    else field.focus({preventScroll:true});
  }

  function resetCard() {
    lookup?.abort();
    lookup = null;
    if (automatic) {
      automatic = false;
      field.value = '';
      byId('devices').replaceChildren();
      byId('targets').hidden = byId('reserved').hidden = byId('confirmed-hint').hidden = true;
      byId('manual-hint').hidden = false;
      byId('share-url').value = '';
      byId('qr').width = 0;
      byId('poster-image').removeAttribute('src');
      show('host', null, {animate:false});
    }
  }

  function showPersonalCard(items) {
    const devices = byId('devices');
    const choose = code => {
      selectedCode = field.value = code;
      show('host', code, {animate:false});
      [...devices.children].forEach((button, i) => {
        if (button.tagName === 'BUTTON') button.setAttribute('aria-pressed', items[i].code === code);
      });
    };
    const counters = new Map();
    for (const {label, code} of items) {
      if (!label) continue;
      const number = (counters.get(label) || 0) + 1;
      counters.set(label, number);
      const button = document.createElement(items.length > 1 ? 'button' : 'span');
      button.textContent = items.filter(item => item.label === label).length > 1 ? label + ' ' + number : label;
      if (items.length > 1) {
        button.type = 'button';
        button.addEventListener('click', () => choose(code));
      }
      devices.append(button);
    }
    byId('targets').hidden = !devices.childElementCount;
    byId('reserved').hidden = Boolean(devices.childElementCount);
    choose(items.find(item => item.code === selectedCode)?.code || items[0].code);
  }

  async function loadPersonalCard() {
    if (location.origin !== origin || guest || document.hidden || field.value || byId('compose').hidden) return;
    lookup?.abort();
    const controller = lookup = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 6000);
    try {
      const response = await fetch('https://www.nosce.xyz/api/island/invitations', {
        method:'POST', credentials:'include', cache:'no-store', redirect:'error',
        referrerPolicy:'no-referrer', signal:controller.signal
      });
      if (!response.ok) return;
      const data = await response.json();
      if (controller.signal.aborted || guest || field.value || byId('compose').hidden) return;
      if (data.confirmed) {
        automatic = true;
        byId('manual-hint').hidden = true;
        byId('confirmed-hint').hidden = false;
      } else if (Array.isArray(data.invitations) && data.invitations.length &&
          data.invitations.every(item => typeof item?.code === 'string' && valid(item.code)
            && [null,'Mac','iOS','Android'].includes(item.label))) {
        automatic = true;
        showPersonalCard(data.invitations);
      }
    } catch {
      // A missing session or an unreachable main site never blocks manual sharing.
    } finally {
      clearTimeout(timeout);
      if (lookup === controller) lookup = null;
    }
  }

  function route(search, animate = true) {
    resetCard();
    field.value = '';
    const params = new URLSearchParams(search);
    const code = params.get('invite');
    const invalid = params.has('invite') && !valid(code);
    if (invalid) {
      params.delete('invite');
      params.set('join', '1');
      params.set('invalid', '1');
      history.replaceState(null, '', location.pathname + '?' + params);
    }
    document.querySelectorAll('.site-languages a[hreflang]').forEach(a => { a.search = params; });
    show(params.has('join') || code ? 'guest' : 'host', valid(code) ? code.toLowerCase() : null,
      {animate, invalid:params.has('invalid')});
    if (!guest) loadPersonalCard();
  }

  function navigate(search) {
    history.pushState(null, '', location.pathname + search);
    route(search);
  }
  window.addEventListener('popstate', () => route(location.search));
  // Keep the user's own code out of history, storage and guest URLs. Recheck the
  // main-site session on return, including browser back/forward cache restores.
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) resetCard();
    else loadPersonalCard();
  });
  // Also handle Nosce in a separate window, where visibility need not change.
  window.addEventListener('focus', () => {
    if (document.hidden || lookup || guest) return;
    resetCard();
    loadPersonalCard();
  });
  document.addEventListener('nosce-session', event => {
    if (!event.detail.authenticated) resetCard();
    else if (!automatic && !lookup) loadPersonalCard();
  });
  window.addEventListener('pagehide', resetCard);
  window.addEventListener('pageshow', event => { if (event.persisted) loadPersonalCard(); });
  field.addEventListener('input', () => {
    lookup?.abort();
    if (automatic) {
      automatic = false;
      byId('manual-hint').hidden = false;
      byId('confirmed-hint').hidden = true;
    }
    updateEntry();
  });
  byId('clear').addEventListener('click', () => {
    field.value = '';
    updateEntry();
    field.focus();
  });
  byId('paste').addEventListener('click', async () => {
    lookup?.abort();
    try {
      const text = await navigator.clipboard.readText();
      if (field.value || byId('compose').hidden) return;
      field.value = text.trim().slice(0, field.maxLength);
      updateEntry(!parseEntry());
    } catch { notify('pasting'); }
    field.focus();
  });
  byId('invite-form').addEventListener('submit', event => {
    event.preventDefault();
    const code = readCode();
    if (!code) return;
    if (guest) navigate('?invite=' + code);
    else show('host', code);
  });
  byId('accept').addEventListener('click', () => {
    if (!field.value.trim()) return navigate('?join=1');
    const code = readCode();
    if (code) navigate('?invite=' + code);
  });
  byId('to-host').addEventListener('click', event => {
    if (event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return;
    event.preventDefault();
    navigate('');
  });
  byId('edit').addEventListener('click', () => {
    resetCard();
    show('host');
    field.select();
  });
  byId('share-url').addEventListener('click', event => event.target.select());
  byId('copy-link').addEventListener('click', () => copy(byId('share-url')));
  byId('copy-code').addEventListener('click', () => copy(byId('invite-code')));
  byId('save').addEventListener('click', saveCard);
  byId('preview').addEventListener('click', () => {
    posterURL();
    if (poster.showModal) poster.showModal();
    else saveCard();
  });
  byId('close').addEventListener('click', () => poster.close());
  byId('poster-save').addEventListener('click', saveCard);
  poster.addEventListener('click', event => {
    if (event.target !== poster) return;
    const rect = poster.getBoundingClientRect();
    if (event.clientX < rect.left || event.clientX > rect.right ||
        event.clientY < rect.top || event.clientY > rect.bottom) poster.close();
  });
  if (navigator.share) {
    byId('share').hidden = false;
    byId('share').addEventListener('click', async () => {
      try {
        await navigator.share({title:'Nosce Island', url:byId('share-url').value});
        replay(true);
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
  route(location.search, false);
})();
