(() => {
  const root = document.querySelector("#upgrade");
  if (!root) return;
  const tabs = [...root.querySelectorAll('[role="tab"]')];
  const stage = root.querySelector(".upgrade-stage");
  const pass = root.querySelector(".stage-pass");
  const heading = root.querySelector("#pass-title");
  const subtitle = root.querySelector("#pass-subtitle");
  const fullAccess = heading.textContent.trim();
  const buyout = subtitle.textContent.trim();
  const member = tabs[1].textContent.trim();
  const cardText = {
    island: [fullAccess, buyout],
    nosce: [member, fullAccess],
  };
  const canvas = root.querySelector("canvas");
  const context = canvas.getContext("2d");
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  let animation = 0;
  let cardAnimation;
  let tabAnimation;

  function clearParticles() {
    cancelAnimationFrame(animation);
    if (context) context.clearRect(0, 0, canvas.width, canvas.height);
  }

  function scatter() {
    if (!context || reduced.matches || !root.getClientRects().length) return;
    clearParticles();
    const stageBox = stage.getBoundingClientRect();
    const cardBox = pass.getBoundingClientRect();
    const width = stage.clientWidth;
    const height = stage.clientHeight;
    const scale = Math.min(devicePixelRatio || 1, 2);
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
    context.setTransform(scale, 0, 0, scale, 0, 0);
    const dots = Array.from({ length: 44 }, (_, index) => {
      const column = index % 11;
      const row = Math.floor(index / 11);
      return {
        x: cardBox.left - stageBox.left + cardBox.width * (column / 10),
        y: cardBox.top - stageBox.top + (cardBox.height * (row + 1)) / 5,
        dx: (column - 5) * (2 + Math.random()) + (Math.random() - 0.5) * 20,
        dy: (Math.random() - 0.5) * 46,
        radius: 0.65 + Math.random() * 1.05,
      };
    });
    const color = getComputedStyle(stage).getPropertyValue("--upgrade-particle-color").trim();
    const started = performance.now();
    function draw(time) {
      const fraction = Math.min((time - started) / 440, 1);
      context.clearRect(0, 0, width, height);
      context.fillStyle = color;
      context.globalAlpha = Math.sin(fraction * Math.PI) * 0.68;
      for (const dot of dots) {
        context.beginPath();
        context.arc(
          dot.x + dot.dx * fraction,
          dot.y + dot.dy * fraction,
          dot.radius,
          0,
          Math.PI * 2,
        );
        context.fill();
      }
      context.globalAlpha = 1;
      if (fraction < 1) animation = requestAnimationFrame(draw);
    }
    animation = requestAnimationFrame(draw);
  }

  function select(tab, focus = false) {
    if (focus) tab.focus();
    if (tab.getAttribute("aria-selected") === "true") return;
    const key = tab.dataset.plan;
    root.dataset.plan = key;
    for (const item of tabs) {
      const selected = item === tab;
      item.setAttribute("aria-selected", String(selected));
      item.tabIndex = selected ? 0 : -1;
      document.getElementById(item.getAttribute("aria-controls")).hidden =
        !selected;
    }
    [heading.textContent, subtitle.textContent] = cardText[key];
    if (!reduced.matches) {
      cardAnimation?.cancel();
      tabAnimation?.cancel();
      cardAnimation = pass.animate(
        [
          { transform: "translateY(5px) scale(.98)", opacity: 0.8 },
          { transform: "translateY(0) scale(1)", opacity: 1 },
        ],
        { duration: 410, easing: "cubic-bezier(.18,.76,.27,1)" },
      );
      tabAnimation = document
        .getElementById(tab.getAttribute("aria-controls"))
        .animate(
          [
            { transform: "translateY(4px)", opacity: 0.65 },
            { transform: "translateY(0)", opacity: 1 },
          ],
          { duration: 230, easing: "ease-out" },
        );
      scatter();
    }
  }

  bindDemoOptions(tabs, select);
  for (const [index, tab] of tabs.entries()) {
    tab.addEventListener("keydown", (event) => {
      const next = {
        ArrowLeft: (index - 1 + tabs.length) % tabs.length,
        ArrowRight: (index + 1) % tabs.length,
        Home: 0,
        End: tabs.length - 1,
      }[event.key];
      if (next === undefined) return;
      event.preventDefault();
      select(tabs[next], true);
    });
  }

  reduced.addEventListener("change", () => {
    clearParticles();
    cardAnimation?.cancel();
    tabAnimation?.cancel();
  });
  let rotation;
  observeDemo(root, {
    target: stage,
    start() {
      rotation = setInterval(() => {
        const next = tabs.find(tab => tab.dataset.plan !== root.dataset.plan);
        select(next);
      }, 5800);
    },
    pause() { clearInterval(rotation); },
  });
})();
