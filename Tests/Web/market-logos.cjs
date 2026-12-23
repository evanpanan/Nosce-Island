const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
const fs=require('node:fs');
const {inflateRawSync}=require('node:zlib');
const {createHash}=require('node:crypto');
const root=path.join(__dirname,'../../public');
const site='https://island.nosce.xyz';
const csp=require('../../vercel.json').headers.find(x=>x.source.endsWith(')/chart/:path*')).headers
  .find(x=>x.key==='Content-Security-Policy').value;

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1360,height:960},locale:'zh-CN'});
    const errors=[],external=[];
    let items=['bn:AAVEUSDT'];
    page.on('pageerror',e=>errors.push(e.message));
    page.setDefaultTimeout(5000);
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
    await page.route('**/*',route=>{
      const request=route.request(),url=new URL(request.url());
      if(url.origin==='https://www.nosce.xyz'){
        const headers={'Access-Control-Allow-Origin':site,'Access-Control-Allow-Credentials':'true'};
        if(url.pathname.endsWith('/session'))return route.fulfill({headers,json:{authenticated:true}});
        if(url.pathname.endsWith('/watchlist'))return route.fulfill({headers,json:{account:'b'.repeat(32),items}});
      }
      if(url.origin!==site && request.resourceType()==='image'){
        external.push([url.href,request.headers().referer]);
        if(url.pathname==='/symbol/BTC.png')
          return route.fulfill({path:path.join(root,'site-assets/island-touch.png')});
      }
      if(url.origin!==site || url.pathname.startsWith('/api/'))return route.abort();
      const chart=url.pathname.endsWith('/chart/');
      return route.fulfill({path:path.join(root,url.pathname,chart?'index.html':''),
        headers:chart?{'Content-Security-Policy':csp}:{}});
    });
    const open=async(market,symbol)=>{
      await page.goto(site+'/zh/chart/?market='+market+'&symbol='+symbol);
      if(market!=='bn')await page.click('#markets [data-market='+market+']');
    };
    const active=page.locator('#symbols [aria-pressed=true] .market-icon');
    await open('crypto','HYPE');
    await active.locator('img.hype').waitFor();
    await page.click('#markets [data-market=hk]');
    await page.waitForFunction(()=>document.querySelectorAll('#symbols canvas').length===8);
    const marks=await page.locator('#symbols canvas').evaluateAll(tiles=>tiles.map(t=>t.toDataURL()));
    assert.equal(new Set(marks).size,8);
    for(const [venue,name] of [['crypto','SUI'],['bn','AAVEUSDT']]){
      await open(venue,name);
      await active.locator('canvas').waitFor();
    }
    // The same underlying asset can have a different contract multiplier on each venue.
    items=['hl:kPEPE','bn:1000PEPEUSDT','hl:kNEIRO','hl:BLUR','hl:IO','bn:STABLEUSDT',
      'bn:DRIFTUSDT','bn:1000000MOGUSDT','bn:ZEREBROUSDT','bn:ATHUSDT'];
    await page.goto(site+'/zh/chart/');
    await page.waitForFunction(n=>document.querySelectorAll('#symbols canvas').length===n,items.length);
    const icons=await page.locator('#symbols canvas').evaluateAll(tiles=>tiles.map(t=>t.toDataURL()));
    assert.equal(icons[0],icons[1]);
    assert.equal(new Set(icons).size,items.length-1);
    assert.equal(await page.locator('#symbols .light-mark').count(),2);
    for(const theme of ['light','dark']){
      if(theme==='dark')await page.click('#theme');
      assert.equal(await page.locator('body').evaluate(b=>b.classList.contains('dark')),theme==='dark');
      assert.equal(await page.locator('#symbols .light-mark').first().evaluate(t=>getComputedStyle(t).backgroundColor),'rgb(16, 43, 50)');
    }
    assert.equal(await page.evaluate(()=>performance.getEntriesByType('resource').filter(e=>e.name.endsWith('/coin-logos.png')).length),1);
    await open('crypto','KLUNC');
    assert.equal(await page.innerText('#instrument'),'kLUNC');
    await active.locator('canvas').waitFor();
    await page.setViewportSize({width:390,height:844});
    await page.goto(site+'/zh/chart/');
    const lastIcon=page.locator('#symbols .market-icon[data-symbol=ATHUSDT]');
    await lastIcon.scrollIntoViewIfNeeded();
    await lastIcon.locator('canvas').waitFor();
    assert.equal(await lastIcon.evaluate(t=>t.clientWidth),17);
    await page.setViewportSize({width:1360,height:960});
    items=['bn:AAVEUSDT'];
    const keys=(await page.locator('#symbols').getAttribute('data-issuers')).split(' ').filter(Boolean);
    const listings=inflateRawSync(fs.readFileSync(path.join(root,'site-assets/us-listings.deflate'))).toString();
    const tickers=listings.split('\n').map(line=>line.split('\t')[0]);
    const reviewed=tickers.filter(s=>keys.includes(createHash('sha256').update('us:'+s).digest('hex').slice(0,24)));
    assert.ok(reviewed.length);
    for(const symbol of reviewed){
      await open('us',symbol);
      await active.locator('img.issuer').waitFor();
      assert.equal(await active.locator('img').evaluate(i=>i.clientWidth),22);
    }
    assert.deepEqual(external,[]);
    // A US security with the same ticker as a coin must never get the token artwork.
    await open('us','BTC');
    await active.locator('img').waitFor();
    assert.deepEqual(external,[['https://images.financialmodelingprep.com/symbol/BTC.png',undefined]]);
    await page.setViewportSize({width:390,height:844});
    await open('us','INVALID');
    await active.scrollIntoViewIfNeeded();
    await page.waitForFunction(()=>performance.getEntriesByType('resource').some(r=>r.name.endsWith('/INVALID.png')));
    assert.equal(await active.textContent(),'IN');
    assert.equal(await active.locator('img').count(),0);
    assert.deepEqual(errors,[]);
    console.log('Verified local marks, issuer overrides, venue separation and unavailable artwork.');
  }finally{await browser.close();}
})();
