(() => {
  const template = document.getElementById("footer-owl-template");
  if (!template) return;

  const motion = matchMedia("(prefers-reduced-motion: reduce)");

  function mountOwl(host) {
    const owl = template.content.firstElementChild.cloneNode(true);
    host.replaceChildren(owl);
    const scope = host.closest("footer, .upgrade-stage") ?? host;
    let visible = false, frame = 0, lastTime = 0, greeting = 0;
    let position = [0, 0], target = [0, 0];

    function draw() {
      const [x, y] = position;
      owl.style.setProperty("--owl-pupil-x", x.toFixed(3) + "px");
      owl.style.setProperty("--owl-pupil-y", y.toFixed(3) + "px");
      owl.style.setProperty("--owl-look-x", (x * 0.12).toFixed(3) + "px");
      owl.style.setProperty("--owl-look-y", (y * 0.10).toFixed(3) + "px");
    }
    function enabled() {
      return visible && !document.hidden && !motion.matches;
    }
    function sync() {
      owl.dataset.awake = String(enabled());
      if (enabled()) return;
      cancelAnimationFrame(frame);
      clearTimeout(greeting);
      frame = lastTime = greeting = 0;
      position = target = [0, 0];
      owl.dataset.reaction = "false";
      draw();
    }
    function step(time) {
      const elapsed = lastTime ? Math.min(time - lastTime, 50) : 16.67;
      lastTime = time;
      const returning = target[0] === 0 && target[1] === 0;
      const amount = 1 - Math.exp(-elapsed / (returning ? 150 : 85));
      position = position.map((axis, index) => axis + (target[index] - axis) * amount);
      if (Math.hypot(position[0] - target[0], position[1] - target[1]) < 0.005) {
        position = target;
        frame = lastTime = 0;
      } else {
        frame = requestAnimationFrame(step);
      }
      draw();
    }
    function look(x, y) {
      if (!enabled()) return;
      target = [x, y];
      if (!frame) frame = requestAnimationFrame(step);
    }
    function greet() {
      if (!enabled() || greeting) return;
      owl.dataset.reaction = "true";
      greeting = setTimeout(() => {
        owl.dataset.reaction = "false";
        greeting = 0;
      }, 850);
    }
    scope.addEventListener("pointermove", event => {
      if (event.pointerType === "touch" || !enabled()) return;
      const rect = owl.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const dx = event.clientX - rect.left - rect.width / 2;
      const dy = event.clientY - rect.top - rect.height * 0.43;
      if (Math.hypot(dx, dy) > 220) { look(0, 0); return; }
      const x = dx / (rect.width * 0.7);
      const y = dy / (rect.height * 0.7);
      const radius = Math.max(1, Math.hypot(x, y));
      look(x / radius * rect.width * 0.05, y / radius * rect.width * 0.035);
    }, { passive: true });
    scope.addEventListener("pointerleave", () => look(0, 0));
    scope.addEventListener("pointercancel", () => look(0, 0));
    host.addEventListener("pointerenter", greet);
    host.addEventListener("focus", greet);
    host.addEventListener("pointerdown", greet, { passive: true });
    motion.addEventListener("change", sync);
    document.addEventListener("visibilitychange", sync);
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      sync();
    }).observe(owl);
  }

  document.querySelectorAll("[data-nosce-owl]").forEach(mountOwl);
})();
