'use strict';
const $=id=>document.getElementById(id);
const island=$('island');let pinned=false,hovered=false,focused=false,current='BTC';
function renderIsland(){const expanded=pinned||hovered||focused;island.classList.toggle('is-open',expanded);island.setAttribute('aria-expanded',String(expanded));island.querySelector('.island-expanded').setAttribute('aria-hidden',String(!expanded));island.querySelector('.island-compact').setAttribute('aria-hidden',String(expanded));island.setAttribute('aria-label',`${expanded?'收起':'展开'} ${current} 灵动岛演示；点击${pinned?'取消固定':'固定'}`);}
island.addEventListener('pointerenter',event=>{if(event.pointerType==='mouse'){hovered=true;renderIsland();}});
island.addEventListener('pointerleave',()=>{hovered=false;renderIsland();});
island.addEventListener('focus',()=>{if(island.matches(':focus-visible')){focused=true;renderIsland();}});
island.addEventListener('blur',()=>{focused=false;renderIsland();});
island.addEventListener('click',()=>{pinned=!pinned;if(!pinned){hovered=false;focused=false;}renderIsland();});
island.addEventListener('keydown',event=>{if(event.key==='Escape'){pinned=false;focused=false;hovered=false;renderIsland();}});
function selectAsset(symbol){current=symbol;document.querySelectorAll('[data-asset]').forEach(item=>item.setAttribute('aria-pressed',String(item.dataset.asset===symbol)));renderMarket();renderIsland();}
document.querySelectorAll('[data-asset]').forEach(button=>button.addEventListener('click',()=>{rotationPausedUntil=Date.now()+12000;selectAsset(button.dataset.asset);}));
document.querySelectorAll('[data-size][type=button]').forEach(button=>button.addEventListener('click',()=>{const size=button.dataset.size;document.querySelectorAll('[data-size][type=button]').forEach(item=>item.setAttribute('aria-pressed',String(item===button)));const widget=document.querySelector('.market-widget');widget.dataset.size=size;widget.setAttribute('aria-label',({small:'小号',medium:'中号',large:'大号'}[size])+'小组件示例');}));
document.querySelectorAll('[data-colors]').forEach(button=>button.addEventListener('click',()=>{document.querySelectorAll('[data-colors]').forEach(item=>item.setAttribute('aria-pressed',String(item===button)));document.querySelector('.preferences-preview').classList.toggle('red-up',button.dataset.colors==='red-up');}));
// Quiet asset rotation while the phone is visible; manual selection takes priority.
const rotationAllowed=matchMedia('(prefers-reduced-motion: no-preference)');
let rotation=null,rotationVisible=false,rotationPausedUntil=0;
function syncRotation(){
 clearInterval(rotation);rotation=null;
 if(document.hidden||!rotationVisible||!rotationAllowed.matches)return;
 rotation=setInterval(()=>{if(Date.now()<rotationPausedUntil)return;const symbols=['BTC','ETH','SOL'];selectAsset(symbols[(symbols.indexOf(current)+1)%symbols.length]);},6000);
}
document.addEventListener('visibilitychange',syncRotation);
rotationAllowed.addEventListener('change',syncRotation);
window.addEventListener('pagehide',()=>{clearInterval(rotation);rotation=null;});
window.addEventListener('pageshow',syncRotation);
if('IntersectionObserver' in window)new IntersectionObserver(entries=>{rotationVisible=entries[0].isIntersecting;syncRotation();},{threshold:.2}).observe($('experience'));
// Section entrances happen once; there are no decorative animation loops.
if('IntersectionObserver' in window&&!matchMedia('(prefers-reduced-motion: reduce)').matches){const observer=new IntersectionObserver(entries=>{for(const entry of entries){if(entry.isIntersecting){entry.target.classList.add('visible');observer.unobserve(entry.target);}}},{threshold:.08});document.querySelectorAll('.island-story,.widget-copy,.preferences-copy,.download-heading,.faq>div:first-child').forEach(item=>{item.classList.add('reveal');observer.observe(item);});}
function safeHTTPS(value){try{const url=new URL(value);return url.protocol==='https:'&&!url.username&&!url.password?url.href:null;}catch{return null;}}
function applyDownload(platform,url){const valid=safeHTTPS(url);if(!valid)return;const link=$(platform+'-download');link.href=valid;link.target='_blank';link.rel='noopener noreferrer';link.removeAttribute('aria-disabled');link.textContent=platform==='ios'?(new URL(valid).hostname==='testflight.apple.com'?'加入 iOS TestFlight 测试 ↗':'获取 iOS 版本 ↗'):'获取 Android 版本 ↗';$(platform+'-status').textContent='可获取';$(platform+'-description').textContent=platform==='ios'?'灵动岛与桌面小组件。':'查看 Android 版本。';}
function applyMacDownload(release){
 if(!release||release.architectures?.join(',')!=='arm64,x86_64'||release.minimum_macos!=='14.0'||release.channel!=='beta'||release.notarized!==false)return false;
 const url=safeHTTPS(release.url),zip=safeHTTPS(release.zip_url),checksums=safeHTTPS(release.checksums_url);
 const prefix='https://github.com/evanpanan/Nosce-Island/releases/download/';
 if(!url?.startsWith(prefix)||!zip?.startsWith(prefix)||!checksums?.startsWith(prefix)||!/^[a-f0-9]{64}$/.test(release.sha256||''))return false;
 const link=$('mac-download');link.href=url;link.rel='noopener noreferrer';link.removeAttribute('aria-disabled');link.textContent='下载 Mac 测试版';
 $('mac-status').textContent='测试版';$('mac-version').textContent=release.version+' · Universal';
 for(const [id,value]of [['mac-zip',zip],['mac-checksums',checksums]]){const item=$(id);item.href=value;item.rel='noopener noreferrer';item.hidden=false;}
 return true;
}
let macDownloadReady=false,otherDownloadReady=false,downloadStatusError=false;
function renderDownloadNote(){
 const note=$('download-note');note.hidden=macDownloadReady||otherDownloadReady||!downloadStatusError;note.textContent=note.hidden?'':'下载状态暂不可用，请刷新重试。';
}
// Mac releases are static public metadata: database outages must not hide downloads.
(async()=>{try{const response=await fetch('/site-assets/mac-release.json',{signal:AbortSignal.timeout(8000),credentials:'omit',cache:'no-store'});if(!response.ok)throw new Error('Unavailable');macDownloadReady=applyMacDownload(await response.json());}catch{downloadStatusError=true;}renderDownloadNote();})();
(async()=>{try{const response=await fetch('/api/public/downloads',{signal:AbortSignal.timeout(8000),credentials:'omit'});if(!response.ok)throw new Error('Unavailable');const data=await response.json();applyDownload('ios',data.ios);applyDownload('android',data.android);otherDownloadReady=!!(data.ios||data.android);for(const key of ['privacy','terms']){const url=safeHTTPS(data[key]);if(url){const link=$(key+'-link');link.href=url;link.target='_blank';link.rel='noopener noreferrer';link.hidden=false;}}}catch{downloadStatusError=true;}renderDownloadNote();})();
$('year').textContent=String(new Date().getFullYear());

