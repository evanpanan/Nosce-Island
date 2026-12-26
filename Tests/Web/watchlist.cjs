const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
const site='https://island.nosce.xyz', main='https://www.nosce.xyz';
const cors={'Access-Control-Allow-Origin':site,'Access-Control-Allow-Credentials':'true'};
const csp=require('../../vercel.json').headers.find(x=>x.source.endsWith(')/chart/:path*')).headers
  .find(x=>x.key==='Content-Security-Policy').value;

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({locale:'zh-CN',viewport:{width:1280,height:820}});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    page.setDefaultTimeout(4500);
    const account='b'.repeat(32);
    let items=['bn:ETHUSDT','hl:ETH','stock:HKEX:0700'],signedIn=true,offline=false,watchCalls=0;
    let holdWatch;
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
    await page.route('**/*',async route=>{
      const req=route.request(),url=new URL(req.url());
      if(url.origin===main){
        if(url.pathname.endsWith('/session'))return offline?route.abort():route.fulfill({headers:cors,json:{authenticated:signedIn}});
        watchCalls++;
        if(holdWatch)await holdWatch;
        assert.equal(url.pathname,'/api/island/watchlist');
        if(!signedIn)return route.fulfill({headers:cors,status:401});
        assert.equal(await req.headerValue('origin'),site);
        if(req.method()==='POST'){
          const payload=JSON.parse(req.postData());
          assert.equal(payload.account,account);
          assert.deepEqual(payload.base,items);
          items=payload.items;
        }
        return route.fulfill({headers:cors,json:{items,account}});
      }
      if(url.pathname==='/api/public/contract-stats')return route.abort();
      if(url.pathname==='/api/public/chart-quotes'){
        const names=url.searchParams.get('symbols').split(',');
        const previous=url.searchParams.get('market')==='bn'?210:200;
        return route.fulfill({json:Object.fromEntries(names.map(n=>[n,{price:198,previous}]))});
      }
      if(url.pathname==='/api/public/candles'){
        const {market,symbol,interval}=Object.fromEntries(url.searchParams);
        const bars=Array.from({length:100},(_,i)=>[Date.now()-(100-i)*900000,200,210,190,201,10]);
        return route.fulfill({json:{market,symbol,interval,bars,source:market==='bn'?'Binance Futures':'Test'}});
      }
      if(url.origin!==site)return route.abort();
      const chart=url.pathname.endsWith('/chart/');
      return route.fulfill({path:path.join(__dirname,'../../public',url.pathname,chart?'index.html':''),
        headers:chart?{'Content-Security-Policy':csp}:{}});
    });
    const tab=page.locator('[data-market=favorites]');
    await page.goto(site+'/zh/chart/');
    await page.waitForSelector('#symbols [data-source=Binance]');
    assert.equal(await page.innerText('#instrument'),'ETHUSDT');
    await page.waitForSelector('#symbols [data-direction=down]');
    const row=page.locator('#symbols [data-source=Binance]');
    await row.locator('.market-icon img[src$="asset-eth.svg"]').waitFor();
    await page.waitForSelector('#symbols [data-source=HKEX] [data-symbol="00700"] canvas');
    assert.equal(await row.locator('.pair').textContent(),'ETH/USDT');
    assert.equal(await row.locator('.last').textContent(),'201.00');
    assert.equal(await row.locator('.change').textContent(),'-4.29%');
    assert(!/Binance|Hyperliquid|HKEX/.test(await page.innerText('#symbols')));
    assert.match(await page.title(),/^201.00 ETH\/USDT · Binance Futures/);
    for(const width of [1280,1001,320,390]){
      await page.setViewportSize({width,height:830});
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),width);
      assert.equal(await page.locator('#symbols button').count(),3);
    }
    await page.setViewportSize({width:1280,height:830});
    await page.click('#symbols [data-source=Hyperliquid]');
    assert.equal(await page.innerText('#instrument'),'ETH');
    await page.click('[data-interval="1h"]');
    const selectedURL=page.url();
    await page.reload();
    await page.waitForSelector('#symbols [data-source=Hyperliquid][aria-pressed=true]');
    assert.equal(await tab.getAttribute('aria-pressed'),'true');
    assert.equal(await page.innerText('#instrument'),'ETH');
    assert.equal(await page.getAttribute('[data-interval="1h"]','aria-pressed'),'true');
    assert.equal(page.url(),selectedURL);
    await page.click('#symbols [data-source=HKEX]');
    assert.equal(await page.innerText('#instrument'),'00700');
    await page.click('#favorite');
    await page.waitForSelector('#favorite[aria-pressed=false]:enabled');
    assert.deepEqual(items,['bn:ETHUSDT','hl:ETH']);
    await page.click('[data-market=us]');
    await page.click('#favorite');
    await page.waitForSelector('#favorite[aria-pressed=true]:enabled');
    assert.equal(items.at(-1),'stock:NASDAQ:AAPL');
    await page.click('[data-market=favorites]');
    await page.dragAndDrop('#symbols [data-source=NASDAQ]','#symbols [data-source=Binance]');
    await page.waitForSelector('#symbols [data-source=NASDAQ]:first-child');
    assert.equal(items[0],'stock:NASDAQ:AAPL');
    items=['hl:SOL','stock:HKEX:0700'];
    await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
    await page.waitForSelector('#symbols [data-source=HKEX]');
    signedIn=false;
    await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
    await page.waitForSelector('#favorite',{state:'hidden'});
    assert.equal(await page.locator('[data-source]').count(),0);
    await page.waitForSelector('#watchLogin');
    const before=watchCalls;
    assert.equal(await tab.getAttribute('aria-pressed'),'true');
    await page.goto(site+'/zh/chart/?market=us&symbol=MSFT&interval=4h');
    await page.waitForSelector('.site-account[data-session=guest]');
    assert.equal(await tab.getAttribute('aria-pressed'),'true');
    assert(await page.isHidden('#lookup'));
    assert.equal(await page.innerText('#instrument'),'MSFT');
    await page.waitForSelector('#watchLogin');
    const original=page.url();
    assert.equal(await page.innerText('#watchLogin'),'登录');
    assert.equal(await page.getAttribute('#watchLogin','href'),main+'/');
    assert.equal(await page.getAttribute('#watchLogin','target'),'_blank');
    assert.equal(await page.locator('aside :is(a,button,input):visible:not(#markets *)').count(),1);
    for(const width of [1280,1001,390,320]){
      await page.setViewportSize({width,height:830});
      const gate=await page.locator('#watchGate').boundingBox();
      const link=await page.locator('#watchLogin').boundingBox();
      assert(Math.abs(link.x+link.width/2-gate.x-gate.width/2)<1);
      assert(Math.abs(link.y+link.height/2-gate.y-gate.height/2)<1);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),width);
    }
    await page.click('[data-market=us]');
    assert(await page.isVisible('#lookup'));
    await tab.click();
    assert.equal(watchCalls,before);
    offline=true;
    await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
    await page.waitForSelector('#watchOffline');
    assert(await page.isHidden('#watchLogin'));
    offline=false;
    await page.click('#watchOffline');
    await page.waitForSelector('#watchLogin');
    signedIn=true;
    await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
    await page.waitForSelector('#symbols [data-source=Hyperliquid]');
    assert.equal(await page.url(),original);
    assert(await page.isHidden('#watchGate'));
    assert(await page.isVisible('#lookup'));
    assert.equal(await tab.getAttribute('aria-pressed'),'true');
    assert.equal(await page.locator('#symbols button').count(),items.length);
    // A late initial sync must not undo a market switch made while waiting.
    let releaseWatch;
    holdWatch=new Promise(resolve=>{releaseWatch=resolve;});
    const pending=page.waitForRequest(main+'/api/island/watchlist');
    await page.goto(site+'/zh/chart/');
    await pending;
    assert.equal(await tab.getAttribute('aria-pressed'),'true');
    await page.click('[data-market=crypto]');
    releaseWatch();
    await page.waitForSelector('#favorite');
    assert.equal(await page.getAttribute('[data-market=crypto]','aria-pressed'),'true');
    assert.equal(await page.innerText('#instrument'),'BTC');
    assert.deepEqual(errors,[]);
    console.log('Verified web watchlist venue, add, removal, drag order, refresh, guest layout and shared sign-in/out');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1});
