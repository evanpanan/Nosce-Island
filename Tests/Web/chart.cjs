const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

(async () => {
  const browser = await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try {
    for (const width of [320,390,1280]) {
      const mobile=width<700;
      const page=await browser.newPage({viewport:{width,height:844},hasTouch:mobile,isMobile:mobile,locale:'zh-CN'});
      const errors=[];
      page.on('pageerror',e=>errors.push(e.message));
      let tick;
      await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',ws=>{
        ws.onMessage(data=>{
          const {coin,interval}=JSON.parse(data).subscription;
          tick=c=>ws.send(JSON.stringify({channel:'candle',data:{s:coin,i:interval,t:Date.now(),o:200,h:205,l:195,c,v:10}}));
          tick(203);
        });
      });
      await page.route('**/*',route=>{
        const url=new URL(route.request().url());
        if(url.pathname==='/api/public/chart-quotes'){
          const names=url.searchParams.get('symbols').split(',');
          const previous=url.searchParams.get('market')==='bn'?210:200;
          return route.fulfill({json:Object.fromEntries(names.map(n=>[n,{price:198,previous}]))});
        }
        if(url.pathname==='/api/public/candles'){
          const {market,symbol,interval}=Object.fromEntries(url.searchParams);
          if(symbol==='INVALID')return route.fulfill({status:503,json:{}});
          const bars=Array.from({length:120},(_,i)=>[Date.now()-(120-i)*900000,200,210,190,201,10]);
          return route.fulfill({json:{market,symbol,interval,bars,source:market==='crypto'?'Hyperliquid':'Yahoo Finance'}});
        }
        if(url.host!=='island.test'||url.pathname.startsWith('/api/'))return route.abort();
        const name=url.pathname.endsWith('/')?url.pathname+'index.html':url.pathname;
        return route.fulfill({path:path.join(__dirname,'../../public',name)});
      });
      await page.goto('https://island.test/zh/');
      await page.click('.nav-chart');
      await page.waitForFunction(()=>document.querySelector('#price').textContent==='203.00');
      assert.equal(await page.isVisible('#stale'),false);
      assert.equal(await page.locator('.controls [data-study]').count(),0);
      assert.deepEqual(await page.locator('article footer [role=group]').evaluateAll(groups=>
        groups.map(group=>Array.from(group.querySelectorAll('button'),b=>b.dataset.study))
      ),[['MA','BOLL','TD'],['VOL','MACD','OI']]);
      assert.ok(await page.locator('.studies button[aria-pressed=true]').first().evaluate(b=>
        getComputedStyle(b).backgroundColor==='rgba(0, 0, 0, 0)' && getComputedStyle(b,'::after').height==='3px'
      ));
      assert.equal(await page.innerText('#price'),'203.00');
      assert.equal(await page.getAttribute('[data-market=favorites]','aria-pressed'),'true');
      await page.click('[data-market=crypto]');
      await page.waitForFunction(()=>document.querySelector('#symbols .change').textContent==='+1.50%');
      assert.match(await page.title(),/^203.00 BTC\/USD · Hyperliquid/);
      assert.equal(await page.innerText('#symbols .last'),'203.00');
      assert.equal(await page.innerText('#symbols button:nth-child(2) .change'),'-1.00%');
      await page.evaluate(()=>{
        Object.defineProperty(document,'hidden',{value:true,configurable:true});
        document.dispatchEvent(new Event('visibilitychange'));
      });
      tick(204);
      await page.waitForFunction(()=>document.title.startsWith('204.00 BTC/USD'));
      await page.evaluate(()=>{
        delete document.hidden;
        document.dispatchEvent(new Event('visibilitychange'));
      });
      assert.equal(await page.innerText('#symbols .last'),'204.00');
      await page.click('[data-market=us]');
      await page.fill('#ticker','invalid');
      await page.press('#ticker','Enter');
      await page.waitForSelector('#unavailable:visible');
      assert.equal(await page.innerText('#price'),'—');
      assert.equal(await page.title(),'INVALID | Nosce Island');
      await page.click('[data-market=hk]');
      await page.fill('#ticker','700');
      await page.press('#ticker','Enter');
      await page.click('[data-interval="4h"]');
      await page.waitForSelector('.message[hidden]',{state:'attached'});
      assert.equal(await page.innerText('#instrument'),'00700');
      assert.match(page.url(),/market=hk&symbol=00700&interval=4h/);
      const periods=await page.locator('#periods').boundingBox();
      const ma=await page.locator('[data-study=MA]').boundingBox();
      const zoom=await page.locator('.zoom').boundingBox();
      const draw=await page.locator('#draw').boundingBox();
      const plot=await page.locator('.plot').boundingBox();
      assert.ok(ma.y>=plot.y+plot.height-1,'indicators sit below the plot');
      assert.ok(Math.abs(draw.y+draw.height/2-periods.y-periods.height/2)<1 && zoom.x>draw.x,'tools share one row');
      assert.equal(await page.isVisible('[data-study=OI]'),false);
      await page.click('[data-study=BOLL]');
      await page.click('[data-study=MACD]');
      assert.equal(await page.getAttribute('[data-study=MA]','aria-pressed'),'false');
      await page.click('#draw');
      const {x,y,width:w,height:h}=await page.locator('.plot canvas').boundingBox();
      const tap=mobile?page.touchscreen.tap.bind(page.touchscreen):page.mouse.click.bind(page.mouse);
      await tap(x+w*.2,y+h*.46);await tap(x+w*.6,y+h*.3);
      const count=()=>page.evaluate(()=>JSON.parse(localStorage.getItem('island.drawings.v2.hk.00700')).length);
      assert.equal(await count(),1);
      assert.deepEqual(await page.locator('.plot').boundingBox(),plot,'line actions keep the chart in place');
      await page.click('#delete');
      assert.equal(await count(),0);
      const cdp=mobile?await page.context().newCDPSession(page):null;
      async function drag(from,to,level){
        const row=y+h*level;
        if(mobile){
          const touch=(type,pos)=>cdp.send('Input.dispatchTouchEvent',{type,touchPoints:pos?[{x:x+w*pos,y:row}]:[]});
          await touch('touchStart',from);await touch('touchMove',to);await touch('touchEnd');
        }else{
          await page.mouse.move(x+w*from,row);await page.mouse.down();
          await page.mouse.move(x+w*to,row,{steps:6});await page.mouse.up();
        }
        await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
      }
      await drag(.68,.23,.44);
      await page.click('#draw');
      await tap(x+w*.51,y+h*.4);await tap(x+w*.69,y+h*.3);
      const readLine=()=>page.evaluate(()=>JSON.parse(localStorage.getItem('island.drawings.v2.hk.00700'))[0]);
      const [a,b]=await readLine();
      assert(a.ahead>0 && b.ahead>a.ahead);
      await drag(.69,.62,.3);
      assert((await readLine())[1].ahead<b.ahead);
      await page.click('#delete');
      await page.click('#reset');
      assert.equal(await count(),0);
      if(mobile){
        const pinch=(type,dx)=>cdp.send('Input.dispatchTouchEvent',{type,touchPoints:dx?[{x:x+105-dx,y:y+112},{x:x+105+dx,y:y+112}]:[]});
        const before=await page.locator('.plot canvas').evaluate(node=>node.toDataURL());
        await pinch('touchStart',24);await pinch('touchMove',82);await pinch('touchEnd');
        await page.waitForTimeout(80);
        assert.notEqual(before,await page.locator('.plot canvas').evaluate(node=>node.toDataURL()));
      }
      assert.equal(await page.evaluate(()=>document.body.scrollWidth),width);
      assert.deepEqual(errors,[]);
      console.log(width,'chart navigation, live updates, error recovery, intervals, indicators and drawing passed');
      await page.close();
    }
  } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exit(1);});
