(() => {
  const hero = document.querySelector('main > section');
  const canvas = document.createElement('canvas');
  const context = canvas.getContext('2d', {alpha: true});
  if (!context || !hero) return;
  const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
  canvas.className = 'hero-texture';
  canvas.setAttribute('aria-hidden', 'true');
  hero.classList.add('hero-texture-host');
  hero.prepend(canvas);

  const toggle = document.createElement('button');
  const icon = document.createElement('span');
  toggle.className = 'hero-texture-control';
  toggle.type = 'button';
  icon.setAttribute('aria-hidden', 'true');
  toggle.append(icon);
  hero.append(toggle);

  // Paper grain stays put while the contours and light move underneath it.
  const tile = document.createElement('canvas');
  tile.width = tile.height = 176;
  const grainContext = tile.getContext('2d');
  const grain = grainContext.createImageData(tile.width, tile.height);
  let seed = 33;
  for (let dot = 0; dot < grain.data.length; dot += 4) {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    const pale = (seed >>> 22) % 2;
    grain.data[dot] = pale ? 255 : 32;
    grain.data[dot + 1] = pale ? 255 : 70;
    grain.data[dot + 2] = pale ? 253 : 54;
    grain.data[dot + 3] = (seed >>> 26) % 26;
  }
  grainContext.putImageData(grain, 0, 0);
  const paperGrain = context.createPattern(tile, 'repeat');

  let paused = false;
  let visible = true;
  let animation = 0;
  let elapsed = 0;
  let last = 0;
  let width = 0;
  let height = 0;
  let scale = 1;

  function glow(x, y, r, color) {
    const light = context.createRadialGradient(width*x, height*y, 0, width*x, height*y, r);
    light.addColorStop(0, color);
    light.addColorStop(1, 'rgba(255,255,255,0)');
    context.fillStyle = light;
    context.fillRect(0, 0, width, height);
  }

  function contours(x, y, radius, tilt, strength, phase) {
    const cos = Math.cos(tilt);
    const sin = Math.sin(tilt);
    for (let line = 0; line < 27; line++) {
      const band = (line + 4) / 26;
      const distance = radius * Math.pow(band, 1.17);
      context.beginPath();
      for (let point = 0; point <= 92; point++) {
        const angle = point * Math.PI * 2 / 92;
        const edge = 1 + .17 * Math.cos(angle * 3 + band * 2 + phase)
          + .1 * Math.sin(angle * 2 - band * 3.7 + phase)
          + .045 * Math.sin(angle * 5 - band + phase * 1.7);
        const left = Math.cos(angle) * distance * edge;
        const top = Math.sin(angle) * distance * edge * .56;
        const px = x + left * cos - top * sin;
        const py = y + left * sin + top * cos;
        if (point === 0) context.moveTo(px, py);
        else context.lineTo(px, py);
      }
      context.closePath();
      context.lineWidth = line % 5 === 0 ? 1.3 : .82;
      const alpha = strength * (line % 5 === 0 ? 1 : .60) * (.78 + .22 * Math.sin(line * .9));
      context.strokeStyle = 'rgba(49,105,81,' + alpha + ')';
      context.stroke();
    }
  }

  function draw() {
    if (!width || !height) return;
    context.setTransform(scale, 0, 0, scale, 0, 0);
    context.clearRect(0, 0, width, height);
    const phase = elapsed * .00031;
    const drift = Math.sin(phase);
    const mobile = width < 630;
    glow(.82 + drift*.035, .32, Math.max(width*.49, height*.86), 'rgba(159,200,177,.48)');
    glow(.23 + drift*.035, .94, Math.max(width*.47, height*.69), 'rgba(204,221,177,.52)');
    contours(width * (.83 + .024*drift), height * (mobile ? .60 : .44),
      Math.max(width * .73, height * .82), -.48, .27, phase);
    contours(width * (.02 - .03*drift), height * .98,
      Math.max(width * .38, height * .67), -.38, .18, -phase*.8 + 2);
    context.fillStyle = paperGrain;
    context.fillRect(0, 0, width, height);

    // Reserve a calm patch behind the copy and soften the transition to the next section.
    context.globalCompositeOperation = 'destination-out';
    glow(mobile ? .24 : .23, mobile ? .14 : .49,
      mobile ? Math.max(250, height*.42) : Math.min(width*.39, 475), 'rgba(0,0,0,.87)');
    const fade = context.createLinearGradient(0, 0, 0, height);
    fade.addColorStop(0, 'rgba(0,0,0,.99)');
    fade.addColorStop(.12, 'rgba(0,0,0,.10)');
    fade.addColorStop(.75, 'rgba(0,0,0,0)');
    fade.addColorStop(1, 'rgba(0,0,0,1)');
    context.fillStyle = fade;
    context.fillRect(0, 0, width, height);
    context.globalCompositeOperation = 'source-over';
  }

  function frame(now) {
    animation = 0;
    if (!last || now - last >= 30) {
      elapsed += last ? Math.min(70, now - last) : 0;
      last = now;
      draw();
    }
    run();
  }

  function run() {
    const canAnimate = visible && !paused && !document.hidden && !reducedMotion.matches;
    if (canAnimate && !animation) animation = requestAnimationFrame(frame);
    if (!canAnimate) {
      cancelAnimationFrame(animation);
      animation = 0;
      last = 0;
    }
  }

  function resize() {
    width = document.documentElement.clientWidth;
    height = canvas.clientHeight;
    scale = Math.min(devicePixelRatio || 1, 1.5);
    canvas.style.width = width + 'px';
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    draw();
  }

  function syncMotion() {
    const label = paused ? '播放首屏背景动画' : '暂停首屏背景动画';
    toggle.hidden = reducedMotion.matches;
    toggle.setAttribute('aria-label', label);
    toggle.title = label;
    icon.textContent = paused ? '▶' : 'Ⅱ';
    run();
  }

  toggle.addEventListener('click', () => {
    paused = !paused;
    syncMotion();
  });
  if ('ResizeObserver' in window) new ResizeObserver(resize).observe(hero);
  if ('IntersectionObserver' in window) {
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      run();
    }).observe(hero);
  }
  window.addEventListener('resize', resize, {passive: true});
  window.addEventListener('pagehide', () => {
    cancelAnimationFrame(animation);
    animation = 0;
    last = 0;
  });
  window.addEventListener('pageshow', run);
  document.addEventListener('visibilitychange', run);
  reducedMotion.addEventListener('change', syncMotion);
  resize();
  syncMotion();
})();
