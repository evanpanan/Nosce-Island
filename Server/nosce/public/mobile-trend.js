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
    playing = 0,
    cursor = null,
    selectedLine = false;
  const playButton = action("play");
  const deleteButton = action("delete");
  const playTitle = playButton.textContent;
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
    if (shown && selectedLine) {
      ctx.strokeStyle = "#267a5d";
      ctx.fillStyle = "#fff";
      for (const point of shown) {
        ctx.beginPath();
        ctx.arc(w * (point[0] - shift), h * point[1], 4, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
      }
    }
    if (cursor) {
      ctx.fillStyle = cursor.press ? "#267a5d" : "#f5f9f6";
      ctx.strokeStyle = "#267a5d";
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.arc(w * (cursor.point[0] - shift), h * cursor.point[1], cursor.press ? 8 : 6, 0, Math.PI * 2);
      ctx.fill();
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
    cursor = null;
    deleteButton.classList.remove("demo-active");
    playButton.textContent = playTitle;
  }
  function reset() {
    stop();
    shift = 0;
    line = null;
    selectedLine = false;
    deleteButton.disabled = true;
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
    if (!mode && line) {
      const at = drag.start;
      drag.endpoint = line.findIndex(point =>
        Math.hypot((point[0] - at[0]) * canvas.clientWidth,
                   (point[1] - at[1]) * canvas.clientHeight) <= 13);
      selectedLine = drag.endpoint >= 0;
      project();
    }
    if (mode) {
      drag.had = !!anchor;
      anchor ||= drag.start;
    }
  });
  canvas.addEventListener("pointermove", (e) => {
    if (!drag) return;
    if (drag.endpoint >= 0) {
      const point = toPoint(e);
      line[drag.endpoint] = [
        Math.max(shift, Math.min(1 + shift, point[0])),
        Math.max(0, Math.min(1, point[1])),
      ];
    } else if (mode) {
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
      selectedLine = true;
      deleteButton.disabled = false;
      message("done");
    }
    if (drag.endpoint >= 0) message("adjusted");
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
  function removeLine() {
    stop();
    line = null;
    selectedLine = false;
    deleteButton.disabled = true;
    message("deleted");
    project();
  }

  function lowAt(index) {
    const width = canvas.clientWidth;
    const [open, close] = bars[index];
    return [(8 + (width - 16) * index / (bars.length - 1)) / width,
      1 - (Math.min(open, close) - 0.032)];
  }

  function mix(from, to, fraction) {
    const clamped = Math.min(1, Math.max(0, fraction));
    const eased = clamped * clamped * (3 - 2 * clamped);
    return from.map((value, index) => value + (to[index] - value) * eased);
  }

  function play() {
    reset();
    if (reduced.matches) {
      line = [lowAt(15), lowAt(34)];
      selectedLine = true;
      deleteButton.disabled = false;
      message("done");
      project();
      return;
    }
    const start = performance.now();
    playButton.textContent = root.querySelector('[data-trend-message="pause-label"]').textContent;
    message("drawing-low");
    let phase = "drawing-low";
    function tick(now) {
      const seconds = (now - start) / 1000;
      const first = lowAt(15);
      const second = lowAt(34);
      const adjusted = lowAt(31);
      if (seconds < 0.65) {
        cursor = { point: mix([0.59, 0.35], first, seconds / 0.65), press: false };
      } else if (seconds < 1.85) {
        const point = mix(first, second, (seconds - 0.82) / 1.03);
        cursor = { point, press: true };
        line = [first, point];
        selectedLine = true;
        deleteButton.disabled = false;
      } else if (seconds < 2.6) {
        line = [first, second];
        cursor = null;
      } else if (seconds < 3.85) {
        if (phase !== "adjusting") { phase = "adjusting"; message(phase); }
        const point = mix(second, adjusted, (seconds - 2.88) / 0.85);
        cursor = { point, press: seconds >= 2.88 };
        line = [first, point];
      } else if (seconds < 4.9) {
        if (phase !== "adjusted") { phase = "adjusted"; message(phase); }
        line = [first, adjusted];
        cursor = null;
        deleteButton.classList.toggle("demo-active", seconds >= 4.45);
      } else {
        deleteButton.classList.remove("demo-active");
        removeLine();
        return;
      }
      project();
      playing = requestAnimationFrame(tick);
    }
    playing = requestAnimationFrame(tick);
  }
  playButton.onclick = () => {
    if (playing) {
      stop();
      deleteButton.classList.remove("demo-active");
      message("paused");
      project();
    } else play();
  };
  deleteButton.onclick = removeLine;
  const observer = new IntersectionObserver(([entry]) => {
    if (entry.isIntersecting && !reduced.matches) {
      observer.disconnect();
      play();
    }
  }, { threshold: 0.45 });
  observer.observe(root.querySelector(".mobile-trend-device"));
  new ResizeObserver(project).observe(canvas);
  project();
})();
