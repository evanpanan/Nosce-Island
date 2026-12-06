(() => {
  const root = document.querySelector("#mobile-trend");
  if (!root) return;
  const canvas = root.querySelector("canvas"),
    ctx = canvas.getContext("2d");
  if (!ctx) return;
  const status = root.querySelector(".mobile-trend-status");
  const action = (key) =>
    root.querySelector('[data-trend-action="' + key + '"]');
  const message = (key) => {
    status.textContent = root.querySelector(
      '[data-trend-message="' + key + '"]',
    ).textContent;
  };
  const drawButton = action("draw");
  const bars = Array.from({ length: 43 }, (_, i) => {
    const v =
      0.35 + i * 0.006 + Math.sin(i * 0.32) * 0.095 + (i > 31 ? 0.075 : 0);
    return [v + Math.sin(i * 1.6) * 0.04, v];
  });
  let shift = 0,
    line = null,
    mode = false,
    draft = null,
    drag = null,
    anchor = null,
    playing = 0;
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  function project() {
    const w = canvas.clientWidth,
      h = canvas.clientHeight,
      r = Math.min(devicePixelRatio || 1, 2);
    canvas.width = w * r;
    canvas.height = h * r;
    ctx.setTransform(r, 0, 0, r, 0, 0);
    ctx.clearRect(0, 0, w, h);
    ctx.strokeStyle = "#dce7e0";
    ctx.lineWidth = 1;
    for (let i = 1; i < 5; i++) {
      ctx.beginPath();
      ctx.moveTo(0, (h * i) / 5);
      ctx.lineTo(w, (h * i) / 5);
      ctx.stroke();
    }
    const x = (i) => 8 + (w - 16) * (i / (bars.length - 1) - shift),
      y = (p) => h * (1 - p);
    bars.forEach(([o, c], i) => {
      const x1 = x(i),
        up = c >= o;
      ctx.strokeStyle = ctx.fillStyle = up ? "#267a5d" : "#b65e66";
      ctx.beginPath();
      ctx.moveTo(x1, y(Math.max(o, c) + 0.032));
      ctx.lineTo(x1, y(Math.min(o, c) - 0.032));
      ctx.stroke();
      ctx.fillRect(
        x1 - 2,
        Math.min(y(o), y(c)),
        4,
        Math.max(2, Math.abs(y(o) - y(c))),
      );
    });
    const shown = draft || line;
    if (shown) {
      ctx.strokeStyle = "#203d36";
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(w * (shown[0][0] - shift), h * shown[0][1]);
      ctx.lineTo(w * (shown[1][0] - shift), h * shown[1][1]);
      ctx.stroke();
    }
    if (anchor) {
      ctx.fillStyle = "#203d36";
      ctx.beginPath();
      ctx.arc(w * (anchor[0] - shift), h * anchor[1], 3, 0, 7);
      ctx.fill();
    }
  }
  function drawing(next) {
    mode = next;
    drawButton.setAttribute("aria-pressed", String(next));
    canvas.classList.toggle("drawing", next);
    anchor = draft = null;
    project();
  }
  function stop() {
    cancelAnimationFrame(playing);
    playing = 0;
  }
  function reset() {
    stop();
    shift = 0;
    line = null;
    drawing(false);
  }
  function toPoint(e) {
    const box = canvas.getBoundingClientRect();
    return [
      (e.clientX - box.left) / box.width + shift,
      (e.clientY - box.top) / box.height,
    ];
  }
  canvas.addEventListener("pointerdown", (e) => {
    stop();
    canvas.setPointerCapture(e.pointerId);
    drag = { start: toPoint(e), x: e.clientX, initial: shift };
    if (mode) {
      drag.had = !!anchor;
      anchor ||= drag.start;
    }
  });
  canvas.addEventListener("pointermove", (e) => {
    if (!drag) return;
    if (mode) {
      draft = [anchor, toPoint(e)];
    } else {
      shift = Math.min(
        0.65,
        Math.max(0, drag.initial + (drag.x - e.clientX) / canvas.clientWidth),
      );
    }
    project();
  });
  canvas.addEventListener("pointerup", (e) => {
    if (!drag) return;
    if (
      mode &&
      (drag.had ||
        Math.hypot(
          toPoint(e)[0] - drag.start[0],
          toPoint(e)[1] - drag.start[1],
        ) > 0.025)
    ) {
      line = [anchor, toPoint(e)];
      drawing(false);
      message("done");
    }
    drag = null;
    project();
  });
  canvas.addEventListener("pointercancel", () => {
    drag = null;
    draft = null;
    project();
  });
  action("left").onclick = () => {
    stop();
    shift = Math.min(0.62, shift + 0.15);
    project();
  };
  drawButton.onclick = () => {
    stop();
    drawing(!mode);
    message(mode ? "drawing" : "stopped");
  };
  action("reset").onclick = reset;
  action("play").onclick = () => {
    reset();
    const start = performance.now();
    const first = [0.69, 0.52],
      end = [1.17, 0.27];
    function tick(now) {
      const t = Math.min(1, (now - start) / 1250);
      shift = 0.32 * Math.min(1, t * 1.8);
      if (t > 0.5) {
        const f = (t - 0.5) * 2;
        line = [
          first,
          [
            first[0] + (end[0] - first[0]) * f,
            first[1] + (end[1] - first[1]) * f,
          ],
        ];
      }
      project();
      if (t < 1) playing = requestAnimationFrame(tick);
      else message("played");
    }
    if (reduced.matches) tick(start + 1250);
    else playing = requestAnimationFrame(tick);
  };
  new ResizeObserver(project).observe(canvas);
  project();
})();
