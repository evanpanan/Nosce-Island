(() => {
  const motion = matchMedia('(prefers-reduced-motion: no-preference)');
  const hero = document.querySelector('main > section');
  if (hero) {
    const wash = document.createElement('div');
    wash.className = 'hero-wash';
    wash.setAttribute('aria-hidden', 'true');
    const ridges = document.createElement('canvas');
    wash.append(ridges);
    hero.classList.add('hero-wash-host');
    hero.prepend(wash);

    const context = ridges.getContext('2d');
    function drawRidges() {
      if (!context) return;
      const {width, height} = wash.getBoundingClientRect();
      if (!width || !height) return;
      const ratio = Math.min(devicePixelRatio || 1, 2);
      ridges.width = Math.ceil(width * ratio);
      ridges.height = Math.ceil(height * ratio);
      context.scale(ratio, ratio);

      const ink = context.createLinearGradient(0, height * .16, width, height * .75);
      ink.addColorStop(0, 'rgba(48,100,76,.035)');
      ink.addColorStop(.52, 'rgba(48,100,76,.22)');
      ink.addColorStop(.79, 'rgba(48,100,76,.32)');
      ink.addColorStop(1, 'rgba(48,100,76,.12)');
      context.strokeStyle = ink;
      context.lineWidth = .85;

      for (let line = 0; line < 16; line++) {
        const depth = line / 15;
        context.beginPath();
        for (let x = -4; x <= width + 6; x += 5) {
          const across = x / width;
          const swell = Math.sin(across * 9.5 + depth * .55 - .68);
          const crest = Math.cos(across * 16 + depth * .95 + .4);
          const y = height * (.28 + depth * .39 + across * .075
            + swell * (.073 + .028 * depth) + crest * (.025 + .015 * depth));
          if (x === -4) context.moveTo(x, y);
          else context.lineTo(x, y);
        }
        context.stroke();
      }
    }
    new ResizeObserver(drawRidges).observe(wash);
    drawRidges();

    let frame = 0;
    let x = 0;
    let y = 0;
    function resetWash() {
      if (frame) cancelAnimationFrame(frame);
      frame = 0;
      wash.style.removeProperty('--wash-x');
      wash.style.removeProperty('--wash-y');
    }
    function moveWash(event) {
      if (!motion.matches || (event.type === 'pointermove' && event.pointerType !== 'mouse')) return;
      x = event.clientX;
      y = event.clientY;
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        const box = hero.getBoundingClientRect();
        wash.style.setProperty('--wash-x', ((x - box.left) / box.width - .5) * 30 + 'px');
        wash.style.setProperty('--wash-y', ((y - box.top) / box.height - .5) * 20 + 'px');
      });
    }
    hero.addEventListener('pointermove', moveWash, {passive:true});
    hero.addEventListener('pointerdown', moveWash, {passive:true});
    hero.addEventListener('pointerleave', event => { if (event.pointerType === 'mouse') resetWash(); });
    hero.addEventListener('pointercancel', resetWash);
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