// A single public connection feeds every surface on the website, not the iOS widgets.
let feedState='connecting',marketRenderTimer=null;
let macCurrent='BTC';
const liveQuotes={},histories={BTC:[],ETH:[],SOL:[]};
const currency=new Intl.NumberFormat('en-US',{style:'currency',currency:'USD',minimumFractionDigits:2,maximumFractionDigits:2});
const timeLabel=value=>new Date(value).toLocaleTimeString('zh-CN',{hour12:false});
const formatChange=value=>Number.isFinite(value)?(value>=0?'+':'')+value.toFixed(2)+'%':'—';
function chartPath(values,height){if(values.length<2)return '';const low=Math.min(...values),high=Math.max(...values),span=high-low;return values.map((value,index)=>`${index?'L':'M'}${(index*300/(values.length-1)).toFixed(2)} ${(span?height-4-(value-low)/span*(height-8):height/2).toFixed(2)}`).join(' ');}
function recordHistory(quote){const values=histories[quote.symbol];values.push(quote.price);if(values.length>60)values.shift();}
function scheduleMarketRender(){if(!marketRenderTimer)marketRenderTimer=setTimeout(()=>{marketRenderTimer=null;renderMarket();},700);}
function renderMarket(){
 const quotes=liveQuotes,quote=quotes[current],now=Date.now(),modeHistory=histories;
 document.querySelectorAll('[data-symbol]').forEach(item=>item.textContent=current);
 document.querySelectorAll('[data-island-logo]').forEach(item=>item.setAttribute('src','/site-assets/asset-'+current.toLowerCase()+'.svg'));
 document.querySelectorAll('[data-price]').forEach(item=>{item.textContent=quote?currency.format(quote.price):'—';item.classList.toggle('down',!!quote&&quote.change<0);});
 $('island-change').textContent=quote?formatChange(quote.change):'—';$('island-change').classList.toggle('down',!!quote&&quote.change<0);
 document.querySelectorAll('[data-widget-price],[data-list-price],[data-widget-change],[data-list-change]').forEach(item=>{const symbol=item.dataset.widgetPrice||item.dataset.listPrice||item.dataset.widgetChange||item.dataset.listChange,q=quotes[symbol],isPrice=item.hasAttribute('data-widget-price')||item.hasAttribute('data-list-price');const text=q?(isPrice?currency.format(q.price):formatChange(q.change)):'—';if(item.closest('.mac-screen')&&item.textContent!==text&&q&&isPrice){animateMacPrice(item);}item.textContent=text;item.classList.toggle('down',!!q&&q.change<0);if(item.hasAttribute('data-list-price')){const parent=item.closest('.quote-value');parent.classList.toggle('negative',!!q&&q.change<0);parent.classList.toggle('positive',!q||q.change>=0);}});
 renderMacQuote();
 const islandGraph=$('island-chart').querySelector('path');islandGraph.setAttribute('d',chartPath(modeHistory[current],44));
 document.querySelectorAll('.widget-asset').forEach(item=>{const symbol=item.querySelector('[data-widget-price]').dataset.widgetPrice,path=item.querySelector('.sparkline path');if(path)path.setAttribute('d',chartPath(modeHistory[symbol],48));});
 const fresh=quote&&now-quote.receivedAt<15000;
 $('island-source').textContent=fresh?'HL · 标记价':quote?'连接中断':'连接中';
 const values=Object.values(quotes),allFresh=['BTC','ETH','SOL'].every(symbol=>quotes[symbol]&&now-quotes[symbol].receivedAt<15000);
 $('widget-source').textContent=allFresh?'Hyperliquid':values.length?'部分行情未更新':'连接中';
 $('widget-received').textContent=values.length?'收到 '+timeLabel(Math.min(...values.map(item=>item.receivedAt))):'等待行情';
 $('list-source').textContent=allFresh?'Hyperliquid · 合约标记价格':'等待行情';
 $('feed-status').textContent=fresh?`Hyperliquid · 标记价 · ${timeLabel(quote.receivedAt)}`:quote?`连接中断 · 报价时间 ${timeLabel(quote.receivedAt)}`:(feedState==='connecting'?'正在连接 Hyperliquid…':'行情未连接');
}
const publicFeed=new NoscePublicMarket.PublicMarketFeed(quote=>{liveQuotes[quote.symbol]=quote;recordHistory(quote);scheduleMarketRender();},state=>{feedState=state;scheduleMarketRender();});
function runChosenFeed(){if(document.hidden)return;feedState='connecting';publicFeed.start();renderMarket();}
function stopChosenFeed(){publicFeed.stop();}
document.addEventListener('visibilitychange',()=>{stopChosenFeed();if(!document.hidden)runChosenFeed();});
window.addEventListener('pagehide',stopChosenFeed);window.addEventListener('pageshow',event=>{if(event.persisted)runChosenFeed();});
renderMarket();runChosenFeed();

