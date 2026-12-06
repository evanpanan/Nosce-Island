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
  if (location.pathname === '/' || location.pathname === '/index.html') {
    const detected = (navigator.languages?.length ? navigator.languages : [navigator.language])
      .filter(Boolean).map(locale => locale.toLowerCase().split('-')[0]).find(code => routes.has(code));
    const preferred = routes.get(stored()) || routes.get(detected) || routes.get('en');
    if (preferred && preferred !== routes.get('zh')) {
      location.replace(preferred + location.search + location.hash);
      return;
    }
  }

  function updateLinks() {
    for (const link of links) {
      link.search = location.search;
      link.hash = location.hash;
    }
  }
  for (const link of links) {
    link.addEventListener('click', event => {
      try { localStorage.setItem(preference, link.hreflang.toLowerCase().split('-')[0]); }
      catch { /* The links still work when storage is unavailable. */ }
      if (link.pathname === location.pathname && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
        event.preventDefault();
        menu.open = false;
        menu.querySelector('summary').focus();
      }
    });
  }
  updateLinks();
  window.addEventListener('hashchange', updateLinks);
  menu.addEventListener('keydown', event => {
    if (event.key === 'Escape' && menu.open) {
      event.preventDefault();
      menu.open = false;
      menu.querySelector('summary').focus();
    }
  });
  document.addEventListener('click', event => {
    if (!menu.contains(event.target)) menu.open = false;
  });
})();
