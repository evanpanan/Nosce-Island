'use strict';

// Give the visitor control while they hover, focus, tap, or operate a demo.
function observeDemo(scope, { start, pause, target = scope, threshold = .35 }) {
  const motion = matchMedia('(prefers-reduced-motion: no-preference)');
  let visible = false;
  let hovering = false;
  let manual = false;
  let pageShown = true;
  let playing = false;
  let freshVisit = true;

  function sync() {
    const focused = scope.contains(document.activeElement)
      && document.activeElement.matches(':focus-visible');
    const next = visible && pageShown && !document.hidden && motion.matches
      && !hovering && !focused && !manual;
    if (playing === next) return;
    playing = next;
    if (playing) {
      start(freshVisit);
      freshVisit = false;
    } else pause();
  }

  scope.addEventListener('pointerenter', event => {
    if (event.pointerType !== 'mouse' && event.pointerType !== 'pen') return;
    hovering = true;
    sync();
  });
  scope.addEventListener('pointerleave', () => {
    hovering = false;
    sync();
  });
  function takeOver() {
    manual = true;
    sync();
  }
  scope.addEventListener('pointerdown', takeOver, { passive: true });
  scope.addEventListener('keydown', takeOver);
  scope.addEventListener('focusin', sync);
  scope.addEventListener('focusout', () => queueMicrotask(sync));
  document.addEventListener('visibilitychange', sync);
  window.addEventListener('pagehide', () => { pageShown = false; sync(); });
  window.addEventListener('pageshow', () => { pageShown = true; sync(); });
  motion.addEventListener('change', sync);

  new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting && entry.intersectionRatio >= threshold;
    if (!entry.isIntersecting) {
      freshVisit = true;
      manual = false;
    }
    sync();
  }, { threshold: [0, threshold] }).observe(target);
}

function bindDemoOptions(options, select) {
  for (const option of options) {
    option.addEventListener('pointerenter', event => {
      if (event.pointerType === 'mouse' || event.pointerType === 'pen') select(option);
    });
    option.addEventListener('click', () => select(option));
  }
}
