'use strict';
const $=id=>document.getElementById(id);
const pageLocale=document.documentElement.lang;
const messages=JSON.parse($('site-copy')?.content.textContent||'{}');
const copy=(source,...values)=>(messages[source]||source).replace(/\{(\d+)\}/g,(_,index)=>values[index]);
// Put the relevant product first when visitors use a supported phone.
function showPhoneHero(section, title){
 const mac=$('mac');
 mac.before($(section));
 for(const [id,tag] of [[title,'h1'],['mac-title','h2']]){
  const previous=$(id),heading=document.createElement(tag);
  heading.id=id;heading.append(...previous.childNodes);previous.replaceWith(heading);
 }
}
const androidVisitor=/Android/i.test(navigator.userAgent),iphoneVisitor=/iPhone|iPod/i.test(navigator.userAgent);
if (iphoneVisitor) {
 document.querySelector('.phone-downloads').prepend($('ios-hero-status'));
 $('android-phone-download').classList.remove('primary');
 showPhoneHero('phone','hero-title');
}else if(androidVisitor){
 showPhoneHero('phone','hero-title');
 $('widgets-title').textContent=copy('把自选行情放到桌面。');
 $('widget-description').textContent=copy('Android 自选与桌面小组件。');
 document.querySelector('.android-hero-action').hidden=false;
 document.querySelector('.widget-controls').hidden=true;
 const widget=document.querySelector('.market-widget');
 widget.dataset.size='small';widget.setAttribute('aria-label',copy('Android 小号组件示例'));
}
const island=$('island'),phoneStage=$('experience'),androidScene=$('android-scene'),androidRail=$('android-rail');
const phoneModeButtons=[...phoneStage.querySelectorAll('button[data-phone-mode]')];
const androidQuotes=[...androidRail.querySelectorAll('[data-android-asset]')];
const androidTrend=$('android-trend'),androidHome=$('android-home');
let pinned=false,hovered=false,focused=false,demoOpen=false,current='BTC';
let phoneMode='ios',androidSelected=null,railPosition=null,railGesture=null,ignoreRailClick=false;
function setPhoneMode(mode){
 const android=mode==='android';
 phoneMode=mode;
 phoneStage.dataset.phoneMode=mode;
 for(const button of phoneModeButtons)button.setAttribute('aria-pressed',String(button.dataset.phoneMode===mode));
 phoneStage.querySelector('.phone').setAttribute('aria-label',android?copy('模拟 Android 悬浮窗体验'):copy('模拟 iPhone 灵动岛体验'));
 island.hidden=android;
 androidScene.hidden=!android;
 phoneStage.querySelector('.asset-switch').hidden=android;
 if(android){
  pinned=hovered=focused=demoOpen=false;
  renderIsland();
  if(railPosition)moveAndroidRail(railPosition.x,railPosition.y);
 }
 renderMarket();
 syncRotation();
}