// Island Pro is part of the planned NOSCE membership. No standalone checkout.

// One update per pointer frame, shared by the phone and every widget size.
const pointerTiltAllowed=matchMedia('(hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference)');
const resetPointerTilts=[];
function attachPointerTilt(surface,prefix){
 if(!surface)return;
 let frame=null,point=null;
 function reset(){
  if(frame!==null)cancelAnimationFrame(frame);
  frame=null;point=null;
  surface.classList.remove('is-tilting');
  surface.style.removeProperty(prefix+'rx');surface.style.removeProperty(prefix+'ry');
 }
 function follow(event){
  if(event.pointerType!=='mouse'||!pointerTiltAllowed.matches||document.hidden)return;
  point={x:event.clientX,y:event.clientY};
  if(frame!==null)return;
  frame=requestAnimationFrame(()=>{
   frame=null;
   if(!point||!pointerTiltAllowed.matches)return;
   // Measure the stable wrapper, including any in-progress size transition.
   const rect=surface.getBoundingClientRect();
   if(!rect.width||!rect.height)return;
   const x=Math.max(-1,Math.min(1,(point.x-rect.left)/rect.width*2-1));
   const y=Math.max(-1,Math.min(1,(point.y-rect.top)/rect.height*2-1));
   surface.classList.add('is-tilting');
   surface.style.setProperty(prefix+'rx',(-y*4.5).toFixed(2)+'deg');
   surface.style.setProperty(prefix+'ry',(x*6).toFixed(2)+'deg');
  });
 }
 surface.addEventListener('pointerenter',follow);
 surface.addEventListener('pointermove',follow);
 surface.addEventListener('pointerleave',reset);
 surface.addEventListener('pointercancel',reset);
 resetPointerTilts.push(reset);
}
attachPointerTilt(document.querySelector('.phone-motion'),'--phone-');
attachPointerTilt(document.querySelector('.widget-motion'),'--tilt-');
attachPointerTilt(document.querySelector('.mac-scene'),'--mac-');
function resetAllPointerTilts(){resetPointerTilts.forEach(reset=>reset());}
pointerTiltAllowed.addEventListener('change',resetAllPointerTilts);
window.addEventListener('blur',resetAllPointerTilts);
window.addEventListener('resize',resetAllPointerTilts);
window.addEventListener('scroll',resetAllPointerTilts,{passive:true});
window.addEventListener('pagehide',resetAllPointerTilts);
document.addEventListener('visibilitychange',()=>{if(document.hidden)resetAllPointerTilts();});
document.addEventListener('keydown',event=>{if(event.key==='Tab'||event.key==='Escape')resetAllPointerTilts();});
document.querySelectorAll('.size-switch button').forEach(button=>button.addEventListener('click',resetAllPointerTilts));


