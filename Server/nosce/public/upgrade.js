(() => {
  const root = document.querySelector("#upgrade");
  if (!root) return;
  const actions = [...root.querySelectorAll(".plan-actions button")];
  const stage = root.querySelector(".upgrade-stage");
  const pass = root.querySelector(".stage-pass");
  const heading = root.querySelector("#pass-title");
  const subtitle = root.querySelector("#pass-subtitle");
  const badge = root.querySelector(".pass-lifetime");
  const fullAccess = heading.textContent.trim();
  const purchaseSubtitle = subtitle.textContent.trim();
  const cardText = {
    island: [fullAccess, purchaseSubtitle, badge.textContent.trim()],
    nosce: [fullAccess, "Nosce Pro/Plus", root.querySelector("#pass-membership-badge").content.textContent.trim()],
  };
  const dialog = root.querySelector("#upgrade-dialog");
  const steps = [...dialog.querySelectorAll("[data-upgrade-step]")];
  const checkout = dialog.querySelector("#demo-checkout");
  const memberPending = dialog.querySelector("#nosce-member-pending");
  const code = dialog.querySelector("#demo-redemption-code");
  const copyStatus = dialog.querySelector("#demo-copy-status");
  const canvas = root.querySelector("canvas");
  const context = canvas.getContext("2d");
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  let animation = 0;
  let cardAnimation;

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

  function select(action) {
    const key = action.dataset.plan;
    if (root.dataset.plan === key) return;
    root.dataset.plan = key;
    for (const item of actions) {
      item.setAttribute("aria-pressed", String(item === action));
    }
    [heading.textContent, subtitle.textContent, badge.textContent] = cardText[key];
    if (!reduced.matches) {
      cardAnimation?.cancel();
      cardAnimation = pass.animate(
        [
          { transform: "translateY(5px) scale(.98)", opacity: 0.8 },
          { transform: "translateY(0) scale(1)", opacity: 1 },
        ],
        { duration: 410, easing: "cubic-bezier(.18,.76,.27,1)" },
      );
      scatter();
    }
  }

  function showStep(key) {
    const current = steps.find(step => step.dataset.upgradeStep === key);
    for (const step of steps) step.hidden = step !== current;
    dialog.setAttribute("aria-labelledby", current.querySelector("h3").id);
  }

  bindDemoOptions(actions, select);
  for (const action of actions) {
    action.addEventListener("focus", () => select(action));
    action.addEventListener("click", () => {
      showStep(action.dataset.plan);
      dialog.showModal();
      if (action.dataset.plan === "nosce") {
        fetch("/api/public/benefits", { cache: "no-store" }).then(response => response.json()).then(options => {
          memberPending.hidden = options?.nosceAvailable === true;
        }).catch(() => { memberPending.hidden = false; });
      }
    });
  }
  dialog.querySelector("#close-upgrade-dialog").addEventListener("click", () => dialog.close());
  dialog.addEventListener("close", () => {
    checkout.reset();
    code.value = "";
    copyStatus.textContent = "";
  });
  checkout.addEventListener("submit", event => {
    event.preventDefault();
    const bytes = crypto.getRandomValues(new Uint8Array(6));
    const suffix = Array.from(bytes, byte => byte.toString(16).padStart(2, "0"))
      .join("").toUpperCase().match(/.{4}/g).join("-");
    code.value = "DEMO-" + suffix;
    copyStatus.textContent = "";
    showStep("result");
    code.focus();
  });
  dialog.querySelector("#copy-demo-code").addEventListener("click", async () => {
    let message = "#demo-copied-message";
    try {
      await navigator.clipboard.writeText(code.value);
    } catch {
      code.focus();
      code.select();
      message = "#demo-copy-fallback";
    }
    copyStatus.textContent = dialog.querySelector(message).content.textContent;
  });

  reduced.addEventListener("change", () => {
    clearParticles();
    cardAnimation?.cancel();
  });
  let rotation;
  observeDemo(root, {
    target: stage,
    start() {
      rotation = setInterval(() => {
        const next = actions.find(action => action.dataset.plan !== root.dataset.plan);
        select(next);
      }, 5800);
    },
    pause() { clearInterval(rotation); },
  });
})();