function showAndroidTrend(symbol){
 androidSelected=symbol;
 androidHome.hidden=!!symbol;
 androidTrend.hidden=!symbol;
 for(const button of androidQuotes){
  button.setAttribute('aria-pressed',String(button.dataset.androidAsset===symbol));
 }
 if(symbol){
  $('android-trend-title').textContent=copy('{0} 走势',symbol);
  renderAndroidQuotes();
  $('android-trend-back').focus({preventScroll:true});
 }
}
$('android-trend-back').addEventListener('click',()=>{
 const symbol=androidSelected;
 showAndroidTrend(null);
 androidQuotes.find(button=>button.dataset.androidAsset===symbol)?.focus({preventScroll:true});
});
androidRail.addEventListener('click',event=>{
 if(ignoreRailClick&&event.detail){ignoreRailClick=false;return;}
 const button=event.target.closest('[data-android-asset]');
 if(button)showAndroidTrend(button.dataset.androidAsset);
});
function moveAndroidRail(x,y){
 const limit=(value,min,max)=>Math.max(min,Math.min(max,value));
 railPosition={
  x:limit(x,6,androidScene.clientWidth-androidRail.offsetWidth-6),
  y:limit(y,44,androidScene.clientHeight-androidRail.offsetHeight-20),
 };
 androidRail.style.left=railPosition.x+'px';
 androidRail.style.top=railPosition.y+'px';
 androidRail.style.right='auto';
}
const phoneMotion=phoneStage.querySelector('.phone-motion');
androidRail.addEventListener('pointerdown',event=>{
 if(!event.isPrimary||event.button!==0)return;
 ignoreRailClick=false;
 railGesture={id:event.pointerId,startX:event.clientX,startY:event.clientY,x:androidRail.offsetLeft,y:androidRail.offsetTop};
 (event.target.closest('button')||androidRail).setPointerCapture(event.pointerId);
});
androidRail.addEventListener('pointermove',event=>{
 if(!railGesture||railGesture.id!==event.pointerId)return;
 const dx=event.clientX-railGesture.startX,dy=event.clientY-railGesture.startY;
 if(!ignoreRailClick){
  if(Math.hypot(dx,dy)<6)return;
  ignoreRailClick=true;
  androidRail.classList.add('is-dragging');
  phoneMotion.classList.add('is-overlay-dragging');
  resetAllPointerTilts();
  androidRail.setPointerCapture(event.pointerId);
 }
 moveAndroidRail(railGesture.x+dx,railGesture.y+dy);
});
for(const type of ['pointerup','pointercancel','lostpointercapture'])androidRail.addEventListener(type,event=>{
 if(!railGesture||event.pointerId!==railGesture.id||(type==='lostpointercapture'&&event.target!==androidRail))return;
 railGesture=null;
 androidRail.classList.remove('is-dragging');
 phoneMotion.classList.remove('is-overlay-dragging');
});
androidRail.addEventListener('keydown',event=>{
 if(event.key==='Escape'&&!androidTrend.hidden){$('android-trend-back').click();return;}
 if(event.target!==androidRail)return;
 const step={ArrowLeft:[-8,0],ArrowRight:[8,0],ArrowUp:[0,-8],ArrowDown:[0,8]}[event.key];
 if(!step)return;
 event.preventDefault();
 moveAndroidRail(androidRail.offsetLeft+step[0],androidRail.offsetTop+step[1]);
});
window.addEventListener('resize',()=>{
 if(phoneMode==='android'&&railPosition)moveAndroidRail(railPosition.x,railPosition.y);
});
function renderIsland(){const expanded=pinned||hovered||focused||demoOpen;island.classList.toggle('is-open',expanded);island.setAttribute('aria-expanded',String(expanded));island.querySelector('.island-expanded').setAttribute('aria-hidden',String(!expanded));island.querySelector('.island-compact').setAttribute('aria-hidden',String(expanded));island.setAttribute('aria-label',pinned?copy('收起 {0} 灵动岛演示；点击取消固定',current):expanded?copy('收起 {0} 灵动岛演示；点击固定',current):copy('展开 {0} 灵动岛演示；点击固定',current));}
island.addEventListener('pointerenter',event=>{if(event.pointerType==='mouse'){hovered=true;renderIsland();}});
island.addEventListener('pointerleave',()=>{hovered=false;renderIsland();});
island.addEventListener('focus',()=>{if(island.matches(':focus-visible')){focused=true;renderIsland();}});
island.addEventListener('blur',()=>{focused=false;renderIsland();});
island.addEventListener('click',()=>{pinned=!pinned;if(!pinned){hovered=false;focused=false;}renderIsland();});
island.addEventListener('keydown',event=>{if(event.key==='Escape'){pinned=false;focused=false;hovered=false;renderIsland();}});
function selectAsset(symbol){current=symbol;document.querySelectorAll('[data-asset]').forEach(item=>item.setAttribute('aria-pressed',String(item.dataset.asset===symbol)));renderMarket();renderIsland();}
document.querySelectorAll('[data-asset]').forEach(button=>button.addEventListener('click',()=>{rotationPausedUntil=Date.now()+12000;selectAsset(button.dataset.asset);}));
document.querySelectorAll('[data-size][type=button]').forEach(button=>button.addEventListener('click',()=>{const size=button.dataset.size;document.querySelectorAll('[data-size][type=button]').forEach(item=>item.setAttribute('aria-pressed',String(item===button)));const widget=document.querySelector('.market-widget');widget.dataset.size=size;widget.setAttribute('aria-label',({small:copy('小号小组件示例'),medium:copy('中号小组件示例'),large:copy('大号小组件示例')}[size]));renderMarket();}));
// Quiet asset rotation while the phone is visible; manual selection takes priority.
const rotationAllowed=matchMedia('(prefers-reduced-motion: no-preference)');
let rotation=null,rotationVisible=false,rotationPausedUntil=0;
function syncRotation(){
 clearInterval(rotation);rotation=null;
 if(phoneMode!=='ios'||document.hidden||!rotationVisible||!rotationAllowed.matches)return;
 rotation=setInterval(()=>{if(Date.now()<rotationPausedUntil)return;const symbols=['BTC','ETH','SOL'];selectAsset(symbols[(symbols.indexOf(current)+1)%symbols.length]);},6000);
}
document.addEventListener('visibilitychange',syncRotation);
rotationAllowed.addEventListener('change',syncRotation);
window.addEventListener('pagehide',()=>{clearInterval(rotation);rotation=null;});
window.addEventListener('pageshow',syncRotation);
if('IntersectionObserver' in window)new IntersectionObserver(entries=>{rotationVisible=entries[0].isIntersecting;syncRotation();},{threshold:.2}).observe($('experience'));
// Section entrances happen once; there are no decorative animation loops.
if('IntersectionObserver' in window&&!matchMedia('(prefers-reduced-motion: reduce)').matches){const observer=new IntersectionObserver(entries=>{for(const entry of entries){if(entry.isIntersecting){entry.target.classList.add('visible');observer.unobserve(entry.target);}}},{threshold:.08});document.querySelectorAll('.widget-copy,.download-heading,.faq>div:first-child').forEach(item=>{item.classList.add('reveal');observer.observe(item);});}
function safeHTTPS(value){try{const url=new URL(value);return url.protocol==='https:'&&!url.username&&!url.password?url.href:null;}catch{return null;}}
function syncAndroidPhoneDownload(){
 const published=$('android-download'),entry=$('android-phone-download');
 const href=published.getAttribute('href');
 if(!href)return;
 entry.setAttribute('href',href);
 for(const attribute of ['download','target','rel']){
  const value=published.getAttribute(attribute);
  if(value===null)entry.removeAttribute(attribute);
  else entry.setAttribute(attribute,value);
 }
 entry.textContent=published.hasAttribute('download')?copy('下载 Android 测试版'):published.textContent;
}
syncAndroidPhoneDownload();
function applyDownload(platform,value){
 const url=safeHTTPS(value);
 if(!url)return false;
 const link=$(platform+'-download');
 const isIOS=platform==='ios';
 const label=isIOS?(new URL(url).hostname==='testflight.apple.com'?copy('加入 iOS TestFlight 测试 ↗'):copy('获取 iOS 版本 ↗')):copy('获取 Android 版本 ↗');
 link.removeAttribute('download');link.href=url;link.target='_blank';link.rel='noopener noreferrer';link.removeAttribute('aria-disabled');link.textContent=label;
 $(platform+'-status').textContent=copy('可获取');
 $(platform+'-description').textContent=isIOS?copy('灵动岛与桌面小组件。'):copy('自选行情、悬浮窗、走势图与桌面小组件。');
 if(isIOS){
  const entry=link.cloneNode(true);
  entry.removeAttribute('id');
  entry.className=iphoneVisitor?'button primary':'button';
  $('ios-hero-status').replaceChildren(entry);
 }else{
  syncAndroidPhoneDownload();
 }
 return true;
}
function addLegalLink(key,label,value){
 const url=safeHTTPS(value);
 if(!url)return;
 const link=document.createElement('a');
 link.id=key+'-link';link.href=url;link.target='_blank';link.rel='noopener noreferrer';link.textContent=label;
 $('footer-links').prepend(link);
}
function applyMacDownload(release){
 if(!release||release.architectures?.join(',')!=='arm64,x86_64'||!['13.0','14.0'].includes(release.minimum_macos)||release.channel!=='beta'||release.notarized!==false)return false;
 const version=release.version;
 if(typeof version!=='string'||!/^\d+\.\d+\.\d+-beta\.\d+$/.test(version))return false;
 const url=safeHTTPS(release.url);
 const expected='https://github.com/evanpanan/Nosce-Island/releases/download/mac-v'+version+'/Nosce-Island-'+version+'-mac-universal.dmg';
 if(url!==expected||!/^[a-f0-9]{64}$/.test(release.sha256||''))return false;
 const link=$('mac-download');link.href=url;link.rel='noopener noreferrer';link.removeAttribute('aria-disabled');link.textContent=copy('下载 Mac 测试版（DMG）');
 $('mac-status').textContent=copy('测试版');$('mac-version').textContent=version;
 const minimum=release.minimum_macos.split('.')[0];
 for(const info of document.querySelectorAll('.mac-requirements,.mac-compatibility')) info.textContent=copy('macOS {0}+ · Apple 芯片与 Intel',minimum);
 $('mac-minimum-version').textContent=minimum;
 return true;
}
let macDownloadReady=false,otherDownloadReady=$('android-download').hasAttribute('href'),downloadStatusError=false;
function renderDownloadNote(){
 const note=$('download-note');note.hidden=macDownloadReady||otherDownloadReady||!downloadStatusError;note.textContent=note.hidden?'':copy('下载状态暂不可用，请刷新重试。');
}
// Mac releases are static public metadata: database outages must not hide downloads.
(async()=>{try{const response=await fetch('/site-assets/mac-release.json',{signal:AbortSignal.timeout(8000),credentials:'omit',cache:'no-store'});if(!response.ok)throw new Error('Unavailable');macDownloadReady=applyMacDownload(await response.json());}catch{downloadStatusError=true;}renderDownloadNote();})();
(async()=>{try{const response=await fetch('/api/public/downloads',{signal:AbortSignal.timeout(8000),credentials:'omit'});if(!response.ok)throw new Error('Unavailable');const data=await response.json();const iosReady=applyDownload('ios',data.ios);const androidReady=applyDownload('android',data.android);otherDownloadReady=iosReady||androidReady||otherDownloadReady;addLegalLink('terms',copy('用户协议'),data.terms);addLegalLink('privacy',copy('隐私政策'),data.privacy);}catch{downloadStatusError=true;}renderDownloadNote();})();
$('year').textContent=String(new Date().getFullYear());

