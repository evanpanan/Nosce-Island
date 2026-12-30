const {chromium}=require('playwright');
const fs=require('fs'),path=require('path'),assert=require('assert');
(async()=>{
const browser=await chromium.launch({headless:true,...(process.env.CHROMIUM_PATH?{executablePath:process.env.CHROMIUM_PATH}:{})});
const macRelease=require('../../public/site-assets/mac-release.json');
const androidRelease=require('../../public/site-assets/android-release.json');
const minimumMac=macRelease.minimum_macos.split('.')[0];
const money=new Intl.NumberFormat('zh-CN',{style:'currency',currency:'USD',minimumFractionDigits:2,maximumFractionDigits:2});

for(const width of [320,360,375,390,402,430,768,1024,1440]){
 const mobile=width<761, userAgent=mobile
  ? 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1'
  : 'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 Safari/605.1.15';
 const page=await browser.newPage({viewport:{width,height:900},reducedMotion:'reduce',locale:'zh-CN',isMobile:mobile,hasTouch:mobile,userAgent});
 const serve=route=>{let p=new URL(route.request().url()).pathname;if(p==='/api/public/downloads')return route.fulfill({json:{mac:macRelease,
  ios:width===430?'https://testflight.apple.com/join/fixture':null,
  android:width===1024?'https://example.com/official-android.apk':null,
  privacy:width===430?'https://example.com/privacy':null,
  terms:'javascript:alert(1)'}});if(p.startsWith('/api/'))return route.fulfill({json:{}});if(p.endsWith("/invite"))p+="/";let file=path.join(__dirname,'../../public',p.endsWith('/')?p+'index.html':p);if(!fs.existsSync(file))return route.abort();return route.fulfill({path:file});};
 await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
 await page.context().route('**/*',serve);
 await page.goto('http://nosce.test/?source=test');
 assert.equal(await page.locator('main > section').first().getAttribute('id'),mobile?'phone':'mac');
 assert.equal(await page.locator('h1').count(),1);
 assert.equal(await page.locator('.nav-download').getAttribute('href'),'#download');
 assert.match(await page.locator('.nav-download').textContent(),/下载 Island/);
 const globe=page.locator('.site-languages summary');
 await globe.click();
 assert.equal(await globe.locator('svg').evaluate(svg=>getComputedStyle(svg).transform),'none');
 assert.equal(await page.locator('.site-languages a[aria-current=page]').getAttribute('hreflang'),'zh-CN');
 const languageOption=page.locator('.site-languages a[aria-current=page]');
 const background=node=>getComputedStyle(node).backgroundColor;
 assert.equal(await globe.evaluate(background),'rgba(0, 0, 0, 0)');
 assert.equal(await languageOption.evaluate(background),'rgba(0, 0, 0, 0)');
 await page.keyboard.press('Escape');
 assert.equal(await page.locator('.site-languages').getAttribute('open'),null);
 if(width===390||width===1440){
  await page.locator('.nav-download').click();
  assert.equal(new URL(page.url()).hash,'#download');
  await page.evaluate(()=>{window.scrollTo({top:0,behavior:'instant'});});
  await globe.click();
  await page.locator('.site-languages a[hreflang^=fr]').click();
  await page.waitForURL('http://nosce.test/fr/?source=test');
  assert.equal(await page.evaluate(()=>window.scrollY),0);
  assert.equal(await page.locator('html').getAttribute('lang'),'fr-FR');
  await page.locator('.nav-download').click();
  await page.waitForURL('http://nosce.test/fr/?source=test#download');
  await page.waitForFunction(()=>document.querySelector('#download').getBoundingClientRect().top<110);
  await page.goto('http://nosce.test/zh/');
 }
 assert(await page.locator('#android-phone-download').isVisible());
 if(width===1024){
  await page.waitForFunction(()=>document.getElementById('android-phone-download').href==='https://example.com/official-android.apk');
  assert.equal(await page.locator('#android-phone-download').getAttribute('download'),null);
 }else{
  assert.equal(await page.locator('#android-phone-download').getAttribute('href'),androidRelease.path);
  assert.equal(await page.locator('#android-download').getAttribute('href'),androidRelease.path);
  assert.equal(await page.locator('#android-download-card .download-version').innerText(),androidRelease.version);
  assert.equal(await page.locator('#android-phone-download').getAttribute('download'),'');
 }
 if(mobile)assert.equal(await page.locator('.phone-downloads').evaluate(node=>node.firstElementChild.id),'ios-hero-status');
 assert.equal(await page.locator('footer a[href="/admin"]').count(),0);
 assert.equal(await page.locator('footer #terms-link').count(),0);
 if(width===430){
  await page.waitForFunction(()=>document.querySelector('#ios-hero-status a')?.href.includes('testflight.apple.com'));
  assert(await page.locator('#ios-hero-status a').isVisible());
  assert.equal(await page.locator('footer #privacy-link').getAttribute('href'),'https://example.com/privacy');
 }else{
  assert(await page.locator('#ios-hero-status').isVisible());
  assert.match(await page.locator('#ios-hero-status').textContent(),/iPhone 版暂未开放/);
  assert.equal(await page.locator('#ios-hero-status a').count(),0);
  assert.equal(await page.locator('#ios-download').getAttribute('aria-disabled'),'true');
  assert.equal(await page.locator('footer #privacy-link').count(),0);
 }
 assert.equal(await page.locator('#widgets .size-switch, #phone .asset-switch').count(),0);
 assert.equal(await page.locator('#widgets .widget-deck-card').count(),3);
 assert.equal(await page.locator('#widgets .widget-stage').getAttribute('data-active-size'),'medium');
 const bounds=await page.evaluate(()=>{const card=document.querySelector('.widget-deck-card[data-front] .market-widget'),stage=document.querySelector('.widget-stage');const c=card.getBoundingClientRect(),s=stage.getBoundingClientRect();return {left:c.left,right:c.right,top:c.top,bottom:c.bottom,sl:s.left,sr:s.right,st:s.top,sb:s.bottom,overflow:card.scrollWidth-card.clientWidth}});
 assert(bounds.left>=bounds.sl&&bounds.right<=bounds.sr&&bounds.top>=bounds.st&&bounds.bottom<=bounds.sb&&bounds.overflow<=1,JSON.stringify({width,bounds}));
 for(const asset of ['BTC','ETH','SOL']){
  await page.evaluate(asset=>selectAsset(asset),asset);
  await page.waitForFunction(()=>Array.from(document.querySelectorAll('[data-island-logo]')).every(x=>x.complete&&x.naturalWidth>0));
  for(const logo of await page.locator('[data-island-logo]').all()){
   assert((await logo.getAttribute('src')).endsWith('asset-'+asset.toLowerCase()+'.svg'));
   assert(await logo.evaluate(x=>x.complete&&x.naturalWidth>0));
  }
 }
 await page.waitForFunction(()=>document.querySelector('#mac-download').getAttribute('href'));
 assert.equal(await page.locator('#mac-download').getAttribute('href'),macRelease.url);
 assert.equal(await page.locator('#mac-version').innerText(),macRelease.version);
 assert((await page.locator('#mac-download').getAttribute('aria-disabled'))===null);
 assert((await page.locator('.mac-compatibility').innerText()).includes('Intel'));
 assert((await page.locator('.mac-compatibility').innerText()).includes('macOS '+minimumMac+'+'));
 assert((await page.locator('.mac-requirements').innerText()).includes('macOS '+minimumMac+'+'));
 assert((await page.locator('#mac-minimum-version').textContent())===minimumMac);
 assert.equal(await page.locator('#download .download-card').count(),3);
 assert.equal(await page.locator('#download #mac-zip,#download #mac-checksums,#download #mac-warning').count(),0);
 const downloadBoxes=await page.locator('#download .download-card').evaluateAll(cards=>cards.map(card=>{
  const box=card.getBoundingClientRect(), button=card.querySelector('.platform-download').getBoundingClientRect();
  return {left:box.left,top:box.top,bottom:box.bottom,width:box.width,buttonTop:button.top,buttonHeight:button.height};
 }));
 assert(downloadBoxes.every(card=>card.buttonHeight>=48));
 if(width>=900){
  assert(downloadBoxes.every(card=>Math.abs(card.buttonTop-downloadBoxes[0].buttonTop)<1&&Math.abs(card.width-downloadBoxes[0].width)<1),JSON.stringify({width,downloadBoxes}));
 }else{
  assert(downloadBoxes.every(card=>Math.abs(card.left-downloadBoxes[0].left)<1));
  assert(downloadBoxes[1].top>downloadBoxes[0].bottom&&downloadBoxes[2].top>downloadBoxes[1].bottom);
 }
 const desktopBounds=await page.locator('.mac-screen').evaluate(e=>({left:e.getBoundingClientRect().left,right:e.getBoundingClientRect().right}));
 assert(desktopBounds.left>=0&&desktopBounds.right<=width,JSON.stringify({width,desktopBounds}));
 await page.locator('.mac-screen').scrollIntoViewIfNeeded();
 await page.evaluate(()=>{publicFeed.stop();feedState='stream';for(const [symbol,price] of [['BTC',44000],['ETH',1400]])publicFeed.publishQuote({symbol,price,change:1.2,receivedAt:Date.now()});renderMarket();});
 assert((await page.locator('.mac-float [data-list-price="BTC"]').textContent())===money.format(44000));
 assert.equal(await page.locator('[data-mac-price]').getAttribute('data-quote-tone'),'neutral');
 await page.evaluate(()=>{publicFeed.publishQuote({symbol:'BTC',price:44001,change:-.4,receivedAt:Date.now()});renderMarket();});
 assert((await page.locator('.mac-float [data-list-price="BTC"]').textContent())===money.format(44001));
 assert.equal(await page.locator('[data-mac-price]').getAttribute('data-quote-tone'),'up');
 assert.equal(await page.locator('.mac-float [data-list-change="BTC"]').getAttribute('data-quote-tone'),'down');
 assert(await page.locator('[data-mac-price]').evaluate(e=>getComputedStyle(e).color===getComputedStyle(document.querySelector('.mac-float [data-list-price=BTC]')).color));
 if(width===1440){
  await page.evaluate(()=>selectAsset('BTC'));
  assert.equal(await page.locator('.mobile-trend-values [data-demo-price]').textContent(),money.format(44001));
  assert.equal(await page.locator('.pass-row [data-demo-price=BTC]').textContent(),money.format(44001));
  const contrast=await page.evaluate(()=>{
   const tones=(amount,change)=>[amount,change].map(s=>{
    const element=document.querySelector(s);
    return [element.dataset.quoteTone,getComputedStyle(element).color];
   });
   return [
    tones('[data-mac-price]','.mac-float [data-list-change=BTC]'),
    tones('.island-compact [data-price]','#island-change'),
    tones('[data-widget-price=BTC]','[data-widget-change=BTC]'),
    tones('[data-android-asset=BTC] [data-android-price]','[data-android-asset=BTC] [data-android-change]'),
    tones('.pass-row strong','.pass-row small'),
    tones('.mobile-trend-values strong','.mobile-trend-values span'),
   ];
  });
  for(const [[priceTone,priceColor],[changeTone,changeColor]] of contrast){
   assert.equal(priceTone,'up');
   assert.equal(changeTone,'down');
   assert.notEqual(priceColor,changeColor);
  }
  const links=page.locator('.footer-icons a');
  assert.equal(await links.count(),3);
  const source=page.url();
  for(const link of await links.all()){
   const href=await link.getAttribute('href');
   assert.equal(await link.getAttribute('target'),'_blank');
   assert.match(await link.getAttribute('rel'),/\bnoopener\b/);
   await page.context().route(href,route=>route.fulfill({body:'External destination fixture'}));
   const [popup]=await Promise.all([page.waitForEvent('popup'),link.click()]);
   await popup.waitForURL(href);
   assert.equal(page.url(),source);
   await popup.close();
  }
  await page.evaluate(()=>{feedState='reconnecting';renderMarket();});
  assert.match(await page.locator('#mac-feed-state').textContent(),/正在重连.*收到/);
  await page.evaluate(()=>{liveQuotes.BTC.receivedAt-=30000;renderMarket();});
  assert.match(await page.locator('#mac-feed-state').textContent(),/数据暂未更新.*收到/);
  assert.equal(await page.locator('.mac-float [data-list-price="BTC"]').textContent(),money.format(44001));
  assert.match(await page.locator('.mac-float [data-list-change="BTC"]').textContent(),/^24h /);
 }
 const card=page.locator('.mac-float');
 await page.locator('.mac-menu-quote').click();assert(await page.locator('.mac-menu-panel').isVisible());
 await page.locator('.mac-menu-app').click();assert(await page.locator('.mac-menu-panel').isHidden());
 await card.focus();await page.keyboard.press('ArrowRight');
 const moved=await card.evaluate(e=>e.style.getPropertyValue('--card-x'));assert(moved==='8px');
 assert.equal(await page.locator('.mac-replay').count(),0);
 await page.locator('[data-mac-lock]').click();await card.focus();await page.keyboard.press('ArrowRight');
 assert((await card.evaluate(e=>e.style.getPropertyValue('--card-x')))===moved);
 await page.locator('[data-mac-lock]').click();
 await page.locator('[data-mac-pin]').click();assert((await page.locator('[data-mac-pin]').getAttribute('aria-pressed'))==='false');
 const cardBounds=await card.evaluate(e=>{const c=e.getBoundingClientRect(),s=e.closest('.mac-screen').getBoundingClientRect();return{c:[c.left,c.top,c.right,c.bottom],s:[s.left,s.top,s.right,s.bottom]};});
 assert(cardBounds.c[0]>=cardBounds.s[0]&&cardBounds.c[1]>=cardBounds.s[1]&&cardBounds.c[2]<=cardBounds.s[2]&&cardBounds.c[3]<=cardBounds.s[3],JSON.stringify({width,cardBounds}));
 await card.locator('.mac-window-close').click();assert(await card.isHidden());
 await page.locator('.mac-dock-island').click();assert(await card.isVisible());
 if(width===1440){
  await page.locator('.mac-menu-quote').click();
  await page.locator('.mac-menu-panel [data-mac-toggle]').click();assert(await card.isHidden());
  await page.locator('.mac-menu-panel [data-mac-toggle]').click();assert(await card.isVisible());
  await page.keyboard.press('Escape');
  const start=await card.boundingBox();
  await page.mouse.move(start.x+25,start.y+6);
  await page.mouse.down();
  await page.mouse.move(start.x-25,start.y+20,{steps:5});
  await page.mouse.up();
  assert((await card.boundingBox()).x<start.x-35);
  await page.mouse.move(0,0);
  await page.evaluate(async()=>{
   document.activeElement.blur();
   window.scrollTo({top:document.body.scrollHeight,behavior:'instant'});
   await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
  });
  await page.emulateMedia({reducedMotion:'no-preference'});
  await page.locator('.mac-screen').evaluate(e=>e.scrollIntoView({block:'center',behavior:'instant'}));
  await page.waitForFunction(()=>document.querySelector('.mac-screen').dataset.step==='menu');
  assert(await page.locator('.mac-menu-panel').isVisible());
  const menuBox=await page.locator('.mac-menu-panel').boundingBox();
  const cardBox=await card.boundingBox();
  assert(cardBox && cardBox.x+cardBox.width<=menuBox.x,'Mac demo hides the live price');
  await page.waitForFunction(()=>document.querySelector('[data-mac-lock]').getAttribute('aria-pressed')==='true');
  assert(parseFloat(await card.evaluate(e=>e.style.getPropertyValue('--card-x')))<0);
  await page.locator('.mac-screen').hover();
  assert(await page.locator('.mac-screen').evaluate(e=>!e.classList.contains('demo-running')));
  if(process.env.MAC_DEMO_SCREENSHOT)await page.locator('#mac').screenshot({path:process.env.MAC_DEMO_SCREENSHOT});
 }
 assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'Page overflows at '+width);
 if(width===390 || width===1440){
  const code='012345abcdef';
  await page.emulateMedia({reducedMotion:mobile?'reduce':'no-preference'});
  await page.goto('http://nosce.test/zh/invite');
  assert.equal(await page.isDisabled('.invite-art'),mobile);
  assert.equal(await page.locator('.plane').evaluate(e=>e.getAnimations().length>0),!mobile);
  assert(await page.locator('#compose [data-guest]:visible').count()===0);
  await page.fill('#entry','not-a-code');
  await page.click('#invite-form [type=submit]');
  assert(await page.isVisible('#invalid'));
  await page.fill('#entry','https://island.nosce.xyz/?invite='+code+'#download');
  await page.click('#invite-form [type=submit]');
  assert.equal(await page.inputValue('#share-url'),'https://island.nosce.xyz/invite?invite='+code);
  assert(await page.isVisible('#qr'));
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await page.click('#preview');
  assert(await page.isVisible('#poster[open]'));
  assert.equal(await page.locator('#poster-image').evaluate(i=>i.naturalWidth),900);
  await page.keyboard.press('Escape');
  assert(await page.isHidden('#poster'));
  await page.click('#edit');
  await page.click('#clear');
  assert.equal(await page.inputValue('#entry'),'');
  await page.evaluate(()=>{window.sameInvitePage=true;});
  await page.click('#accept');
  assert.equal(new URL(page.url()).search,'?join=1');
  await page.fill('#entry',code.toUpperCase());
  await page.click('#invite-form [type=submit]');
  assert.equal(await page.getAttribute('#open-island','href'),'nosceisland://invite/'+code);
  assert.equal(await page.locator('#platforms #mac-link').getAttribute('href'),macRelease.url);
  assert.equal(await page.locator('#platforms a[download]').getAttribute('href'),androidRelease.path);
  assert(await page.evaluate(()=>window.sameInvitePage));
  await page.goBack();
  await page.waitForSelector('#to-host');
  const [hostTab]=await Promise.all([page.waitForEvent('popup'),page.click('#to-host')]);
  await hostTab.waitForSelector('#accept');
  assert.equal(hostTab.url(),'http://nosce.test/zh/invite');
  assert.equal(new URL(page.url()).search,'?join=1');
  await hostTab.close();
  await page.goto('http://nosce.test/?invite='+code+'#download',{waitUntil:'commit'});
  await page.waitForSelector('#open-island');
  assert.equal(await page.getAttribute('#open-island','href'),'nosceisland://invite/'+code);
  assert(await page.isHidden('#compose'));
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
 }
 console.log(width+': widgets, Island logos and Universal Mac download fit');await page.close();
}
await browser.close();
})().catch(e=>{console.error(e);process.exit(1)});

