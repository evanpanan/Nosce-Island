'use strict';

(() => {
  const menu = document.querySelector('.site-languages');
  if (!menu) return;
  const preference = 'nosce-island-site-language';
  const links = [...menu.querySelectorAll('a[hreflang]')];
  const routes = new Map(links.map(link => [link.hreflang.toLowerCase().split('-')[0], link.pathname]));
  const stored = () => {
    try { return localStorage.getItem(preference); }
    catch { return null; }
  };
  const onInvite = document.body.classList.contains('invitation');
  const root = /^\/(?:invite\/?)?(?:index\.html)?$/.test(location.pathname);
  // Existing clients share /?invite=…#download. Keep the original installation's code.
  const legacy = !onInvite && new URLSearchParams(location.search).has('invite');
  if (root || legacy) {
    const detected = (navigator.languages?.length ? navigator.languages : [navigator.language])
      .filter(Boolean).map(locale => locale.toLowerCase().split('-')[0]).find(code => routes.has(code));
    const preferred = routes.get(stored()) || routes.get(detected) || routes.get('en');
    if (legacy) {
      const base = root ? preferred : routes.get(document.documentElement.lang.split('-')[0]);
      location.replace(base + 'invite' + location.search);
      return;
    }
    if (preferred && preferred !== routes.get('zh')) {
      location.replace(preferred + location.search + location.hash);
      return;
    }
  }

  for (const link of links) {
    // A previous in-page download click can leave a hash even after scrolling back to the header.
    link.search = location.search;
    link.addEventListener('click', event => {
      try { localStorage.setItem(preference, link.hreflang.toLowerCase().split('-')[0]); }
      catch { /* The links still work when storage is unavailable. */ }
      if (link.pathname === location.pathname && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
        event.preventDefault();
        menu.open = false;
        menu.querySelector('summary').focus({ preventScroll: true });
      }
    });
  }
  menu.addEventListener('keydown', event => {
    if (event.key === 'Escape' && menu.open) {
      event.preventDefault();
      menu.open = false;
      menu.querySelector('summary').focus({ preventScroll: true });
    }
  });
  document.addEventListener('click', event => {
    if (!menu.contains(event.target)) menu.open = false;
  });
})();