// A single public connection feeds every surface on the website, not the iOS widgets.
let feedState='connecting',marketRenderTimer=null;
let macCurrent='BTC';
const liveQuotes={},histories={BTC:[],ETH:[],SOL:[]};
const currency=new Intl.NumberFormat(pageLocale,{style:'currency',currency:'USD',minimumFractionDigits:2,maximumFractionDigits:2});
const railAmount=new Intl.NumberFormat(pageLocale,{minimumFractionDigits:2,maximumFractionDigits:2});
const timeLabel=value=>{
 const date=new Date(value);
 const time=date.toLocaleTimeString(pageLocale,{hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
 return date.toDateString()===new Date().toDateString()?time:date.toLocaleDateString(pageLocale)+' '+time;
};
const healthLabels={current:copy('正常更新'),reconnecting:copy('正在重连'),outdated:copy('数据暂未更新'),connecting:copy('正在连接')};
function showHealth(element,quotes,{time=false,source=false}={}){
 const health=NoscePublicMarket.quoteHealth(quotes,Date.now(),feedState);
 element.dataset.health=health.state;
 const parts=[healthLabels[health.state]];
 if(source)parts.unshift(copy('Hyperliquid · 合约标记价'));
 if(time&&health.lastReceived!=null)parts.push(copy('收到 {0}',timeLabel(health.lastReceived)));
 const label=parts.join(' · ');
 if(element.textContent!==label)element.textContent=label;
 return health;
}
const percent=new Intl.NumberFormat(pageLocale,{style:'percent',signDisplay:'always',minimumFractionDigits:2,maximumFractionDigits:2});
const formatPercent=value=>Number.isFinite(value)?percent.format(value/100):'—';
const formatChange=value=>Number.isFinite(value)?copy('24h {0}',formatPercent(value)):'—';
function chartPath(values,height){if(values.length<2)return '';const low=Math.min(...values),high=Math.max(...values),span=high-low;return values.map((value,index)=>`${index?'L':'M'}${(index*300/(values.length-1)).toFixed(2)} ${(span?height-4-(value-low)/span*(height-8):height/2).toFixed(2)}`).join(' ');}
function recordHistory(quote){const values=histories[quote.symbol];values.push(quote.price);if(values.length>60)values.shift();}
function scheduleMarketRender(){if(!marketRenderTimer)marketRenderTimer=setTimeout(()=>{marketRenderTimer=null;renderMarket();},700);}
function renderAndroidQuotes(){
 for(const button of androidQuotes){
  const symbol=button.dataset.androidAsset,quote=liveQuotes[symbol];
  const amount=button.querySelector('[data-android-price]'),change=button.querySelector('[data-android-change]');
  const state=NoscePublicMarket.quoteHealth([quote],Date.now(),feedState).state;
  const formatted=quote?railAmount.format(quote.price):'—';
  const changeLabel=quote?formatPercent(quote.change):'—';
  amount.textContent=formatted;
  change.textContent=changeLabel;
  for(const item of [amount,change]){
   item.classList.toggle('quoted',!!quote&&Number.isFinite(quote.change));
   item.classList.toggle('down',!!quote&&quote.change<0);
  }
  button.toggleAttribute('data-quote-outdated',state==='outdated');
  button.setAttribute('aria-label',[symbol,formatted,quote?formatChange(quote.change):healthLabels[state],copy('查看走势')].join(' · '));
 }
 if(!androidSelected)return;
 const quote=liveQuotes[androidSelected],values=histories[androidSelected];
 $('android-trend-price').textContent=quote?currency.format(quote.price):'—';
 $('android-trend-chart').querySelector('path').setAttribute('d',chartPath(values,92));
 $('android-trend-history').textContent=values.length>1?copy('本次浏览走势'):copy('等待本次浏览行情');
}
function renderMarket(){
 const quotes=liveQuotes,quote=quotes[current],modeHistory=histories;
 document.querySelectorAll('[data-symbol]').forEach(item=>item.textContent=current);
 document.querySelectorAll('[data-island-logo]').forEach(item=>item.setAttribute('src','/site-assets/asset-'+current.toLowerCase()+'.svg'));
 document.querySelectorAll('[data-price]').forEach(item=>{item.textContent=quote?currency.format(quote.price):'—';item.classList.toggle('down',!!quote&&quote.change<0);});
 $('island-change').textContent=quote?formatChange(quote.change):'—';$('island-change').classList.toggle('down',!!quote&&quote.change<0);
 document.querySelectorAll('[data-widget-price],[data-list-price],[data-widget-change],[data-list-change]').forEach(item=>{const symbol=item.dataset.widgetPrice||item.dataset.listPrice||item.dataset.widgetChange||item.dataset.listChange,q=quotes[symbol],isPrice=item.hasAttribute('data-widget-price')||item.hasAttribute('data-list-price');const text=q?(isPrice?currency.format(q.price):formatChange(q.change)):'—';if(item.closest('.mac-screen')&&item.textContent!==text&&q&&isPrice){animateMacPrice(item);}item.textContent=text;item.classList.toggle('down',!!q&&q.change<0);if(item.hasAttribute('data-list-price')){const parent=item.closest('.quote-value');const row=parent.closest('.mac-demo-row');row?.toggleAttribute('data-quote-outdated',NoscePublicMarket.quoteHealth([q],Date.now(),feedState).state==='outdated');parent.classList.toggle('negative',!!q&&q.change<0);parent.classList.toggle('positive',!q||q.change>=0);}});
 renderMacQuote();
 const islandGraph=$('island-chart').querySelector('path');islandGraph.setAttribute('d',chartPath(modeHistory[current],44));
 document.querySelectorAll('.widget-asset').forEach(item=>{const symbol=item.querySelector('[data-widget-price]').dataset.widgetPrice,path=item.querySelector('.sparkline path');if(path)path.setAttribute('d',chartPath(modeHistory[symbol],48));});
 showHealth($('island-source'),[quote]);
 renderAndroidQuotes();
 const phoneQuotes=phoneMode==='android'?androidQuotes.map(button=>quotes[button.dataset.androidAsset]):[quote];
 showHealth($('feed-status'),phoneQuotes,{time:true,source:true});
 const size=document.querySelector('.market-widget').dataset.size;
 const widgetQuotes=['BTC','ETH','SOL'].slice(0,({small:1,medium:2,large:3})[size]).map(symbol=>quotes[symbol]);
 const health=showHealth($('widget-source'),widgetQuotes);
 $('widget-received').textContent=health.lastReceived==null?copy('等待行情'):copy('收到 {0}',timeLabel(health.lastReceived));
}
const publicFeed=new NoscePublicMarket.PublicMarketFeed(quote=>{liveQuotes[quote.symbol]=quote;recordHistory(quote);scheduleMarketRender();},state=>{feedState=state;scheduleMarketRender();});
function runChosenFeed(){if(document.hidden)return;feedState='connecting';publicFeed.start();renderMarket();}
function stopChosenFeed(){publicFeed.stop();}
document.addEventListener('visibilitychange',()=>{stopChosenFeed();if(!document.hidden)runChosenFeed();});
window.addEventListener('pagehide',stopChosenFeed);window.addEventListener('pageshow',event=>{if(event.persisted)runChosenFeed();});
setPhoneMode(androidVisitor?'android':'ios');runChosenFeed();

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
  if(event.pointerType!=='mouse'||!pointerTiltAllowed.matches||document.hidden||surface.classList.contains('is-overlay-dragging'))return;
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
 const health=showHealth($('mac-menu-feed-state'),[quote],{time:true});
 const menu=price.closest('button');
 menu.dataset.health=health.state;
 menu.setAttribute('aria-label',[macCurrent,text,healthLabels[health.state]].join(' · '));
 showHealth($('mac-feed-state'),[liveQuotes.BTC,liveQuotes.ETH],{time:true});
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
  const label = paused ? copy('播放自动演示') : copy('暂停自动演示');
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
