'use strict';

(() => {
  const account = document.querySelector('.site-account');
  const login = account.querySelector('.account-login');
  const retry = account.querySelector('.account-retry');
  const menu = account.querySelector('details');
  const summary = menu.querySelector('summary');
  let pending, refresh;

  function show(state) {
    account.dataset.session = state;
    login.hidden = state !== 'guest';
    retry.hidden = state !== 'offline';
    menu.hidden = state !== 'active';
    if (menu.hidden) menu.open = false;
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
      const response = await fetch('https://www.nosce.xyz/api/island/session', {
        credentials:'include', cache:'no-store', redirect:'error',
        referrerPolicy:'no-referrer', signal:request.signal
      });
      if (!response.ok) throw new Error();
      const {authenticated} = await response.json();
      if (typeof authenticated !== 'boolean') throw new Error();
      if (pending !== request) return;
      const previous = account.dataset.session;
      show(authenticated ? 'active' : 'guest');
      if (previous !== account.dataset.session) {
        document.dispatchEvent(new CustomEvent('nosce-session', {detail:{authenticated}}));
      }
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