// The Mac demo uses the same live feed as the other surfaces; interactions stay local.
function animateMacPrice(element) {
 if (!rotationAllowed.matches || !element.closest('.demo-running')) return;
 for (const animation of element.getAnimations()) animation.cancel();
 element.animate([{ opacity: .55, transform: 'translateY(2px)' }, { opacity: 1, transform: 'translateY(0)' }], { duration: 280, easing: 'ease-out' });
}
function renderMacQuote(){
 const quote=liveQuotes[macCurrent],price=document.querySelector('[data-mac-price]');
 const text=quote?currency.format(quote.price):'—';
 if(price.textContent!==text&&quote){animateMacPrice(price);}
 price.textContent=text;price.classList.toggle('down',!!quote&&quote.change<0);
 document.querySelector('[data-mac-symbol]').textContent=macCurrent;
 document.querySelector('[data-mac-logo]').src='/site-assets/asset-'+macCurrent.toLowerCase()+'.svg';
 const fresh=quote&&Date.now()-quote.receivedAt<15000;
 $('mac-feed-state').textContent=fresh?'Hyperliquid · '+timeLabel(quote.receivedAt):quote?'连接中断':'连接中';
}
(()=>{
 const screen = document.querySelector('.mac-screen');
 const card = $('mac-floating-card');
 const menu = screen.querySelector('.mac-menu-quote');
 const panel = $('mac-menu-panel');
 const lock = screen.querySelector('[data-mac-lock]');
 const pin = screen.querySelector('[data-mac-pin]');
 const toggles = screen.querySelectorAll('[data-mac-toggle]');
 const dock = screen.querySelector('.mac-dock-island');
 const replay = document.querySelector('.mac-replay');
 let visible = false, paused = false, timer = null, step = 0;
 let drag = null, x = 0, y = 0;

 function showMenu(open) {
  panel.hidden = !open;
  menu.setAttribute('aria-expanded', String(open));
 }
 function showCard(open) {
  card.hidden = !open;
  if (open) move(x, y);
  for (const toggle of toggles) toggle.setAttribute('aria-pressed', String(open));
 }
 function setLocked(locked) {
  lock.setAttribute('aria-pressed', String(locked));
  card.classList.toggle('is-locked', locked);
 }
 function move(nextX, nextY) {
  if (card.hidden) return;
  const margin = 4;
  const minX = (card.offsetWidth - screen.clientWidth) / 2 + margin;
  const minY = menu.closest('.mac-menubar').offsetHeight - card.offsetTop + margin;
  const maxY = screen.clientHeight - card.offsetTop - card.offsetHeight - margin;
  x = Math.max(minX, Math.min(-minX, nextX));
  y = Math.max(Math.min(minY, maxY), Math.min(maxY, nextY));
  card.style.setProperty('--card-x', x + 'px');
  card.style.setProperty('--card-y', y + 'px');
 }

 // Demonstrate the same controls that visitors can use inside the Mac.
 const actions = [
  [1700, 'menu', () => showMenu(true)],
  [2100, 'menu', () => showMenu(false)],
  [1100, 'drag', () => move(-Math.min(40, screen.clientWidth * .08), 12)],
  [1100, 'lock', () => setLocked(true)],
  [2300, 'menu', () => { macCurrent = macCurrent === 'BTC' ? 'ETH' : 'BTC'; renderMacQuote(); }],
  [2600, 'drag', () => { setLocked(false); move(0, 0); }],
 ];
 function sync() {
  clearTimeout(timer);
  replay.hidden = !rotationAllowed.matches;
  const label = paused ? '播放自动演示' : '暂停自动演示';
  replay.setAttribute('aria-label', label);
  replay.title = label;
  replay.firstElementChild.textContent = paused ? '▶' : 'Ⅱ';
  const playing = visible && !document.hidden && rotationAllowed.matches && !paused;
  screen.classList.toggle('demo-running', playing);
  if (!playing) return;
  const [delay, phase, action] = actions[step];
  timer = setTimeout(() => {
   screen.dataset.step = phase;
   action();
   step = (step + 1) % actions.length;
   sync();
  }, delay);
 }
 function pause() {
  if (paused) return;
  paused = true;
  sync();
 }
 replay.addEventListener('click', () => {
  if (paused) {
   showMenu(false);
   showCard(true);
   setLocked(false);
   setPinned(true);
   move(0, 0);
   step = 0;
   delete screen.dataset.step;
  }
  paused = !paused;
  sync();
 });
 if ('IntersectionObserver' in window) {
  new IntersectionObserver(entries => { visible = entries[0].isIntersecting; sync(); }, { threshold: .5 }).observe(screen);
 } else { visible = true; sync(); }
 document.addEventListener('visibilitychange', sync);
 rotationAllowed.addEventListener('change', sync);
 window.addEventListener('pagehide', () => { clearTimeout(timer); screen.classList.remove('demo-running'); });
 window.addEventListener('pageshow', sync);

 screen.addEventListener('pointerdown', pause);
 screen.addEventListener('keydown', pause);
 screen.addEventListener('focusin', event => { if (event.target.matches(':focus-visible')) pause(); });
 menu.addEventListener('click', () => showMenu(panel.hidden));
 document.addEventListener('pointerdown', event => {
  if (!panel.hidden && !panel.contains(event.target) && !menu.contains(event.target)) {
   if (screen.contains(event.target)) pause();
   showMenu(false);
  }
 });
 for (const toggle of toggles) toggle.addEventListener('click', () => showCard(card.hidden));
 card.querySelector('.mac-window-close').addEventListener('click', () => { showCard(false); dock.focus(); });
 function setPinned(pinned) {
  pin.setAttribute('aria-pressed', String(pinned));
  card.classList.toggle('not-pinned', !pinned);
 }
 pin.addEventListener('click', () => setPinned(pin.getAttribute('aria-pressed') !== 'true'));
 lock.addEventListener('click', () => setLocked(!card.classList.contains('is-locked')));
 card.addEventListener('pointerdown', event => {
  if (card.classList.contains('is-locked') || event.button !== 0 || event.target.closest('button')) return;
  card.classList.add('is-dragging');
  drag = { id: event.pointerId, x: event.clientX, y: event.clientY };
  card.setPointerCapture(event.pointerId);
 });
 card.addEventListener('pointermove', event => {
  if (!drag || drag.id !== event.pointerId) return;
  move(x + event.clientX - drag.x, y + event.clientY - drag.y);
  drag.x = event.clientX;
  drag.y = event.clientY;
 });
 for (const event of ['pointerup', 'pointercancel', 'lostpointercapture']) {
  card.addEventListener(event, () => { drag = null; card.classList.remove('is-dragging'); });
 }
 card.addEventListener('keydown', event => {
  if (event.target !== card || card.classList.contains('is-locked')) return;
  const delta = { ArrowLeft: [-8, 0], ArrowRight: [8, 0], ArrowUp: [0, -8], ArrowDown: [0, 8] }[event.key];
  if (!delta) return;
  event.preventDefault();
  move(x + delta[0], y + delta[1]);
 });
 screen.addEventListener('keydown', event => {
  if (event.key === 'Escape' && !panel.hidden) { showMenu(false); menu.focus(); }
 });
 window.addEventListener('resize', () => move(x, y));
})();
