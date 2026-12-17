(() => {
  const root = document.querySelector("#mobile-trend");
  if (!root) return;
  const canvas = root.querySelector("canvas"),
    ctx = canvas.getContext("2d");
  if (!ctx) return;
  const accent = getComputedStyle(root).getPropertyValue("--accent").trim();
  const status = root.querySelector(".mobile-trend-status");
  const action = (key) =>
    root.querySelector('[data-trend-action="' + key + '"]');
  const message = (key) => {
    status.textContent = root.querySelector(
      '[data-trend-message="' + key + '"]',
    ).textContent;
  };
  const drawButton = action("draw");
  const deleteButton = action("delete");
  let bars = [], domain = null, autoEnabled = false;
  let shift = 0,
    line = null,
    mode = false,
    draft = null,
    drag = null,
    anchor = null,
    playing = 0,
    cursor = null,
    selectedLine = false;
  let nextCycle;

  function position([time, price]) {
    return [
      8 + (canvas.clientWidth - 16) * ((time - domain.start) / domain.span - shift),
      canvas.clientHeight * ((domain.high - price) / domain.range),
    ];
  }

  function dataPoint(x, y) {
    return [
      domain.start + domain.span * ((x - 8) / (canvas.clientWidth - 16) + shift),
      domain.high - domain.range * y / canvas.clientHeight,
    ];
  }

  function pixelDistance(first, second) {
    const [a, b] = position(first);
    const [x, y] = position(second);
    return Math.hypot(a - x, b - y);
  }

  function project() {
    const w = canvas.clientWidth,
      h = canvas.clientHeight,
      r = Math.min(devicePixelRatio || 1, 2);
    const width = Math.round(w * r), height = Math.round(h * r);
    if (canvas.width !== width) canvas.width = width;
    if (canvas.height !== height) canvas.height = height;
    ctx.setTransform(r, 0, 0, r, 0, 0);
    ctx.clearRect(0, 0, w, h);
    ctx.strokeStyle = "#dce3da";
    ctx.lineWidth = 1;
    for (let i = 1; i < 5; i++) {
      ctx.beginPath();
      ctx.moveTo(0, (h * i) / 5);
      ctx.lineTo(w, (h * i) / 5);
      ctx.stroke();
    }
    if (!domain) return;
    for (const { time, open, close, high, low } of bars) {
      const [x, openY] = position([time, open]);
      const [, closeY] = position([time, close]);
      const up = close >= open;
      ctx.strokeStyle = ctx.fillStyle = up ? accent : "#c63755";
      ctx.beginPath();
      ctx.moveTo(...position([time, high]));
      ctx.lineTo(...position([time, low]));
      ctx.stroke();
      ctx.fillRect(x - 2, Math.min(openY, closeY), 4, Math.max(2, Math.abs(openY - closeY)));
    }
    const shown = draft || line;
    if (shown) {
      ctx.strokeStyle = "#172f29";
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(...position(shown[0]));
      ctx.lineTo(...position(shown[1]));
      ctx.stroke();
    }
    if (shown && selectedLine) {
      ctx.strokeStyle = accent;
      ctx.fillStyle = "#fff";
      for (const point of shown) {
        ctx.beginPath();
        ctx.arc(...position(point), 4, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
      }
    }
    if (cursor) {
      ctx.fillStyle = cursor.press ? accent : "#f5f9f6";
      ctx.strokeStyle = accent;
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.arc(...position(cursor.point), cursor.press ? 8 : 6, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
    }
    if (anchor) {
      ctx.fillStyle = "#172f29";
      ctx.beginPath();
      ctx.arc(...position(anchor), 3, 0, Math.PI * 2);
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
    clearTimeout(nextCycle);
    playing = 0;
    cursor = null;
    deleteButton.classList.remove("demo-active");
  }
  function reset() {
    stop();
    shift = 0;
    line = null;
    selectedLine = false;
    deleteButton.disabled = true;
    drawing(false);
  }
  function toPoint(e, clamp = false) {
    const box = canvas.getBoundingClientRect();
    const x = (e.clientX - box.left) * canvas.clientWidth / box.width;
    const y = (e.clientY - box.top) * canvas.clientHeight / box.height;
    return clamp ? dataPoint(
      Math.max(0, Math.min(canvas.clientWidth, x)), Math.max(0, Math.min(canvas.clientHeight, y)),
    ) : dataPoint(x, y);
  }
  canvas.addEventListener("pointerdown", (e) => {
    if (!domain || !e.isPrimary || e.button !== 0) return;
    stop();
    canvas.setPointerCapture(e.pointerId);
    drag = { id: e.pointerId, start: toPoint(e), x: e.clientX, initial: shift };
    if (!mode && line) {
      const at = drag.start;
      drag.endpoint = line.findIndex(point => pixelDistance(point, at) <= 13);
      selectedLine = drag.endpoint >= 0;
      project();
    }
    if (mode) {
      drag.had = !!anchor;
      anchor ||= drag.start;
    }
  });
  canvas.addEventListener("pointermove", (e) => {
    if (drag?.id !== e.pointerId) return;
    if (drag.endpoint >= 0) {
      line[drag.endpoint] = toPoint(e, true);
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
    if (drag?.id !== e.pointerId) return;
    if (mode && (drag.had || pixelDistance(toPoint(e), drag.start) > 8)) {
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
  canvas.addEventListener("pointercancel", (event) => {
    if (drag?.id !== event.pointerId) return;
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
  function removeLine(announce = true) {
    stop();
    line = null;
    selectedLine = false;
    deleteButton.disabled = true;
    if (announce) message("deleted");
    project();
  }

  function mix(from, to, fraction) {
    const clamped = Math.min(1, Math.max(0, fraction));
    const eased = clamped * clamped * (3 - 2 * clamped);
    return from.map((value, index) => value + (to[index] - value) * eased);
  }

  function play() {
    if (bars.length < 8) return;
    reset();
    // Pick two real lows and a neighboring endpoint from completed candles.
    const completed = bars.slice(0, -1);
    const middle = Math.floor(completed.length / 2);
    const lowest = (group) => group.reduce((a, b) => a.low <= b.low ? a : b);
    const firstBar = lowest(completed.slice(1, middle));
    const secondBar = lowest(completed.slice(middle + 1));
    const secondIndex = completed.indexOf(secondBar);
    const adjustedBar = lowest(completed.slice(Math.max(middle, secondIndex - 2), secondIndex + 3)
      .filter(bar => bar !== secondBar));
    const first = [firstBar.time, firstBar.low], second = [secondBar.time, secondBar.low];
    const adjusted = [adjustedBar.time, adjustedBar.low];
    const origin = dataPoint(canvas.clientWidth * 0.59, canvas.clientHeight * 0.35);
    const start = performance.now();
    function tick(now) {
      const seconds = (now - start) / 1000;
      if (seconds < 0.65) {
        cursor = { point: mix(origin, first, seconds / 0.65), press: false };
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
        const point = mix(second, adjusted, (seconds - 2.88) / 0.85);
        cursor = { point, press: seconds >= 2.88 };
        line = [first, point];
      } else if (seconds < 4.9) {
        line = [first, adjusted];
        cursor = null;
        deleteButton.classList.toggle("demo-active", seconds >= 4.45);
      } else {
        removeLine(false);
        nextCycle = setTimeout(play, 1400);
        return;
      }
      project();
      playing = requestAnimationFrame(tick);
    }
    playing = requestAnimationFrame(tick);
  }
  deleteButton.onclick = () => removeLine();
  root.addEventListener("trend-candles", event => {
    const wasReady = bars.length >= 8;
    bars = event.detail;
    const low = Math.min(...bars.map(bar => bar.low));
    const high = Math.max(...bars.map(bar => bar.high));
    const inset = Math.max((high - low) * 0.10, high * 0.0001);
    const span = Math.max(15 * 60 * 1000, bars.at(-1).time - bars[0].time);
    const start = bars[0].time;
    if (domain && (shift > 0 || drag)) {
      // Keep a panned viewport still while a new interval rolls onto the right.
      const left = domain.start + shift * domain.span;
      shift = Math.max(0, Math.min(0.65, (left - start) / span));
    }
    domain = { start, span, high: high + inset, range: high - low + 2 * inset };
    for (const key of ["left", "draw", "reset"]) action(key).disabled = bars.length < 2;
    if (autoEnabled && !wasReady && bars.length >= 8) play();
    else project();
  });
  const device = root.querySelector(".mobile-trend-device");
  observeDemo(device, {
    start() {
      autoEnabled = true;
      play();
    },
    pause() {
      autoEnabled = false;
      stop();
      project();
    },
  });
  new ResizeObserver(project).observe(canvas);
  project();
})();
