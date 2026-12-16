const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');

(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try{
    const page=await browser.newPage({viewport:{width:1320,height:880}});
    page.setDefaultTimeout(5000);
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    // Record actual canvas segments so a stored but invisible line fails the test.
    await page.addInitScript(()=>{
      const proto=CanvasRenderingContext2D.prototype;
      for(const method of ['clearRect','beginPath','moveTo','lineTo','stroke']){
        const original=proto[method];
        proto[method]=function(...args){
          if(method==='clearRect')window.segments=[];
          if(method==='beginPath')this.points=[];
          if(method==='moveTo'||method==='lineTo')this.points.push(args);
          if(method==='stroke'&&this.lineWidth===2&&this.points.length===2)window.segments.push(this.points);
          return original.apply(this,args);
        };
      }
    });
    const origin='https://island.test', end=Date.UTC(2026,0,12);
    const span={'15m':900000,'1h':3600000,'4h':14400000,'1d':86400000,'1w':604800000};
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
    await page.route('**/*',route=>{
      const u=new URL(route.request().url());
      if(u.pathname==='/api/public/candles'){
        const {market,symbol,interval}=Object.fromEntries(u.searchParams);
        const bars=Array.from({length:512},(_,i)=>[end-(511-i)*span[interval],200,210,190,201,10]);
        if(market==='hk'){
          const slots={'1h':[0,60,120,210,270,330],'4h':[0,300],'1d':[0]}[interval];
          bars.length=0;
          for(let d=0;d<120;d++){
            const open=Date.UTC(2026,0,9-119+d,1,30);
            if([0,6].includes(new Date(open).getUTCDay()))continue;
            for(const minute of slots)bars.push([open+minute*60000,200,210,190,201,10]);
          }
        }
        return route.fulfill({json:{market,symbol,interval,bars,source:'Test'}});
      }
      if(u.origin!==origin||u.pathname.startsWith('/api/'))return route.abort();
      return route.fulfill({path:path.join(__dirname,'../../public',u.pathname,u.pathname.endsWith('/')?'index.html':'')});
    });
    const ready=async()=>{
      await page.waitForSelector('.message[hidden]',{state:'attached'});
      await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
    };
    const switchTo=async period=>{await page.click('[data-interval="'+period+'"]');await ready();};
    const lines=()=>page.evaluate(()=>window.segments);
    const storage='island.drawings.v2.crypto.BTC';
    const read=()=>page.evaluate(key=>JSON.parse(localStorage.getItem(key)),storage);
    const url=origin+'/zh/chart/?market=crypto&symbol=BTC&interval=15m';
    await page.goto(url);await ready();
    await page.click('#draw');
    const canvas=page.locator('canvas');
    const {width,height}=await canvas.boundingBox();
    const click=(x,y)=>canvas.click({position:{x,y}});
    await click(width*.26,height*.48);
    await click(width*.86,height*.26);
    await ready();
    const initial=await read();
    assert(initial[0][1].ahead>0);
    const [[a,b]]=await lines();
    for(const period of ['1h','4h','1d','1w','15m']){
      await switchTo(period);
      const [[c,d]]=await lines();
      assert(c[0]>0 && d[0]<width && c[0]<d[0],period);
      assert(Math.abs((d[0]-c[0])-(b[0]-a[0])*span['15m']/span[period])<.01,period);
      assert.deepEqual(await read(),initial);
    }
    await switchTo('1h');
    const [[start,finish]]=await lines();
    await click((start[0]+finish[0])/2,(start[1]+finish[1])/2);
    await page.waitForSelector('#delete:visible');
    const box=await canvas.boundingBox();
    await page.mouse.move(box.x+finish[0],box.y+finish[1]);await page.mouse.down();
    await page.mouse.move(box.x+finish[0]-45,box.y+finish[1]+25,{steps:5});await page.mouse.up();
    const edited=await read();
    assert.equal(edited[0][1].period,'1h');
    assert.deepEqual(edited[0][0],initial[0][0]);
    await page.reload();await ready();
    assert.equal((await lines()).length,1);
    await page.goto(url.replace('symbol=BTC','symbol=ETH'));await ready();
    assert.equal((await lines()).length,0);
    await page.goto(url);await ready();await page.click('#locate');await page.click('#delete');
    assert.deepEqual(await read(),[]);
    // Legacy storage from two periods, including a line outside 15m history.
    await page.evaluate(({end,span,storage})=>{
      localStorage.removeItem(storage);
      for(const period of ['15m','1d']){
        localStorage.setItem('island.lines.crypto.BTC.'+period,JSON.stringify([
          [{t:end-35*span[period],v:198},{t:end-11*span[period],v:202}]
        ]));
      }
    },{end,span,storage});
    await page.reload();await ready();
    await page.click('#locate');await ready();
    assert.equal(new URL(page.url()).searchParams.get('interval'),'1d');
    assert.equal((await lines()).length,2);
    await page.click('#locate');await ready();
    await page.click('#delete');await page.reload();await ready();
    assert.equal((await lines()).length,1);
    assert.equal((await read())[0][0].period,'1d');
    await page.click('#locate');await page.click('#delete');await page.reload();await ready();
    assert.equal((await lines()).length,0);
    // HK Friday 11:45 to one 15m slot after Friday 15:45, i.e. Monday open.
    await page.evaluate(()=>{
      const open=Date.UTC(2026,0,9,1,30);
      localStorage.setItem('island.lines.hk.00700.15m',JSON.stringify([
        [{t:open+135*60000,v:198},{t:open+375*60000,v:202,ahead:1}],
        [{t:open,v:195},{t:open+375*60000,v:201,ahead:1}]
      ]));
    });
    await page.goto(origin+'/zh/chart/?market=hk&symbol=00700&interval=1h');await ready();
    for(const [period,ratio] of [['1h',3.5/6],['4h',(2-135/240)/2],['1d',1-135/330]]){
      await switchTo(period);
      const [[a,b],[c,d]]=await lines();
      assert(Math.abs(b[0]-d[0])<.01 && d[0]>c[0]);
      assert(Math.abs((b[0]-a[0])/(d[0]-c[0])-ratio)<.001,period);
    }
    assert.deepEqual(errors,[]);
    console.log('Verified cross-period geometry, projected endpoints, editing, isolation, migration and deletion.');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
