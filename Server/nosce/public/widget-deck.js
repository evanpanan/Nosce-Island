'use strict';

function setupWidgetDeck(scope, labels = {}) {
  const stage = scope.querySelector('.widget-stage');
  const original = stage.querySelector('.widget-motion');
  const sizes = ['small', 'medium', 'large'];
  let active = sizes.indexOf(original.querySelector('.market-widget').dataset.size);
  let expanded = false;
  let extracting = false;
  let timer;
  const motion = matchMedia('(prefers-reduced-motion: no-preference)');
  const hover = matchMedia('(hover: hover) and (pointer: fine)');
  const cards = sizes.map((size, index) => {
    const frame = index === active ? original : original.cloneNode(true);
    const widget = frame.querySelector('.market-widget');
    const source = widget.querySelector('[data-widget-source], #widget-source');
    const received = widget.querySelector('[data-widget-received], #widget-received');
    source.setAttribute('data-widget-source', '');
    received.setAttribute('data-widget-received', '');
    if (frame !== original) {
      source.removeAttribute('id');
      received.removeAttribute('id');
      stage.append(frame);
    }
    frame.classList.add('widget-deck-card');
    widget.dataset.size = size;
    widget.setAttribute('aria-label', labels[size] ?? size);
    return { frame, widget };
  });

  stage.classList.add('widget-deck');
  function render() {
    const width = stage.clientWidth;
    const total = cards.reduce((sum, { frame }) => sum + frame.offsetWidth, 0);
    if (!width || !total) return;
    const gap = 12;
    const spreadScale = Math.min(.86, (width - 40 - gap * 2) / total);
    let spreadLeft = -(total * spreadScale + gap * 2) / 2;
    stage.dataset.spread = String(expanded);
    stage.dataset.extracting = String(extracting);
    stage.dataset.activeSize = sizes[active];

    cards.forEach(({ frame, widget }, index) => {
      const rank = (index - active + cards.length) % cards.length;
      const cardWidth = frame.offsetWidth;
      const shift = Math.max(0, (width - cardWidth) / 2 - 10);
      const scale = expanded ? spreadScale : [1, .91, .80][rank];
      const x = expanded ? spreadLeft + cardWidth * scale / 2
        : rank ? Math.min(rank * 33, Math.max(0, (width - cardWidth * scale) / 2 - 13))
        : extracting ? -Math.min(130, shift) : 0;
      const y = expanded ? [20, -12, 4][index] : rank ? -rank * 15 : extracting ? 29 : 0;
      const turn = expanded ? [-4, 0, 4][index] : rank ? rank * 4 : extracting ? -8 : 0;
      frame.style.setProperty('--deck-x', x + 'px');
      frame.style.setProperty('--deck-y', y + 'px');
      frame.style.setProperty('--deck-turn', turn + 'deg');
      frame.style.setProperty('--deck-scale', scale);
      frame.style.zIndex = String(cards.length - rank);
      frame.toggleAttribute('data-front', rank === 0);
      widget.setAttribute('aria-hidden', String(!expanded && rank !== 0));
      spreadLeft += cardWidth * spreadScale + gap;
    });
  }

  function pause() {
    clearTimeout(timer);
    if (!extracting) return;
    extracting = false;
    render();
  }

  function play() {
    timer = setTimeout(() => {
      extracting = true;
      render();
      timer = setTimeout(() => {
        extracting = false;
        active = (active + 1) % cards.length;
        render();
        play();
      }, 660);
    }, 3500);
  }

  function spread(value) {
    expanded = value && motion.matches && hover.matches;
    render();
  }

  stage.addEventListener('pointerenter', event => {
    if (event.pointerType === 'mouse') spread(true);
  });
  stage.addEventListener('pointerleave', () => spread(false));
  motion.addEventListener('change', () => spread(stage.matches(':hover')));
  hover.addEventListener('change', () => spread(stage.matches(':hover')));
  observeDemo(scope, { start: play, pause, target: stage });
  new ResizeObserver(render).observe(stage);
  render();
  return cards.map(({widget}) => widget);
}
