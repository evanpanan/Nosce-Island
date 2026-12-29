const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
const site='https://island.nosce.xyz',main='https://www.nosce.xyz';
const headers={'Access-Control-Allow-Origin':site,'Access-Control-Allow-Credentials':'true'};
const csp=require('../../vercel.json').headers.find(x=>x.source.endsWith(')/chart/:path*')).headers
  .find(x=>x.key==='Content-Security-Policy').value;

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({locale:'zh-CN',viewport:{width:1280,height:820}});
    const errors=[],requests=[];
    let account='a'.repeat(32),outage=false,backup=false;
    const items=['hl:BTC'];
    page.on('pageerror',e=>errors.push(e.message));
    page.setDefaultTimeout(5000);
    const candles=price=>Array.from({length:100},(_,i)=>[Math.floor(Date.now()/900000)*900000-(99-i)*900000,200,210,190,price,10]);
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
    await page.route('**/*',async route=>{
      const req=route.request(),url=new URL(req.url());
      const {market,symbol,interval}=Object.fromEntries(url.searchParams);
      if(url.origin===main){
        if(url.pathname.endsWith('/session'))return route.fulfill({headers,json:{authenticated:true}});
        if(req.method()==='POST'){
          const body=JSON.parse(req.postData());
          assert.equal(body.account,account);
          if(body.items.some(id=>id.startsWith('okx:')))
            return route.fulfill({headers,status:400,json:{detail:'invalid_watchlist'}});
          assert.deepEqual(body.items,items);
          assert.deepEqual(body.base,items);
        }
        return route.fulfill({headers,json:{items,account}});
      }
      if(url.hostname==='fapi.binance.com'){
        if(url.pathname.endsWith('/klines')){
          assert.equal(url.searchParams.get('symbol'),'BTCUSDT');
          return route.fulfill({headers,json:candles(205)});
        }
        assert.equal(url.pathname,'/fapi/v1/ticker/24hr');
        return route.fulfill({headers,json:[
          {symbol:'ETHUSDT',lastPrice:'203',openPrice:'200',closeTime:Date.now()},
          {symbol:'SOLUSDT',lastPrice:'204',openPrice:'200',closeTime:Date.now()-120000}
        ]});
      }
      if(url.hostname==='www.okx.com'){
        assert.equal(url.searchParams.get('instId'),'BTC-USDT');
        if(!backup)return route.abort();
        return route.fulfill({headers,json:{code:'0',data:candles(204).reverse()}});
      }
      if(url.origin!==site)return route.abort();
      if(url.pathname==='/api/public/okx-markets')return route.fulfill({json:['BTC-USDT','BTC-USDT-SWAP','DOGE-USDT']});
      if(url.pathname==='/api/public/contract-stats'){
        requests.push(symbol);
        return route.fulfill({json:{market,symbol,interval,funding:-0.0001,oi:[[Date.now(),180]],sampledAt:Date.now()}});
      }
      if(url.pathname==='/api/public/chart-quotes')return route.fulfill({json:{}});
      if(url.pathname==='/api/public/candles'){
        if(outage)return route.fulfill({status:503});
        const swap=symbol.endsWith('-SWAP');
        const source=market==='okx'?(swap?'OKX Swap':'OKX Spot'):'Hyperliquid';
        return route.fulfill({json:{market,symbol,interval,bars:candles(market==='okx'?(swap?201:202):200),source}});
      }
      const chart=url.pathname.endsWith('/chart/');
      return route.fulfill({path:path.join(__dirname,'../../public',url.pathname,chart?'index.html':''),
        headers:chart?{'Content-Security-Policy':csp}:{}});
    });
    const oi=page.locator('[data-study=OI]');
    const price=n=>page.waitForFunction(n=>Number(document.querySelector('#price').textContent)===n,n);
    await page.goto(site+'/zh/chart/');
    await page.waitForSelector('#symbols button');
    await page.click('[data-market=crypto]');
    await page.click('[data-venue=okx]');
    await price(201);
    await page.waitForSelector('#okxSymbols option',{state:'attached'});
    assert.equal(await page.locator('#okxSymbols option').count(),1);
    await page.waitForFunction(()=>document.querySelector('#funding b').textContent==='-0.0100%');
    await oi.click();
    assert.equal(await oi.getAttribute('aria-pressed'),'true');
    await page.click('#favorite');
    await page.waitForSelector('#favorite[aria-pressed=true]');
    await page.click('[data-venue=spot]');
    await price(202);
    assert.equal(await page.locator('#okxSymbols option').count(),2);
    assert.equal(await oi.isVisible(),false);
    assert.equal(await page.isVisible('#funding'),false);
    assert.equal(await page.getAttribute('#favorite','aria-pressed'),'false');
    const toolbar=await page.locator('.studies').boundingBox();
    outage=true;
    await page.evaluate(()=>window.dispatchEvent(new Event('online')));
    await page.waitForSelector('#stale');
    assert.deepEqual(await page.locator('.studies').boundingBox(),toolbar);
    await price(202);
    backup=true;
    await page.evaluate(()=>window.dispatchEvent(new Event('online')));
    await price(204);
    outage=false;
    await page.evaluate(()=>window.dispatchEvent(new Event('online')));
    await price(202);
    await page.waitForSelector('#stale',{state:'hidden'});
    assert(!requests.includes('BTC-USDT'));
    await page.reload();
    await page.waitForSelector('#symbols .venue');
    assert.equal(await page.textContent('#symbols .venue'),'OKX Swap');
    account='b'.repeat(32);
    await page.reload();
    await page.waitForSelector('#symbols button');
    assert.equal(await page.locator('#symbols button').count(),1);
    outage=true;
    await page.click('[data-market=crypto]');
    await page.click('#venues [data-venue=bn]');
    await price(205);
    await page.waitForFunction(()=>document.querySelector('#symbols button:nth-child(2) .last').textContent==='203.00');
    assert.equal(await page.innerText('#symbols button:nth-child(3) .last'),'—');
    assert.equal(await page.innerText('#provider'),'Binance Futures');
    assert.deepEqual(errors,[]);
    console.log('Binance fallback, stale ticker rejection, OKX spot/swap isolation, OI, outage, recovery and scoped favorites passed');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
