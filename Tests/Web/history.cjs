const assert=require('node:assert/strict');
const path=require('node:path');
const {chromium}=require('playwright');

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1280,height:850},timezoneId:'UTC'});
    page.setDefaultTimeout(5000);
    const errors=[],requests=[];
    page.on('pageerror',error=>errors.push(error.message));
    const step=14400000,end=Date.UTC(2025,11,20),first=end-511*step;
    let tick,release,fail=true,tail=end;
    const delay=new Promise(resolve=>release=resolve);
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',ws=>{
      ws.onMessage(()=>{
        tick=()=>ws.send(JSON.stringify({channel:'candle',data:{s:'BTC',i:'4h',t:end+step,o:200,h:210,l:190,c:204,v:20}}));
      });
    });
    await page.route('**/*',async route=>{
      const u=new URL(route.request().url());
      if(u.pathname==='/api/public/candles'){
        const {market,symbol,interval,before}=Object.fromEntries(u.searchParams);
        const source=market==='bn'?'Binance Futures':'Hyperliquid';
        if(before){
          requests.push(Number(before));
          if(requests.length===1)await delay;
          if(Number(before)<first && fail){
            fail=false;
            return route.fulfill({status:503});
          }
        }
        const last=before?Number(before)-step:tail;
        const bars=last<first-512*step?[]:Array.from({length:512},(_,i)=>[
          last-(511-i)*step,200,210,190,last>end && i===511?205:200,10]);
        return route.fulfill({json:{market,symbol,interval,bars,source}});
      }
      if(u.hostname!=='island.test'||u.pathname.startsWith('/api/'))return route.abort();
      return route.fulfill({path:path.join(__dirname,'../../public',u.pathname,u.pathname.endsWith('/')?'index.html':'')});
    });
    const canvas=page.locator('.plot canvas');
    const paint=()=>page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
    async function pan(){
      await canvas.evaluate(node=>node.dispatchEvent(new WheelEvent('wheel',{deltaX:-100000,cancelable:true})));
      await paint();
    }
    const at=()=>page.textContent('#at');
    async function open(market,symbol){
      await page.goto('https://island.test/zh/chart/?market='+market+'&symbol='+symbol+'&interval=4h');
      await page.waitForSelector('.message[hidden]',{state:'attached'});
      await paint();
      await canvas.hover({position:{x:50,y:55}});
    }
    await open('crypto','BTC');
    await pan();
    await page.waitForSelector('#historyLoading');
    const anchored=await at();
    assert.ok(anchored.startsWith('2025-09-'),anchored);
    await pan();
    assert.deepEqual(requests,[first]);
    release();
    await page.waitForSelector('#history',{state:'hidden'});
    assert.equal(await at(),anchored);
    tick();
    await page.waitForFunction(()=>document.querySelector('#price').textContent.startsWith('204'));
    await paint();
    assert.equal(await at(),anchored);
    await pan();
    await page.waitForSelector('#historyRetry');
    assert.ok((await at()).startsWith('2025-07-'));
    await page.click('#historyRetry');
    await page.waitForSelector('#historyEnd');
    await pan();
    assert.deepEqual(requests,[first,first-512*step,first-512*step]);

    // A fresh poll containing only the newest 512 candles must not trim the older page.
    await open('bn','BTCUSDT');
    await pan();
    await page.waitForFunction(()=>document.querySelector('#history').hidden);
    tail+=step;
    await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
    await page.waitForFunction(()=>document.querySelector('#price').textContent.startsWith('205'));
    await canvas.hover({position:{x:50,y:55}});
    await paint();
    assert.equal(await at(),anchored);
    await pan();
    await page.waitForSelector('#historyEnd');
    assert.equal(requests.at(-1),first-512*step);
    assert.deepEqual(errors,[]);
    console.log('History paging, viewport anchoring, live updates, retry, end and polling passed.');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
