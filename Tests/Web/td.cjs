const assert=require('node:assert/strict');
const path=require('node:path');
const {chromium}=require('playwright');

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1280,height:850},colorScheme:'light'});
    const errors=[];
    page.on('pageerror',error=>errors.push(error.message));
    page.setDefaultTimeout(5000);
    // Check the actual marker text on each frame, including intrabar replacements.
    await page.addInitScript(()=>{
      const proto=CanvasRenderingContext2D.prototype;
      const {clearRect,fillText}=proto;
      proto.clearRect=function(...args){window.tags=[];return clearRect.apply(this,args);};
      proto.fillText=function(text,x,y,...rest){
        if(this.font.includes('10.5px'))window.tags.push({n:Number(text),x,y,color:this.fillStyle});
        return fillText.call(this,text,x,y,...rest);
      };
    });
    const end=Date.now()-60000;
    let update;
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',ws=>{
      ws.onMessage(data=>{
        const {coin,interval}=JSON.parse(data).subscription;
        update=c=>ws.send(JSON.stringify({channel:'candle',data:{s:coin,i:interval,t:end,o:10,h:11,l:5,c,v:20}}));
      });
    });
    await page.route('**/*',route=>{
      const u=new URL(route.request().url());
      if(u.pathname==='/api/public/candles'){
        const {market,symbol,interval}=Object.fromEntries(u.searchParams);
        const span={'15m':900000,'1h':3600000,'4h':14400000}[interval];
        const bars=Array.from({length:120},(_,i)=>{
          const rising=Math.max(1,i-(interval==='4h'?109:103));
          const c=interval==='1h'?20-rising:rising;
          return [end-(119-i)*span,c,c+.25,c-.25,c,10];
        });
        return route.fulfill({json:{market,symbol,interval,bars,source:'Test'}});
      }
      if(u.hostname!=='island.test'||u.pathname.startsWith('/api/'))return route.abort();
      return route.fulfill({path:path.join(__dirname,'../../public',u.pathname,u.pathname.endsWith('/')?'index.html':'')});
    });
    const tags=async()=>{
      await page.waitForSelector('.message[hidden]',{state:'attached'});
      return page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r(window.tags)))));
    };
    const counts=async()=> (await tags()).map(t=>t.n);
    const td=page.locator('[data-study=TD]');
    await page.goto('https://island.test/zh/chart/');
    assert.deepEqual(await counts(),[]);
    await td.click();
    assert.deepEqual(await counts(),[9,13]);
    for(let n=0;n<4;n++)await page.click('#plus');
    const full=Array.from({length:13},(_,i)=>i+1);
    assert.deepEqual(await counts(),full);
    const up=await tags();
    assert.equal(up[8].color,up[12].color);
    assert.notEqual(up[0].color,up[8].color);
    await page.click('[data-study=BOLL]');
    await page.click('[data-study=MACD]');
    await page.click('#theme');
    assert.deepEqual(await counts(),full);
    await page.click('[data-interval="1h"]');
    assert.deepEqual(await counts(),[9,13]);
    for(let n=0;n<4;n++)await page.click('#plus');
    const down=await tags();
    assert.deepEqual(down.map(t=>t.n),full);
    assert(down[0].y<down[12].y && up[0].y>up[12].y);
    await page.setViewportSize({width:320,height:800});
    await page.click('[data-interval="4h"]');
    assert.deepEqual(await counts(),[9]);
    for(let n=0;n<6;n++)await page.click('#plus');
    assert.deepEqual(await counts(),full.slice(0,9));
    update(6); // Equal to the close four candles ago.
    await page.waitForFunction(()=>Number(document.getElementById('price').textContent)===6);
    assert.deepEqual(await counts(),full.slice(0,8));
    update(10);
    await page.waitForFunction(()=>Number(document.getElementById('price').textContent)===10);
    assert.deepEqual(await counts(),full.slice(0,9));
    await page.reload();
    assert.equal(await td.getAttribute('aria-pressed'),'true');
    assert.deepEqual(await counts(),[9]);
    await td.click();
    assert.deepEqual(await counts(),[]);
    assert.deepEqual(errors,[]);
    console.log('TD counts, density, themes, overlays, intrabar reset and persistence passed.');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
