(() => {
  const motion = matchMedia('(prefers-reduced-motion: no-preference)');
  const hero = document.querySelector('main > section');
  if (hero) {
    const wash = document.createElement('div');
    wash.className = 'hero-wash';
    wash.setAttribute('aria-hidden', 'true');
    hero.classList.add('hero-wash-host');
    hero.prepend(wash);
    let frame = 0;
    let x = 0;
    let y = 0;
    function resetWash() {
      if (frame) cancelAnimationFrame(frame);
      frame = 0;
      wash.style.removeProperty('--wash-x');
      wash.style.removeProperty('--wash-y');
    }
    hero.addEventListener('pointermove', event => {
      if (!motion.matches || event.pointerType !== 'mouse') return;
      x = event.clientX;
      y = event.clientY;
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        const box = hero.getBoundingClientRect();
        wash.style.setProperty('--wash-x', ((x - box.left) / box.width - .5) * 138 + 'px');
        wash.style.setProperty('--wash-y', ((y - box.top) / box.height - .5) * 80 + 'px');
      });
    }, {passive:true});
    hero.addEventListener('pointerleave', resetWash);
    motion.addEventListener('change', resetWash);
  }

  const screen = island.closest('.phone-screen');
  if (!screen) return;
  const hand = document.createElement('div');
  hand.className = 'island-demo-touch';
  for (const name of ['index','palm','thumb']) {
    const segment = document.createElement('span');
    segment.className = name;
    hand.append(segment);
  }
  const ripple = document.createElement('div');
  ripple.className = 'island-demo-ripple';
  const decorations = [hand, ripple];
  for (const element of decorations) {
    element.setAttribute('aria-hidden', 'true');
    element.hidden = true;
    screen.append(element);
  }
  let visible = false;
  let played = false;
  let timers = [];

  function resetTouch() {
    for (const timer of timers) clearTimeout(timer);
    timers = [];
    for (const element of decorations) element.hidden = true;
    if (demoOpen) {
      demoOpen = false;
      renderIsland();
    }
  }

  function beginDemo() {
    if (phoneMode !== 'ios' || played || !visible || document.hidden || !motion.matches || pinned || hovered || focused) return;
    played = true;
    timers.push(setTimeout(() => {
      hand.hidden = false;
      timers.push(setTimeout(() => {
        demoOpen = true;
        renderIsland();
        ripple.hidden = false;
      }, 735));
      timers.push(setTimeout(() => { hand.hidden = true; ripple.hidden = true; }, 1720));
      timers.push(setTimeout(resetTouch, 2720));
    }, 380));
  }

  if ('IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting && entry.intersectionRatio >= .45;
      if (visible) beginDemo();
      else resetTouch();
    }, {threshold:.45}).observe(screen);
  }
  function manual() {
    played = true;
    resetTouch();
  }
  for (const event of ['pointerenter', 'pointerdown', 'keydown']) {
    island.addEventListener(event, manual, {passive:true});
  }
  island.addEventListener('focusin', () => { if (island.matches(':focus-visible')) manual(); });
  phoneStage.addEventListener('phone-mode-change', () => {
    if (phoneMode === 'ios') beginDemo();
    else resetTouch();
  });
  window.addEventListener('pagehide', resetTouch);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) resetTouch();
    else beginDemo();
  });
  motion.addEventListener('change', () => { if (!motion.matches) resetTouch(); });
})();
