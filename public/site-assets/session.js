'use strict';

(() => {
  const account = document.querySelector('.site-account');
  const login = account.querySelector('.account-login');
  const retry = account.querySelector('.account-retry');
  const menu = account.querySelector('details');
  const summary = menu.querySelector('summary');
  const name = menu.querySelector('.account-heading strong');
  const handle = menu.querySelector('.account-handle');
  const plan = menu.querySelector('.account-plan');
  const signedIn = handle.textContent;
  const menuLabel = summary.title;
  const owl = summary.querySelector('img');
  const portraits = ['coral', 'sage', 'mist', 'plum', 'sand', 'teal'];
  let pending, refresh, photo;

  function setPhoto(profile) {
    const portrait = portraits.includes(profile?.portrait) ? profile.portrait : profile?.fallback;
    const local = portraits.includes(portrait) ? '/site-assets/nosce-avatar-' + portrait + '.png' : '';
    const telegram = !profile?.portrait && /^[a-f0-9]{20}$/.test(profile?.photo_key);
    const src = telegram ? 'https://www.nosce.xyz/api/island/avatar?key=' + profile.photo_key : local;
    if (src && photo?.getAttribute('src') === src) return;

    // A pending response must never overwrite a newer account or avatar preference.
    summary.replaceChildren(owl);
    photo = null;
    if (!src) return;
    const image = photo = new Image(36,36);
    image.alt = '';
    image.className = 'account-photo';
    image.referrerPolicy = 'no-referrer';
    if (telegram) image.crossOrigin = 'use-credentials';
    image.onload = () => { if (image === photo) summary.replaceChildren(image); };
    image.onerror = () => {
      if (image !== photo) return;
      photo = null;
      if (telegram && local) setPhoto({portrait});
    };
    image.src = src;
  }

  function renderProfile(profile) {
    const nickname = profile?.display_name?.trim();
    const username = profile?.username?.trim().replace(/^@+/, '');
    const tag = username ? '@' + username : '';
    const label = nickname || tag;
    name.textContent = label || 'Nosce';
    name.title = label || '';
    handle.textContent = tag && tag !== label ? tag : signedIn;
    plan.textContent = ['Plus','Pro'].includes(profile?.plan_name) ? profile.plan_name : '';
    plan.hidden = !plan.textContent;
    summary.title = [label, tag !== label && tag, plan.textContent].filter(Boolean).join(' · ') || menuLabel;
    summary.setAttribute('aria-label', label ? menuLabel + ' · ' + summary.title : menuLabel);
    setPhoto(profile);
  }

  function show(state, profile) {
    const previous = account.dataset.session;
    renderProfile(profile);
    account.dataset.session = state;
    login.hidden = state !== 'guest';
    retry.hidden = state !== 'offline';
    menu.hidden = state !== 'active';
    if (menu.hidden) menu.open = false;
    if (previous !== state && state !== 'checking') {
      document.dispatchEvent(new CustomEvent('nosce-session', {detail:{authenticated:state === 'active'}}));
    }
  }

  function suspend() {
    clearTimeout(refresh);
    pending?.abort();
    pending = null;
    show('checking');
  }

  async function check() {
    if (document.hidden || pending) return;
    clearTimeout(refresh);
    const request = pending = new AbortController();
    const timeout = setTimeout(() => request.abort(), 6000);
    try {
      const response = await fetch('https://www.nosce.xyz/api/island/session?profile=1', {
        credentials:'include', cache:'no-store', redirect:'error',
        referrerPolicy:'no-referrer', signal:request.signal
      });
      if (!response.ok) throw new Error();
      const {authenticated, profile} = await response.json();
      if (typeof authenticated !== 'boolean') throw new Error();
      if (pending !== request) return;
      show(authenticated ? 'active' : 'guest', authenticated ? profile : null);
    } catch {
      if (pending === request) show('offline');
    } finally {
      clearTimeout(timeout);
      if (pending === request) {
        pending = null;
        refresh = setTimeout(check, 90000);
      }
    }
  }

  if (location.origin !== 'https://island.nosce.xyz') {
    show('guest');
    return;
  }
  retry.addEventListener('click', check);
  menu.addEventListener('toggle', () => { if (menu.open) check(); });
  document.addEventListener('click', e => { if (!menu.contains(e.target) || e.target.closest('a')) menu.open = false; });
  menu.addEventListener('focusout', e => {
    if (e.relatedTarget && !menu.contains(e.relatedTarget)) menu.open = false;
  });
  menu.addEventListener('keydown', e => {
    if (e.key === 'Escape') {
      menu.open = false;
      summary.focus({preventScroll:true});
    }
  });
  document.addEventListener('visibilitychange', () => document.hidden ? suspend() : check());
  window.addEventListener('pagehide', suspend);
  window.addEventListener('pageshow', e => { if (e.persisted) check(); });
  window.addEventListener('focus', check);
  check();
})();
