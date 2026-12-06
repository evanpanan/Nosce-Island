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
  const initialMode = phoneMode;
  const alternateMode = initialMode === 'ios' ? 'android' : 'ios';
  const scenes = [initialMode, alternateMode, initialMode];
  let visible = false;
  let stopped = false;
  let scene = 0;
  let sceneTimer;
  let timers = [];

  function resetEffects() {
    for (const timer of timers) clearTimeout(timer);
    timers = [];
    for (const element of decorations) element.hidden = true;
    screen.classList.remove('is-scene-changing');
    androidRail.classList.remove('is-demo-entering');
    demoOpen = false;
    renderIsland();
  }

  function playScene(mode) {
    resetEffects();
    if (mode !== phoneMode) {
      setPhoneMode(mode);
      screen.classList.add('is-scene-changing');
    }
    if (!motion.matches) return;
    if (mode === 'android') {
      androidRail.classList.add('is-demo-entering');
      return;
    }
    timers.push(setTimeout(() => { hand.hidden = false; }, 380));
    timers.push(setTimeout(() => {
      demoOpen = true;
      renderIsland();
      ripple.hidden = false;
    }, 1115));
    timers.push(setTimeout(() => {
      hand.hidden = true;
      ripple.hidden = true;
    }, 2050));
    timers.push(setTimeout(resetEffects, 3400));
  }

  function pause() {
    clearTimeout(sceneTimer);
    sceneTimer = undefined;
    resetEffects();
  }

  function sync() {
    if (stopped || !visible || document.hidden || !motion.matches) {
      pause();
      return;
    }
    if (sceneTimer !== undefined) return;
    playScene(scenes[scene]);
    sceneTimer = setTimeout(() => {
      sceneTimer = undefined;
      scene += 1;
      if (scene < scenes.length) sync();
      else stopped = true;
    }, 4600);
  }

  function takeOver() {
    stopped = true;
    pause();
  }

  if ('IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting && entry.intersectionRatio >= .45;
      sync();
    }, {threshold:.45}).observe(screen);
  }
  function chooseMode(button) {
    const mode = button.dataset.phoneMode;
    stopped = true;
    clearTimeout(sceneTimer);
    sceneTimer = undefined;
    if (mode !== phoneMode) playScene(mode);
  }

  for (const button of phoneModeButtons) {
    button.addEventListener('click', () => chooseMode(button));
    button.addEventListener('pointerenter', event => {
      if (event.pointerType === 'mouse') chooseMode(button);
    });
  }
  for (const event of ['pointerdown', 'keydown', 'focusin']) {
    phoneStage.addEventListener(event, e => {
      if (e.target.closest('button[data-phone-mode]')) return;
      if (event !== 'focusin' || e.target.matches(':focus-visible')) takeOver();
    });
  }
  island.addEventListener('pointerenter', event => {
    if (event.pointerType === 'mouse') takeOver();
  });
  window.addEventListener('pagehide', pause);
  window.addEventListener('pageshow', sync);
  document.addEventListener('visibilitychange', sync);
  motion.addEventListener('change', () => {
    if (!motion.matches && !stopped) {
      pause();
      scene = 0;
      if (phoneMode !== initialMode) setPhoneMode(initialMode);
    }
    sync();
  });
})();
