'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const canvas = document.querySelector('.plot canvas'), ctx = canvas.getContext('2d');
  const status = document.querySelector('.message');
  const values = document.querySelectorAll('.ohlc b');
  const markets = {
    bn: ['BTCUSDT','ETHUSDT','SOLUSDT','XRPUSDT','BNBUSDT','DOGEUSDT'],
    okx: ['BTC','ETH','SOL','XRP','DOGE','ADA'].flatMap(s=>[s+'-USDT-SWAP',s+'-USDT']),
    crypto: ['BTC','ETH','SOL','HYPE','XRP','DOGE','BNB','AVAX','LINK','ADA'],
    us: ['AAPL','NVDA','TSLA','MSFT','GOOGL','AMZN','META'],
    hk: ['00700','09988','01810','03690','00941','01211','00005','00388']
  };
  const coinVectors = new Set([...markets.crypto,'USDC','USDT']);
  const issuerIcons = new Set($('symbols').dataset.issuers.split(' ').filter(Boolean));
  // Keep aliases specific to the contract. A multiplier is not part of the token logo.
  const kiloCoins = new Map(['PEPE','SHIB','BONK','FLOKI','LUNC','NEIRO'].map(name=>
    [name,'bn:'+(name==='NEIRO'?'':'1000')+name+'USDT']));
  const lightMarks = new Set(['hl:IO','hl:S','hl:SAGA','hl:SOPH','hl:STABLE','hl:XPL','bn:STABLEUSDT']);

  // Market and venue are part of the key: a token and a share can have the same ticker.
  async function issuerIcon(m,s) {
    if (!issuerIcons.size || !crypto.subtle) return;
    const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(m+':'+s));
    const key=Array.from(new Uint8Array(hash,0,12),n=>n.toString(16).padStart(2,'0')).join('');
    if(issuerIcons.has(key))return '/site-assets/issuer-'+key+'.png';
  }

  function logoAtlas(indexURL,sheetURL) {
    let index, sheet;
    return async key=>{
      index ??= fetch(indexURL).then(r=>{
        if(!r.ok)throw Error('Logo index unavailable');
        return r.json();
      }).then(data=>{
        // US searches have no exchange until the listings directory is loaded.
        for(const [id,slot] of Object.entries(data.indices)){
          if(!id.startsWith('stock:'))continue;
          const [,venue,ticker]=id.split(':');
          if(venue!=='HKEX')data.indices['us:'+ticker]=slot;
        }
        return data;
      }).catch(error=>{index=undefined;throw error;});
      const {indices,columns,tileSize}=await index;
      const slot=indices[key];
      if(!Number.isInteger(slot))return;
      if(!sheet){
        const image=new Image();
        image.src=sheetURL;
        sheet=image.decode().then(()=>image).catch(error=>{sheet=undefined;throw error;});
      }
      const image=await sheet;
      const tile=document.createElement('canvas');
      tile.width=tile.height=tileSize;
      if(lightMarks.has(key))tile.className='light-mark';
      tile.getContext('2d').drawImage(image,slot%columns*tileSize,Math.floor(slot/columns)*tileSize,
        tileSize,tileSize,0,0,tileSize,tileSize);
      return tile;
    };
  }
  const marketTile=logoAtlas('/site-assets/market_logo_index.json','/site-assets/market_logo_atlas.png');
  const coinTile=logoAtlas('/site-assets/coin-logos.json','/site-assets/coin-logos.png');

  async function atlasIcon(m,s) {
    if(m==='okx')return atlasIcon('bn',s.split('-')[0]+'USDT');
    if(m==='hk')return marketTile('stock:HKEX:'+String(+s).padStart(4,'0'));
    if(m==='us')return marketTile('us:'+s);
    if(m==='crypto'){
      const key=kiloCoins.get(s.replace(/^[kK]/,'')) ??
        (['BLUR','PEOPLE','HMSTR'].includes(s)?'bn:'+s+'USDT':'hl:'+s);
      return marketTile(key);
    }
    const key='bn:'+s;
    return await marketTile(key).catch(()=>null) || coinTile(key);
  }

  function remoteMark(m,s) {
    if(m==='okx')return remoteMark('bn',s.split('-')[0]+'USDT');
    if(m==='crypto'){
      const token=s.replace(/^[kK]/,'');
      return 'https://app.hyperliquid.xyz/coins/'+encodeURIComponent(kiloCoins.has(token)?token:s)+'.svg';
    }
    if(m==='bn')return 'https://bin.bnbstatic.com/static/assets/logos/'+encodeURIComponent(s.replace(/USDT$/,''))+'.png';
    const ticker=m==='hk'?String(+s).padStart(4,'0')+'.HK':s.replaceAll('.','-');
    return 'https://images.financialmodelingprep.com/symbol/'+encodeURIComponent(ticker)+'.png';
  }

  async function loadMark(icon) {
    const {venue:m,symbol:s}=icon.dataset;
    const stock=m==='us'||m==='hk';
    const name=m==='okx'?s.split('-')[0]:m==='bn'?s.replace(/USDT$/,''):s;
    const vector=stock ? (m==='us' && (markets.us.includes(name)||name==='GOOG')) : coinVectors.has(name);
    const issuer=stock && await issuerIcon(m,s);
    const local=issuer || (vector && '/site-assets/asset-'+(name==='GOOG'?'googl':name.toLowerCase())+'.svg');
    if(!local){
      const tile=await atlasIcon(m,s).catch(()=>null);
      if(tile){icon.replaceChildren(tile);return;}
    }
    if(!icon.isConnected)return;
    const image=new Image();
    image.alt='';image.draggable=false;image.referrerPolicy='no-referrer';
    if(issuer)image.className='issuer';
    if(!stock && name==='HYPE')image.className='hype';
    // Keep the neutral initials until the image succeeds, including on blocked networks.
    image.onload=()=>icon.replaceChildren(image);
    if(local && !stock)image.onerror=async()=>{
      image.onerror=null;
      const tile=await atlasIcon(m,s).catch(()=>null);
      if(tile)icon.replaceChildren(tile);
      else if(icon.isConnected)image.src=remoteMark(m,s);
    };
    image.src=local || remoteMark(m,s);
  }

  const visibleMarks=new IntersectionObserver(entries=>{
    for(const {target,isIntersecting} of entries){
      if(!isIntersecting)continue;
      visibleMarks.unobserve(target);
      loadMark(target).catch(()=>{ /* initials remain visible */ });
    }
  },{root:$('symbols'),rootMargin:'48px'});
  const durations = {'15m':900,'1h':3600,'4h':14400,'1d':86400,'1w':604800};
  const locale = document.documentElement.lang;
  const volume = new Intl.NumberFormat(locale,{notation:'compact',maximumFractionDigits:1});
  const prices = Array.from({length:11},(_,i)=>new Intl.NumberFormat(locale,{minimumFractionDigits:i,maximumFractionDigits:i}));
  const valid = b => Array.isArray(b) && b.length === 6 && b.every(Number.isFinite) &&
    b[0]>0 && b[3]>0 && b[3]<=Math.min(b[1],b[4]) && b[2]>=Math.max(b[1],b[4]) && b[5]>=0;
  const clamp = (x,a,b)=>Math.max(a,Math.min(b,x));
  const state = new URLSearchParams(location.search);
  let market = Object.hasOwn(markets,state.get('market')) ? state.get('market') : 'crypto';
  const isSpot=()=>market==='okx' && !symbol.endsWith('-SWAP');
  function normalize(s,spot=false) {
    s = (s||'').trim();
    if(market==='crypto' && /^[\w.-]+:[\w.:-]+$/u.test(s))return s;
    s=s.toUpperCase();
    if(market==='okx'){
      if(/^[A-Z0-9]{1,30}-USDT(-SWAP)?$/.test(s))return s;
      const base=s.replace(/[-/]?USDT$/,'');
      return /^[A-Z0-9]{1,30}$/.test(base)?base+'-USDT'+(spot?'':'-SWAP'):'';
    }
    if(market==='bn')return /^[A-Z0-9_.-]+$/.test(s)?(s.endsWith('USDT')?s:s+'USDT'):'';
    if (market==='hk') return /^\d{1,5}$/.test(s) && +s ? s.padStart(5,'0') : '';
    if (market==='us') return /^[A-Z][A-Z0-9.-]{0,15}$/.test(s) ? s : '';
    if(s.startsWith('K') && kiloCoins.has(s.slice(1)))return 'k'+s.slice(1);
    return /^[A-Z0-9]{1,16}$/.test(s)?s:'';
  }
  let symbol = normalize(state.get('symbol')) || markets[market][0];
  let interval = Object.hasOwn(durations,state.get('interval')) ? state.get('interval') : ['crypto','bn','okx'].includes(market)?'15m':'1d';
  let bars=[], lines=[], selected=-1, draft=null, cursor=null, drawing=false, renderFrame;
  let count, offset, geom, controller, socket, timer, generation=0, streamAt=0, socketStarted=0;
  let records, formatter, digits;
  let olderRequest, historyState='', historyLine=-1;
  const studies = new Set(['MA','VOL']);
  try { if(localStorage.getItem('island.chart.td')==='1')studies.add('TD'); } catch {}
  const tdSpacing=18;
  const pointers = new Map();
  let gesture, hold;
  const stamp = t => formatter.format(t);
  const price = n => Number.isFinite(n) ? prices[digits].format(n) : '—';
  // A single drawing set per instrument. Once written, even an empty set supersedes
  // all legacy per-interval keys, so deleting a migrated line is permanent.
  const lineKey=()=>`island.drawings.v2.${market}.${symbol}`;
  function readLines(key,period){
    try{
      const data=JSON.parse(localStorage.getItem(key));
      if(!Array.isArray(data))return null;
      return data.filter(line=>Array.isArray(line)&&line.length===2&&line.every(p=>
        Number.isFinite(p?.t)&&Math.abs(p.t)<8.64e15&&Number.isFinite(p.v)&&
        Object.hasOwn(durations,period??p.period)&&
        (p.ahead===undefined||Number.isSafeInteger(p.ahead)&&p.ahead>=0)))
        .map(line=>line.map(p=>({...p,period:period??p.period})));
    }catch{return null;}
  }
  function loadLines(){
    const shared=readLines(lineKey());
    if(shared)return shared;
    return Object.keys(durations).flatMap(period=>
      readLines(`island.lines.${market}.${symbol}.${period}`,period)??[]);
  }

  // Convert exchange-local time into trading days, skipping weekends and HK lunch.
  // Only used for stock points between or beyond available candle opens.
  const clocks={};
  function stockTime(t){
    const hk=market==='hk';
    const clock=clocks[market]??=new Intl.DateTimeFormat('en-GB',{
      timeZone:hk?'Asia/Hong_Kong':'America/New_York',year:'numeric',month:'numeric',
      day:'numeric',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
    const parts=Object.fromEntries(clock.formatToParts(t).map(p=>[p.type,Number(p.value)]));
    const day=Date.UTC(parts.year,parts.month-1,parts.day)/86400000+3; // Monday origin
    const minutes=parts.hour*60+parts.minute-570;
    return {day:day-2*Math.floor(day/7),minute:minutes-(hk?clamp(minutes-150,0,60):0)};
  }
  function stockSteps(period){
    const hk=market==='hk', close=hk?330:390;
    if(period==='4h')return [0,240,close];
    if(period==='1h')return hk?[0,60,120,150,210,270,330]:[0,60,120,180,240,300,360,390];
    return [0,close];
  }
  function stockSlot(time,period){
    const {day,minute}=time;
    if(period==='15m')return day*(market==='hk'?22:26)+minute/15;
    const steps=stockSteps(period);
    const i=clamp(steps.findLastIndex(n=>n<=minute),0,steps.length-2);
    const slot=day*(steps.length-1)+i+(minute-steps[i])/(steps[i+1]-steps[i]);
    return period==='1w'?slot/5:slot;
  }
  function advanceStock(time,period,ahead){
    if(!ahead)return time;
    if(period==='1w'||period==='1d')return {day:time.day+ahead*(period==='1w'?5:1),minute:0};
    const steps=stockSteps(period);
    const size=period==='15m'?(market==='hk'?22:26):steps.length-1;
    const slot=Math.round(stockSlot(time,period))+ahead;
    return {day:Math.floor(slot/size),minute:period==='15m'?(slot%size)*15:steps[slot%size]};
  }
  const cachedPositions=new WeakMap();
  function lineIndex(p){
    // Pointer moves repaint the canvas, but don't change the time axis.
    const cached=cachedPositions.get(p);
    if(cached?.firstBar===bars[0] && cached.length===bars.length)return cached.index;
    const index=projectLinePoint(p);
    cachedPositions.set(p,{firstBar:bars[0],length:bars.length,index});
    return index;
  }
  function projectLinePoint(p){
    const ahead=p.ahead||0, crypto=isCrypto(market);
    const t=p.t+(crypto?ahead*durations[p.period]*1000:0);
    const extra=!crypto && p.period===interval?ahead:0;
    const projected=!crypto && ahead && !extra?stockSlot(advanceStock(stockTime(t),p.period,ahead),interval):null;
    let low=0,high=bars.length;
    while(low<high){
      const mid=(low+high)>>1;
      const diff=projected===null?bars[mid][0]-t:stockSlot(stockTime(bars[mid][0]),interval)-projected;
      if(diff===0)return mid+extra;
      if(diff<0)low=mid+1;else high=mid;
    }
    // Fractional positions preserve the original time even within a larger candle.
    // Extrapolate endpoints outside the history so crossing segments stay visible.
    const i=Math.max(0,low-1),base=bars[i][0];
    if(crypto)return i+(t-base)/(durations[interval]*1000);
    return i+extra+(projected??stockSlot(stockTime(t),interval))-stockSlot(stockTime(base),interval);
  }

  let pendingLine=-1, pendingSelection=false, focusedLine=-1, locateNext=-1;
  function frameLine(i){
    if(!lines[i] || !bars.length)return;
    const [a,b]=lines[i].map(lineIndex).sort((a,b)=>a-b);
    const latest=bars.length-1;
    if(b<0 && historyState!=='end'){
      historyLine=i;
      loadEarlier();
      return;
    }
    historyLine=-1;
    if(b<0 || a>latest+Math.floor(bars.length*.7))return;
    const from=Math.max(0,a), to=Math.min(latest+Math.floor(bars.length*.7),b);
    count=Math.min(bars.length,Math.max(count,Math.ceil(to-from+6),Math.ceil((to-latest+2)/.7)));
    const end=clamp(latest-defaultOffset(),Math.ceil(to)+2,Math.floor(from)+count-3);
    offset=latest-end;
    focusedLine=i;
  }
  $('locate').onclick=()=>{
    if(!lines.length||!geom)return;
    const i=locateNext<0?lines.length-1:locateNext;
    locateNext=i-1;
    const line=lines[i], pos=line.map(lineIndex);
    const period=durations[line[0].period]>=durations[line[1].period]?line[0].period:line[1].period;
    if(period!==interval && (Math.min(...pos)<0 || Math.max(...pos)>bars.length*1.7-1 ||
       Math.abs(pos[1]-pos[0])<1)){
      choose(market,symbol,period);
      pendingLine=i;pendingSelection=true;
      return;
    }
    toggleDraw(false);cursor=null;frameLine(i);selected=i;
    $('delete').hidden=false;schedule();
  };
  const updateButtons = (root,field,v) => $(root).querySelectorAll('button').forEach(b=>b.setAttribute('aria-pressed',b.dataset[field]===v));
  const account=document.querySelector('.site-account');
  $('watchLogin').href=account.querySelector('.account-login').href;
  $('watchOffline').onclick=()=>account.querySelector('.account-retry').click();
  const watchURL='https://www.nosce.xyz/api/island/watchlist';
  // The URL restores the chart, independently of the initial sidebar tab.
  let watch=null, favorites=true, request, watchTimer, venues, dragging;
  let autoOpen=!state.has('symbol');
  const unit=m=>m==='hk'?'HKD':(m==='bn'||m==='okx')?'USDT':'USD';
  const isCrypto=m=>m==='crypto'||m==='bn'||m==='okx';
  const perpetual=()=>isCrypto(market)&&!isSpot();
  function asset(id){
    if(id.startsWith('okx:'))return ['okx',id.slice(4),id.endsWith('-SWAP')?'OKX Swap':'OKX Spot'];
    if(id.startsWith('hl:'))return ['crypto',id.slice(3),'Hyperliquid'];
    if(id.startsWith('bn:'))return ['bn',id.slice(3),'Binance'];
    const [,exchange,ticker]=id.split(':');
    return exchange==='HKEX'?['hk',ticker.padStart(5,'0'),'HKEX']:['us',ticker,exchange];
  }
  function currentID(){
    if(market==='okx')return 'okx:'+symbol;
    if(market==='crypto')return 'hl:'+symbol;
    if(market==='bn')return 'bn:'+symbol;
    if(market==='hk')return 'stock:HKEX:'+String(Number(symbol)).padStart(4,'0');
    return watch?.items.find(id=>id.startsWith('stock:') && id.endsWith(':'+symbol)) ||
      (venues?.has(symbol)?'stock:'+venues.get(symbol)+':'+symbol:null);
  }
  function star(){
    const id=currentID(), saved=watch?.items.includes(id);
    $('favorite').hidden=!watch;
    $('favorite').disabled=!!request || !id || (saved && watch.items.length===1) || (!saved&&!bars.length);
    $('favorite').setAttribute('aria-pressed',Boolean(saved));
  }
  async function loadVenues(){
    if(venues)return;
    // Use the same SEC directory as the native clients. Never guess a listing venue.
    try{
      const res=await fetch('/site-assets/us-listings.deflate');
      if(!res.ok)return;
      const raw=await new Response(res.body.pipeThrough(new DecompressionStream('deflate-raw'))).text();
      venues=new Map(raw.trim().split('\n').map(row=>row.split('\t',2)));
      star();
    }catch{ /* Existing favorites can still be opened without the directory. */ }
  }
  function clearWatch(){
    clearTimeout(watchTimer);request?.abort();request=null;
    // Clearing private rows must not change the selected tab or the plotted asset.
    watch=null;dragging=null;
    $('watchRetry').hidden=true;
    renderSymbols();
  }
  async function syncWatch(items){
    if(document.hidden || request || account.dataset.session!=='active')return;
    clearTimeout(watchTimer);
    const task=request=new AbortController();
    const timeout=setTimeout(()=>task.abort(),10000);
    $('watchRetry').hidden=true;
    if(favorites && !watch)renderSymbols();
    else star();
    try{
      const isOKX=id=>/^okx:[A-Z0-9]{1,30}-USDT(-SWAP)?$/.test(id);
      const send=change=>fetch(watchURL,{credentials:'include',cache:'no-store',redirect:'error',
        referrerPolicy:'no-referrer',signal:task.signal,
        ...(change?{method:'POST',body:JSON.stringify(change)}:{})});
      const change=items && {account:watch.account,base:watch.items,items};
      let res=await send(change), localOnly=false;
      // Older Nosce servers reject unknown venue IDs. Keep these scoped to the signed-in account.
      if(change && res.status===400 && [...change.base,...items].some(isOKX) &&
          (await res.json()).detail==='invalid_watchlist'){
        const supported=ids=>ids.filter(id=>!isOKX(id));
        res=await send({account:change.account,base:supported(change.base),items:supported(items)});
        localOnly=true;
      }
      if(!res.ok)throw Error();
      const data=await res.json();
      if(task!==request)return;
      if(!Array.isArray(data.items)||typeof data.account!=='string'||(change&&change.account!==data.account))throw Error();
      const key='island.okx.favorites.'+data.account;
      let saved=[];
      if(localOnly){
        saved=items.map((id,i)=>[i,id]).filter(([,id])=>isOKX(id));
        localStorage.setItem(key,JSON.stringify(saved));
      }else if(change){
        try{localStorage.removeItem(key);}catch{}
      }else{
        try{saved=JSON.parse(localStorage.getItem(key)||'[]');}catch{}
      }
      if(Array.isArray(saved))for(const entry of saved){
        if(!Array.isArray(entry))continue;
        const [index,id]=entry;
        if(Number.isSafeInteger(index)&&index>=0&&typeof id==='string'&&isOKX(id)&&!data.items.includes(id))
          data.items.splice(index,0,id);
      }
      const changed=!watch || watch.account!==data.account || JSON.stringify(watch.items)!==JSON.stringify(data.items);
      watch=data;
      if(market==='us')loadVenues();
      if(changed){
        if(autoOpen && watch.items.length){
          const [m,s]=asset(watch.items[0]);
          choose(m,s,isCrypto(m)?'15m':'1d');
        }
        autoOpen=false;
        renderSymbols();
      }
    }catch{
      if(task===request){
        watch=null;dragging=null;
        $('watchRetry').hidden=false;
        renderSymbols();
      }
    }finally{
      clearTimeout(timeout);
      if(task===request){
        request=null;star();
        watchTimer=setTimeout(syncWatch,30000);
      }
    }
  }
  $('watchRetry').onclick=()=>syncWatch();
  $('favorite').onclick=()=>{
    const id=currentID();
    if(!watch||!id||request)return;
    syncWatch(watch.items.includes(id)?watch.items.filter(item=>item!==id):[...watch.items,id]);
  };
  document.addEventListener('nosce-session',event=>{
    if(event.detail.authenticated)syncWatch();
    else clearWatch();
  });
  document.addEventListener('visibilitychange',()=>{if(document.hidden)clearWatch();});
  window.addEventListener('pagehide',clearWatch);
  window.addEventListener('focus',()=>syncWatch());

  const precision=n=>clamp(4-Math.floor(Math.log10(n)),2,10);
  const pair=(m,s)=>m==='okx'?s.split('-')[0]+'/USDT':m==='bn'?s.replace(/USDT$/,'/USDT'):m==='crypto'?s+'/USD':s;
  const quotes=new Map(), quoteRows=new Map(), pendingQuotes=new Set();
  let quoteTimer;
  const quoteKey=(m,s)=>m+'|'+s;
  const percent=new Intl.NumberFormat(locale,{style:'percent',signDisplay:'exceptZero',minimumFractionDigits:2,maximumFractionDigits:2});
  function updateTitle(){
    const source=$('provider').textContent;
    const last=$('price').textContent;
    const name=pair(market,symbol);
    const label=last==='—'?name:last+' '+name+(source && source!=='—'?' · '+source:'');
    const title=label+' | Nosce Island';
    if(document.title!==title)document.title=title;
  }
  function showQuote(key){
    const row=quoteRows.get(key);
    if(!row)return;
    const quote=quotes.get(key), active=key===quoteKey(market,symbol);
    const fresh=quote && Date.now()-quote.time<(isCrypto(row.m)?30000:120000);
    // The selected instrument always uses the chart's latest trade, even while inspecting history.
    const last=active && bars.length?bars.at(-1)[4]:fresh?quote.price:null;
    const delta=fresh && last?last/quote.previous-1:NaN;
    row.last.textContent=last?prices[precision(last)].format(last):'—';
    row.change.textContent=Number.isFinite(delta)?percent.format(delta):'—';
    row.last.classList.toggle('wide',row.last.textContent.length>10);
    row.change.classList.toggle('wide',row.change.textContent.length>8);
    row.change.dataset.direction=delta>=.00005?'up':delta<=-.00005?'down':'';
  }
  // Leave time for direct futures data when the Island relay hangs.
  async function relayJSON(url,signal,binance){
    const task=new AbortController();
    const cancel=()=>task.abort();
    if(signal.aborted)cancel();
    signal.addEventListener('abort',cancel,{once:true});
    const timeout=binance?setTimeout(cancel,5000):null;
    try{
      const res=await fetch(url,{credentials:'omit',signal:task.signal});
      if(!res.ok)throw Error();
      return await res.json();
    }finally{clearTimeout(timeout);signal.removeEventListener('abort',cancel);}
  }
  const validQuote=q=>[q?.price,q?.previous].every(v=>Number.isFinite(v)&&v>0);
  async function requestQuotes(m,names){
    const keys=names.map(s=>quoteKey(m,s));
    keys.forEach(key=>pendingQuotes.add(key));
    const abort=new AbortController(), timeout=setTimeout(()=>abort.abort(),m==='bn'?11500:8500);
    try{
      let data={};
      try{
        data=await relayJSON('/api/public/chart-quotes?'+new URLSearchParams({market:m,symbols:names.join(',')}),
          abort.signal,m==='bn') || {};
      }catch(error){if(m!=='bn')throw error;}
      if(m==='bn' && !names.some(s=>validQuote(data[s]))){
        const query=names.length===1?'?symbol='+encodeURIComponent(names[0]):'';
        const res=await fetch('https://fapi.binance.com/fapi/v1/ticker/24hr'+query,
          {credentials:'omit',referrerPolicy:'no-referrer',signal:abort.signal});
        if(!res.ok)throw Error();
        const raw=await res.json();
        for(const row of Array.isArray(raw)?raw:[raw]){
          if(names.includes(row?.symbol) && Math.abs(Date.now()-Number(row.closeTime))<90000)
            data[row.symbol]={price:Number(row.lastPrice),previous:Number(row.openPrice)};
        }
      }
      names.forEach((s,i)=>{
        const q=data[s];
        if(!quoteRows.has(keys[i])||!validQuote(q))return;
        quotes.set(keys[i],{price:q.price,previous:q.previous,time:Date.now()});
        showQuote(keys[i]);
      });
    }catch{ /* Unavailable prices age out on the next refresh. */ }
    finally{clearTimeout(timeout);keys.forEach(key=>pendingQuotes.delete(key));}
  }
  function refreshQuotes(){
    clearTimeout(quoteTimer);
    if(document.hidden || !quoteRows.size)return;
    const groups=new Map(), bounds=$('symbols').getBoundingClientRect();
    for(const [key,row] of quoteRows){
      const rect=row.button.getBoundingClientRect();
      if(rect.bottom<bounds.top-60||rect.top>bounds.bottom+60||rect.right<bounds.left-160||rect.left>bounds.right+160)continue;
      const {m,s}=row, group=m+'|'+s.slice(0,s.lastIndexOf(':')+1);
      const age=Date.now()-(quotes.get(key)?.time||0);
      if(pendingQuotes.has(key)||age<(isCrypto(m)?4500:29000))continue;
      showQuote(key);
      if(!groups.has(group))groups.set(group,{m,names:[]});
      groups.get(group).names.push(s);
    }
    for(const {m,names} of groups.values()){
      names.sort();
      while(names.length)requestQuotes(m,names.splice(0,32));
    }
    quoteTimer=setTimeout(refreshQuotes,5000);
  }
  function queueQuotes(){
    clearTimeout(quoteTimer);
    quoteTimer=setTimeout(refreshQuotes,80);
  }
  $('symbols').addEventListener('scroll',queueQuotes,{passive:true});
  new ResizeObserver(queueQuotes).observe($('symbols'));

  let okxDirectory, directoryPending=false;
  async function suggestOKX(){
    const input=$('ticker');
    input.removeAttribute('list');
    if(market!=='okx'||directoryPending||$('lookup').hidden)return;
    if(!okxDirectory){
      directoryPending=true;
      try{
        const res=await fetch('/api/public/okx-markets',{credentials:'omit'});
        if(!res.ok)return;
        const names=await res.json();
        okxDirectory=names.filter(s=>typeof s==='string'&&/^[A-Z0-9]{1,30}-USDT(-SWAP)?$/.test(s));
      }catch{return;}
      finally{directoryPending=false;}
    }
    if(market!=='okx'||$('lookup').hidden)return;
    const list=$('okxSymbols');
    const kind=isSpot()?'spot':'swap';
    if(list.dataset.kind!==kind){
      list.dataset.kind=kind;
      list.replaceChildren(...okxDirectory.filter(s=>s.endsWith('-SWAP')!==isSpot())
        .map(s=>new Option(s,s.split('-')[0])));
    }
    input.setAttribute('list',list.id);
  }
  function renderSymbols(){
    const gated=favorites && !watch;
    const session=account.dataset.session;
    $('watchGate').hidden=!gated || !$('watchRetry').hidden;
    $('watchLogin').hidden=session!=='guest';
    $('watchOffline').hidden=session!=='offline';
    $('watchPending').hidden=session==='guest'||session==='offline';
    $('lookup').hidden=gated;
    suggestOKX();
    $('symbols').hidden=gated;
    updateButtons('markets','market',favorites?'favorites':isCrypto(market)?'crypto':market);
    $('venues').hidden=favorites||!isCrypto(market);
    updateButtons('venues','venue',isSpot()?'spot':market);
    $('emptyWatch').hidden=!favorites || !watch || watch.items.length>0;
    star();
    quoteRows.clear();
    visibleMarks.disconnect();
    $('symbols').replaceChildren();
    const entries=favorites?(watch?.items ?? []).map(asset):[...new Set([...markets[market].filter(s=>market!=='okx'||s.endsWith('-SWAP')!==isSpot()),symbol])].map(s=>[market,s,unit(market)]);
    const contracts=entries.every(([m])=>isCrypto(m));
    $('change24').hidden=!contracts;
    $('changeDay').hidden=contracts;
    document.querySelector('.symbol-head').hidden=!entries.length;
    entries.forEach(([m,s,source],i)=>{
      const button=document.createElement('button');
      const name=m==='okx'?s.split('-')[0]:m==='bn'?s.replace(/USDT$/,''):s;
      const icon=document.createElement('span');
      icon.className='market-icon';
      icon.setAttribute('aria-hidden','true');
      icon.dataset.venue=m;icon.dataset.symbol=s;
      icon.textContent=m==='hk'?s.slice(-2):name.slice(0,2);
      const label=document.createElement('span'), last=document.createElement('span'), change=document.createElement('span');
      label.className='pair';last.className='last';change.className='change';
      const full=pair(m,s), split=full.lastIndexOf('/');
      label.append(split<0?full:full.slice(0,split));
      if(split>0){
        const suffix=document.createElement('small');
        suffix.textContent=full.slice(split);label.append(suffix);
      }
      if(favorites && m==='okx'){
        const venue=document.createElement('small');
        venue.className='venue';venue.textContent=source;label.append(venue);
      }
      button.title=full+' · '+source;
      button.append(icon,label,last,change);
      const key=quoteKey(m,s);
      quoteRows.set(key,{m,s,button,last,change});
      showQuote(key);
      const active=m===market && s===symbol;
      button.setAttribute('aria-pressed',active);
      button.onclick=()=>choose(m,s,interval);
      if(favorites){
        button.dataset.source=source;
        button.draggable=true;
        button.ondragstart=()=>{dragging=i;};
        button.ondragend=()=>{dragging=null;};
        button.ondragover=e=>e.preventDefault();
        button.ondrop=e=>{
          e.preventDefault();
          if(dragging===null||dragging===i)return;
          const next=watch.items.slice();
          next.splice(i,0,next.splice(dragging,1)[0]);dragging=null;syncWatch(next);
        };
      }
      $('symbols').append(button);
      visibleMarks.observe(icon);
      if(active)$('symbols').scrollTo({left:button.offsetLeft-$('symbols').offsetLeft-8,top:button.offsetTop-$('symbols').offsetTop-8});
    });
    for(const key of quotes.keys())if(!quoteRows.has(key))quotes.delete(key);
    queueQuotes();
  }
  function controls() {
    updateTitle();
    updateButtons('periods','interval',interval);
    $('instrument').textContent=market==='okx'?symbol.split('-')[0]:symbol;
    $('funding').hidden=!perpetual();
    document.querySelector('[data-study=OI]').hidden=!perpetual();
    $('currency').textContent=unit(market);
    $('delayed').hidden=isCrypto(market);
    $('ticker').placeholder=market==='okx'?'BTC':markets[market][0];
    $('ticker').inputMode=market==='hk'?'numeric':'text';
    renderSymbols();
    if(watch && market==='us')loadVenues();
    history.replaceState(null,'','?'+new URLSearchParams({market,symbol,interval}));
    document.querySelectorAll('.site-languages a').forEach(link=>link.search=location.search);
  }
  function health(mode) {
    $('feed').hidden=!mode;
    for(const id of ['stream','poll','stale']) $(id).hidden=mode!==id;
    $('help').hidden=drawing||mode==='stale';
  }
  const oiSamples=new Map(), rateLabel=$('funding').querySelector('b');
  let statsTimer,statsRequest;
  async function refreshStats(epoch){
    if(epoch!==generation||!perpetual())return;
    const task=statsRequest=new AbortController(), timeout=setTimeout(()=>task.abort(),9000);
    try{
      if(document.hidden)return;
      const res=await fetch('/api/public/contract-stats?'+new URLSearchParams({market,symbol,interval}),
        {signal:task.signal,credentials:'omit'});
      if(!res.ok)throw Error();
      const data=await res.json();
      if(epoch!==generation)return;
      if(data.market!==market||data.symbol!==symbol||data.interval!==interval||
        !Number.isFinite(data.sampledAt)||Math.abs(Date.now()-data.sampledAt)>120000)throw Error();
      rateLabel.textContent=Number.isFinite(data.funding)?(data.funding*100).toFixed(4)+'%':'—';
      const duration=durations[interval]*1000, origin=interval==='1w'?345600000:0;
      for(const [t,oi] of data.oi){
        if(Number.isFinite(t)&&Number.isFinite(oi)&&oi>=0&&t<=Date.now()+5000)
          oiSamples.set(Math.floor((t-origin)/duration)*duration+origin,oi);
      }
      schedule();
    }catch{if(epoch===generation)rateLabel.textContent='—';}
    finally{
      clearTimeout(timeout);
      if(epoch===generation)statsTimer=setTimeout(()=>refreshStats(epoch),30000);
    }
  }
  function stop() {
    clearTimeout(statsTimer);statsRequest?.abort();
    generation++;
    clearTimeout(timer);
    controller?.abort();
    olderRequest?.abort();olderRequest=null;
    historyLine=-1;historyState='';$('history').hidden=true;
    socket?.close();
    socket=null; streamAt=0;
  }
  const defaultOffset = () => -Math.round(count*.12);
  function reset() {
    count=canvas.clientWidth<600?48:94;
    cursor=null; offset=null; focusedLine=historyLine=-1; schedule();
  }
  function choose(m,s,i) {
    autoOpen=false;
    if (!s) { $('ticker').focus(); return; }
    if (m===market && s===symbol && i===interval && bars.length && status.hidden) return;
    stop();
    const same=m===market && s===symbol;
    pendingSelection=false;
    if(!same || geom)pendingLine=-1;
    if(same && i!==interval && geom){
      pendingLine=selected>=0?selected:lines.findLastIndex(line=>{
        const [a,b]=line.map(geom.screen);
        return Math.max(a[0],b[0])>=geom.left && Math.min(a[0],b[0])<=geom.right &&
          Math.max(a[1],b[1])>=geom.top && Math.min(a[1],b[1])<=geom.bottom;
      });
    }
    if(!same)locateNext=-1;
    market=m;symbol=s;interval=i;
    $('ticker').value='';
    if(!same) {
      $('price').textContent=$('stamp').textContent=$('provider').textContent='—';
      bars=[]; ctx.clearRect(0,0,canvas.clientWidth,canvas.clientHeight);
    }
    controls(); start();star();
  }
  // Direct public snapshots keep crypto usable if the site relay is unavailable.
  async function snapshot(signal,before) {
    const params={market,symbol,interval};
    if(before){
      params.before=before;
      if(!isCrypto(market))params.source=$('provider').textContent;
    }
    try {
      const data=await relayJSON('/api/public/candles?'+new URLSearchParams(params),signal,market==='bn');
      if(market==='bn' && checkedRows(data).length<2 && !before)throw Error();
      return data;
    } catch (error) {
      if(signal.aborted)throw error;
      if(market==='okx'){
        const bar={'15m':'15m','1h':'1H','4h':'4H','1d':'1Dutc','1w':'1Wutc'}[interval];
        const path=before?'history-candles':'candles';
        const params=new URLSearchParams({instId:symbol,bar,limit:300,...(before?{after:before}:{})});
        const res=await fetch('https://www.okx.com/api/v5/market/'+path+'?'+params,
          {signal,credentials:'omit',referrerPolicy:'no-referrer'});
        if(!res.ok)throw error;
        const data=await res.json();
        if(data.code!=='0'||!Array.isArray(data.data))throw error;
        const rows=data.data.reverse().map(b=>[...b.slice(0,5),b[isSpot()?5:6]].map(Number)).filter(valid);
        return {market,symbol,interval,source:isSpot()?'OKX Spot':'OKX Swap',bars:rows};
      }
      if(market==='bn'){
        const res=await fetch('https://fapi.binance.com/fapi/v1/klines?'+new URLSearchParams({symbol,interval,limit:512,...(before?{endTime:before-1}:{})}),
          {signal,credentials:'omit',referrerPolicy:'no-referrer'});
        if(!res.ok)throw error;
        const rows=(await res.json()).map(b=>b.slice(0,6).map(Number)).filter(valid);
        return {market,symbol,interval,source:'Binance Futures',bars:rows};
      }
      if(market!=='crypto')throw error;
      const endTime=before?before-1:Date.now(),startTime=Math.max(0,endTime+1-512*durations[interval]*1000);
      const res=await fetch('https://api.hyperliquid.xyz/info',{method:'POST',signal,credentials:'omit',
        headers:{'Content-Type':'application/json'},body:JSON.stringify({type:'candleSnapshot',req:{coin:symbol,interval,startTime,endTime}})});
      if(!res.ok)throw Error();
      const rows=(await res.json()).filter(b=>b.s===symbol&&b.i===interval)
        .map(b=>[b.t,b.o,b.h,b.l,b.c,b.v].map(Number)).filter(valid);
      return {market,symbol,interval,source:'Hyperliquid',bars:rows.slice(-512)};
    }
  }
  function checkedRows(data){
    const rows=data.bars;
    if(data.market!==market||data.symbol!==symbol||data.interval!==interval||!Array.isArray(rows)||
       !rows.every((b,j)=>valid(b)&&(!j||b[0]>rows[j-1][0])))throw Error();
    return rows;
  }

  // The viewport is measured from the newest candle. Prepending history leaves it anchored.
  async function loadEarlier(){
    if(!bars.length || olderRequest || historyState || document.hidden)return;
    const before=bars[0][0], epoch=generation, task=olderRequest=new AbortController();
    const timeout=setTimeout(()=>task.abort(),18000);
    historyState='loading';schedule();
    try{
      const data=await snapshot(task.signal,before);
      if(epoch!==generation || task!==olderRequest)return;
      if(data.source!==$('provider').textContent)throw Error();
      const page=checkedRows(data).filter(b=>b[0]<bars[0][0]);
      historyState=page.length?'':'end';
      if(page.length){
        bars=page.concat(bars);
        indicators();
      }
    }catch{
      if(task===olderRequest)historyState='failed';
    }finally{
      clearTimeout(timeout);
      if(task===olderRequest){
        olderRequest=null;
        if(historyLine>=0 && historyState!=='failed')frameLine(historyLine);
        schedule();
      }
    }
  }
  $('historyRetry').onclick=()=>{historyState='';loadEarlier();};

  function appendOffset(added){
    if(offset>0)offset+=added;
    if(gesture?.offset>0)gesture.offset+=added;
  }
  function start(resume=false) {

    const epoch=++generation;
    if(!resume){oiSamples.clear();rateLabel.textContent='—';}
    refreshStats(epoch);
    formatter=new Intl.DateTimeFormat('sv-SE',{timeZone:market==='hk'?'Asia/Hong_Kong':market==='us'?'America/New_York':undefined,
      year:'numeric',month:'2-digit',day:'2-digit',...(durations[interval]<86400?{hour:'2-digit',minute:'2-digit'}:{})});
    gesture=null;pointers.clear();clearTimeout(hold);
    if(!resume||!bars.length) {
      bars=[];geom=null;toggleDraw(false);reset();health(null);
      status.hidden=false;
      $('pending').hidden=false;
      $('unavailable').hidden=$('retry').hidden=true;
      $('at').textContent='—'; values.forEach(b=>b.textContent='—');
      lines=loadLines();
      $('locate').hidden=!lines.length;
      if(locateNext>=lines.length)locateNext=-1;
    } else {
      cursor=null;health('poll');schedule();
    }
    let failures=0;
    async function refresh() {
      // Don't overwrite a live candle with an older cached snapshot.
      if(streamAt && Date.now()-streamAt<15000) {
        timer=setTimeout(refresh,15000);
        return;
      }
      const abort = controller = new AbortController();
      const timeout = setTimeout(()=>abort.abort(),18000);
      const begun=Date.now();
      try {
        const data=await snapshot(abort.signal);
        if(epoch!==generation) return;
        const rows=checkedRows(data);
        if(rows.length<2 || rows.at(-1)[0]>Date.now()+5000)throw Error();
        failures=0;
        const latest=bars.at(-1);
        if(!latest || (rows.at(-1)[0]>=latest[0] && streamAt<begun)) {
          // Polling replaces the overlapping tail only. Do not mix stock providers.
          let keep=0;
          if(latest && data.source===$('provider').textContent && rows[0][0]<=latest[0]){
            keep=bars.length;
            while(keep && bars[keep-1][0]>=rows[0][0])keep--;
            appendOffset(keep+rows.length-bars.length);
          }else if(latest){
            olderRequest?.abort();olderRequest=null;
            historyState='';historyLine=-1;
          }
          bars=keep?bars.slice(0,keep).concat(rows):rows;
          $('provider').textContent=data.source;
          if(pendingLine>=0){
            frameLine(pendingLine);
            if(pendingSelection && lines[pendingLine]){
              selected=pendingLine;$('delete').hidden=false;
            }
            pendingLine=-1;pendingSelection=false;
          }
          publish(keep);
        }
        status.hidden=true;
        if(Date.now()-streamAt>16000) {
          health('poll');
          if(socket && Date.now()-(streamAt||socketStarted)>45000) {socket.close();socket=null;streamAt=0;}
        }
        if(market==='crypto'&&!socket) connect(epoch);
      } catch {
        if(epoch!==generation) return;
        failures++;
        if(!bars.length) {
          timer=setTimeout(refresh,Math.min(60000,3000*2**Math.min(failures-1,5)));
          $('pending').hidden=true;
          $('unavailable').hidden=$('retry').hidden=false;
          ctx.clearRect(0,0,canvas.clientWidth,canvas.clientHeight);
          $('price').textContent=$('stamp').textContent='—';updateTitle();
          return;
        }
        if(Date.now()-streamAt>16000) health('stale');
      } finally { clearTimeout(timeout); }
      if(epoch===generation) timer=setTimeout(refresh,document.hidden?30000:failures?Math.min(60000,3000*2**Math.min(failures-1,5)):market==='okx'?3000:market==='bn'?5000:market==='crypto'?15000:60000);
    }
    refresh();
  }
  function connect(epoch) {
    let ws;
    try {ws=socket=new WebSocket('wss://api.hyperliquid.xyz/ws');} catch {return;}
    socketStarted=Date.now();
    ws.onopen=()=>{if(epoch===generation) ws.send(JSON.stringify({method:'subscribe',subscription:{type:'candle',coin:symbol,interval}}));};
    ws.onmessage=e=>{
      if(epoch!==generation||ws!==socket) return;
      let msg;
      try { msg=JSON.parse(e.data); } catch { return; }
      const b=Array.isArray(msg.data)?msg.data.at(-1):msg.data;
      if(msg.channel!=='candle'||b?.s!==symbol||b.i!==interval) return;
      const next=[b.t,b.o,b.h,b.l,b.c,b.v].map(Number);
      const last=bars.at(-1);
      if(!valid(next)||next[0]<last[0]||next[0]>Date.now()+5000) return;
      if(next[0]===last[0]) bars[bars.length-1]=next;
      else {bars.push(next);appendOffset(1);}
      streamAt=Date.now(); health('stream'); publish(bars.length-1);
    };
    ws.onclose=()=>{if(ws===socket){socket=null;streamAt=0;health('stale');}};
  }
  function publish(from=0) {
    const b=bars.at(-1);
    digits=precision(b[4]);
    $('price').textContent=price(b[4]);
    updateTitle();
    if(document.hidden)return;
    star();indicators(from);
    showQuote(quoteKey(market,symbol));
    $('stamp').textContent=stamp(b[0])+(market==='us'?' ET':market==='hk'?' HKT':'');
    schedule();
  }
  function schedule() {
    if(!renderFrame) renderFrame=requestAnimationFrame(()=>{renderFrame=null;paint();});
  }
  // Resume recursive indicators at the changed tail instead of replaying years on each tick.
  function indicators(from=0) {
    if(!from)records=[];
    const seed=records[from-1];
    let fast=seed?.fast??bars[0][4],slow=seed?.slow??fast,signal=seed?.macd[1]??0,run=seed?.run??0;
    for(let i=from;i<bars.length;i++){
      const b=bars[i];
      fast+=(b[4]-fast)*2/13;slow+=(b[4]-slow)*2/27;
      const diff=fast-slow;
      signal+=(diff-signal)*.2;
      const avg=n=>i+1<n?NaN:bars.slice(i+1-n,i+1).reduce((sum,row)=>sum+row[4],0)/n;
      const mid=avg(20);
      const d=i<19?NaN:2*Math.sqrt(bars.slice(i-19,i+1).reduce((sum,r)=>sum+(r[4]-mid)**2,0)/20);
      // Match CandleTD and TdSequence. Keep the run saturated after 13 until it resets.
      const direction=i<4?0:Math.sign(b[4]-bars[i-4][4]);
      run=direction===Math.sign(run)?direction*Math.min(14,Math.abs(run)+1):direction;
      const td=Math.abs(run)<=13?run:0;
      records[i]={fast,slow,run,MA:[avg(5),avg(10),mid],BOLL:[mid+d,mid,mid-d],macd:[diff,signal,diff-signal],td};
    }
  }
  function drawTD(first,last,step,x,y,top,bottom,up,down,paper){
    ctx.save();
    const previous=new Map();
    for(let i=first;i<=last;i++){
      const n=records[i].td, value=Math.abs(n);
      const milestone=value===9||value===13;
      if(!n || (!milestone && step<tdSpacing))continue;
      const above=n>0, dir=above?-1:1, color=above?up:down;
      const center=x(i), half=value<10?7:8.5;
      const tip=y(bars[i][above?2:3])+dir*3;
      let cy=tip+dir*10;
      // At very high density, separate nearby milestone labels on the same side.
      const prev=previous.get(dir);
      if(prev && center-prev.x<17 && Math.abs(cy-prev.y)<16){
        cy=clamp(prev.y+dir*17,top+8,bottom-8);
      }
      previous.set(dir,{x:center,y:cy});
      ctx.beginPath();
      ctx.moveTo(center,cy-dir*10);
      ctx.lineTo(center+3,cy-dir*7);
      ctx.lineTo(center+half,cy-dir*7);
      ctx.lineTo(center+half,cy+dir*7);
      ctx.lineTo(center-half,cy+dir*7);
      ctx.lineTo(center-half,cy-dir*7);
      ctx.lineTo(center-3,cy-dir*7);
      ctx.closePath();
      ctx.fillStyle=milestone?color:paper;
      ctx.fill();
      if(!milestone){
        ctx.strokeStyle=color;ctx.lineWidth=.9;ctx.stroke();
      }
      ctx.textAlign='center';
      ctx.font=(milestone?'650':'500')+' 10.5px system-ui,sans-serif';
      ctx.fillStyle=milestone?paper:color;
      ctx.fillText(String(value),center,cy+.5);
    }
    ctx.restore();
  }
  function paint() {
    if(!bars.length) return;
    const W=canvas.clientWidth,H=canvas.clientHeight,r=Math.min(3,devicePixelRatio||1);
    if(W<100||H<100) return;
    if(canvas.width!==Math.round(W*r)||canvas.height!==Math.round(H*r)){
      canvas.width=Math.round(W*r);canvas.height=Math.round(H*r);
    }
    ctx.setTransform(r,0,0,r,0,0);ctx.clearRect(0,0,W,H);
    const css=getComputedStyle(canvas);
    const color=k=>css.getPropertyValue('--'+k).trim();
    const [up,down,ink,muted,grid,paper,primary,...accents]=['up','down','ink','muted','grid','card','green','gold','blue','violet'].map(color);
    const font=W<600?10:12;
    ctx.font='500 '+font+'px system-ui,sans-serif';
    ctx.textBaseline='middle';
    const line=(x,y,X,Y,c,width=1,dash=[])=>{
      ctx.beginPath();ctx.setLineDash(dash);ctx.moveTo(x,y);ctx.lineTo(X,Y);ctx.strokeStyle=c;ctx.lineWidth=width;ctx.stroke();ctx.setLineDash([]);
    };
    const label=(s,x,y,c=muted,a='left')=>{ctx.textAlign=a;ctx.fillStyle=c;ctx.fillText(s,x,y);};
    const tag=(s,x,y,c)=>{
      const w=ctx.measureText(s).width+12;
      x=clamp(x,w/2,W-w/2);
      ctx.fillStyle=c;ctx.fillRect(x-w/2,y-10,w,20);label(s,x,y,paper,'center');
    };
    const lower=['VOL','OI','MACD'].filter(k=>studies.has(k)&&(k!=='OI'||perpetual()));
    const sub=Math.floor(H*(lower.length===3 ? .135 : lower.length===2 ? .17 : .21));
    const top=28, bottom=H-24-lower.length*sub;
    const left=W<600?8:18;
    const right=W-Math.max(72,ctx.measureText(price(bars.at(-1)[4])).width+20);
    count=clamp(count,Math.min(12,bars.length),bars.length);
    // Negative offsets reserve empty slots. Only real bars contribute to scales and studies.
    offset=clamp(offset??defaultOffset(),-Math.floor(count*.7),bars.length-count);
    const latest=bars.length-1, end=latest-offset, first=end-count+1;
    const last=Math.min(end,latest), step=(right-left)/count;
    const nearStart=count===bars.length || (offset>0 && first<=clamp(count,40,128));
    if(nearStart)loadEarlier();
    $('history').hidden=!historyState || (historyState==='end' ? first>1 : !nearStart && historyLine<0);
    $('historyLoading').hidden=historyState!=='loading';
    $('historyEnd').hidden=historyState!=='end';
    $('historyRetry').hidden=historyState!=='failed';
    const x=i=>left+(i-first+.5)*step;
    const study=studies.has('MA')?'MA':studies.has('BOLL')?'BOLL':null;

    let hi=-Infinity,lo=Infinity,maxVolume=1,macdExtent=1e-12;
    for(let i=first;i<=last;i++){
      hi=Math.max(hi,bars[i][2]);lo=Math.min(lo,bars[i][3]);
      maxVolume=Math.max(maxVolume,bars[i][5]);
      if(studies.has('MACD'))for(const value of records[i].macd)macdExtent=Math.max(macdExtent,Math.abs(value));
      if(study) for(const v of records[i][study]) if(Number.isFinite(v)){hi=Math.max(hi,v);lo=Math.min(lo,v);}
    }
    // Keep the focused drawing in the price range until the next manual pan or zoom.
    if(lines[focusedLine]){
      for(const p of lines[focusedLine]){
        const i=lineIndex(p);
        if(i>=first && i<=end){hi=Math.max(hi,p.v);lo=Math.min(lo,p.v);}
      }
    }
    const tdEnabled=studies.has('TD');
    const inset=tdEnabled?(step<4.25?38:21):0;
    const pad=(hi-lo||hi*.005)*Math.max(.09,inset/(bottom-top-2*inset));
    hi+=pad;lo-=pad;
    const y=v=>top+(hi-v)/(hi-lo)*(bottom-top);
    const index=X=>clamp(Math.floor((X-left)/step)+first,first,end);
    // Count forward from a real candle, so stock drawings also survive overnight and holiday gaps.
    function point(X,Y){
      const i=index(X), v=hi-(clamp(Y,top,bottom)-top)/(bottom-top)*(hi-lo);
      return i>latest ? {t:bars[latest][0],ahead:i-latest,v,period:interval} : {t:bars[i][0],v,period:interval};
    }
    const screen=p=>[x(lineIndex(p)),y(p.v)];
    const timeLabel=i=>i<=latest ? stamp(bars[i][0]) : isCrypto(market)
      ? stamp(bars[latest][0]+(i-latest)*durations[interval]*1000) : '+'+(i-latest)+' × '+interval;
    geom={left,top,right,bottom,step,index,point,screen};
    const focus=cursor?Math.min(index(cursor.x),latest):latest;
    const current=bars[focus],tone=current[4]>=current[1]?up:down;
    $('at').textContent=stamp(current[0]);
    values.forEach((el,i)=>{el.textContent=price(current[i+1]);el.style.color=tone;});
    for(let j=0;j<=4;j++){
      const Y=top+(bottom-top)*j/4;
      line(0,Y,W,Y,grid);
      label(price(hi-(hi-lo)*j/4),W-6,Y-6,muted,'right');
    }
    const ticks=Math.max(2,Math.floor((right-left)/(durations[interval]<86400?140:110)));
    for(let j=0;j<ticks;j++){
      const i=first+Math.floor((j+.5)*count/ticks);
      line(x(i),top,x(i),bottom,grid);
      if(i<=latest||isCrypto(market)) label(timeLabel(i),x(i),bottom+12,muted,'center');
    }
    const width=Math.max(1,Math.min(22,step*.72));
    function path(get,scale,c){
      ctx.beginPath();
      for(let i=first;i<=last;i++){const v=get(i);if(Number.isFinite(v)) ctx.lineTo(x(i),scale(v));}
      ctx.lineWidth=1.3;ctx.strokeStyle=c;ctx.stroke();
    }
    for(let i=first;i<=last;i++){
      const [,o,h,l,c]=bars[i],col=c>=o?up:down;
      line(x(i),y(l),x(i),y(h),col);
      ctx.fillStyle=col;ctx.fillRect(x(i)-width/2,Math.min(y(o),y(c)),width,Math.max(1,Math.abs(y(o)-y(c))));
    }
    if(study){
      let dx=left;
      records[focus][study].forEach((value,k)=>{
        path(i=>records[i][study][k],y,accents[k]);
        const text=(study==='MA'?['MA5','MA10','MA20']:['UP','BOLL','DN'])[k]+' '+price(value);
        label(text,dx,12,accents[k]);dx+=ctx.measureText(text).width+14;
      });
    }
    ctx.save();ctx.beginPath();ctx.rect(0,top,right,bottom-top);ctx.clip();
    if(tdEnabled)drawTD(first,last,step,x,y,top,bottom,up,down,paper);
    const segments=draft?[...lines,[draft,cursor?point(cursor.x,cursor.y):draft]]:lines;
    segments.forEach(([a,b],i)=>{
      const [X,Y]=screen(a), [xx,yy]=screen(b);
      line(X,Y,xx,yy,ink,2);
      if(Math.hypot(X-xx,Y-yy)<3){
        ctx.beginPath();ctx.arc(X,Y,2,0,Math.PI*2);ctx.fillStyle=ink;ctx.fill();
      }
      if(i===selected||i===lines.length) for(const [u,v] of [[X,Y],[xx,yy]]){
        ctx.beginPath();ctx.arc(u,v,5,0,Math.PI*2);ctx.fillStyle=paper;ctx.fill();ctx.strokeStyle=primary;ctx.stroke();
      }
    });
    ctx.restore();
    if(last===latest){
      const b=bars[last],col=b[4]>=b[1]?up:down;
      line(x(last),y(b[4]),W,y(b[4]),col,1,[3,3]);
      tag(price(b[4]),W,y(b[4]),col);
      const remaining=Math.ceil((b[0]+durations[interval]*1000-Date.now())/1000);
      if(isCrypto(market) && remaining>0){
        const clock=[Math.floor(remaining/3600),Math.floor(remaining/60)%60,remaining%60];
        if(!clock[0])clock.shift();
        tag(clock.map(n=>String(n).padStart(2,'0')).join(':'),W,y(b[4])+(y(b[4])+30<bottom?19:-19),col);
      }
    }
    lower.forEach((name,k)=>{
      const a=bottom+24+sub*k,floor=a+sub-6;
      line(0,a,W,a,grid);
      if(name==='OI'){
        const points=[];
        let min=Infinity,max=-Infinity;
        for(let i=first;i<=last;i++){
          const v=oiSamples.get(bars[i][0]);
          if(v==null)continue;
          min=Math.min(min,v);max=Math.max(max,v);points.push([i,v]);
        }
        const value=oiSamples.get(current[0]);
        label('OI  '+(value==null?'—':volume.format(value)),left,a+11);
        if(!points.length)return;
        const level=v=>floor-3-(max===min?.5:(v-min)/(max-min))*Math.max(1,sub-29);
        label(volume.format(max),W-6,a+11,muted,'right');
        let prev;
        for(const [i,v] of points){
          if(prev && prev[0]===i-1)line(x(i-1),level(prev[1]),x(i),level(v),accents[1],1.5);
          else{ctx.fillStyle=accents[1];ctx.beginPath();ctx.arc(x(i),level(v),2.5,0,Math.PI*2);ctx.fill();}
          prev=[i,v];
        }
      }else if(name==='VOL'){
        const max=maxVolume;
        label('VOL  '+volume.format(current[5]),left,a+11);
        label(volume.format(max),W-6,a+11,muted,'right');
        ctx.globalAlpha=.72;
        for(let i=first;i<=last;i++){
          ctx.fillStyle=bars[i][4]>=bars[i][1]?up:down;
          ctx.fillRect(x(i)-width/2,floor,width,-bars[i][5]/max*(sub-23));
        }
        ctx.globalAlpha=1;
      }else{
        const extent=macdExtent;
        const level=v=>floor-(1+v/extent)*(sub-23)/2;
        label('MACD (12,26,9)',left,a+11);
        line(0,level(0),W,level(0),grid);
        for(let i=first;i<=last;i++){
          const v=records[i].macd[2],col=v>=0?up:down;
          const Y=level(v),height=level(0)-Y;
          if(width>3&&Math.abs(height)>2&&i&&Math.abs(v)<Math.abs(records[i-1].macd[2])){
            ctx.strokeStyle=col;ctx.lineWidth=1;ctx.strokeRect(x(i)-width/2,Y,width,height);
          }else{ctx.fillStyle=col;ctx.fillRect(x(i)-width/2,Y,width,height);}
        }
        for(let j=0;j<2;j++)path(i=>records[i].macd[j],level,accents[j]);
      }
    });
    if(cursor){
      const X=clamp(cursor.x,left,right);
      line(X,top,X,H,muted,1,[4,4]);tag(timeLabel(index(X)),X,bottom+12,ink);
      if(cursor.y>=top && cursor.y<=bottom){
        line(0,cursor.y,W,cursor.y,muted,1,[4,4]);
        tag(price(point(X,cursor.y).v),W,cursor.y,ink);
      }
    }
  }
  function save(){
    $('locate').hidden=!lines.length;locateNext=-1;
    try {localStorage.setItem(lineKey(),JSON.stringify(lines));} catch {}
    schedule();
  }
  function toggleDraw(on) {
    drawing=on;draft=null;selected=-1;historyLine=-1;
    $('draw').setAttribute('aria-pressed',on);
    $('delete').hidden=true;
    $('lineHelp').hidden=!on;$('help').hidden=on;
    schedule();
  }
  function zoom(n,center=.5){
    if(!geom) return;
    focusedLine=historyLine=-1;
    const next=clamp(Math.round(n),Math.min(12,bars.length),bars.length);
    if(offset<0 && center===1) offset=Math.round(offset*next/count);
    else offset+=Math.round((count-next)*(1-center));
    count=next;cursor=null;schedule();
  }
  function hit(p) {
    for(let i=lines.length-1;i>=0;i--){
      const line=lines[i];
      const [x,y]=geom.screen(line[0]),[u,v]=geom.screen(line[1]);
      const d=clamp(((p.x-x)*(u-x)+(p.y-y)*(v-y))/((u-x)**2+(v-y)**2||1),0,1);
      if(Math.hypot(x+(u-x)*d-p.x,y+(v-y)*d-p.y)<12) return i;
    }
    return -1;
  }
  function pos(e){
    const box=canvas.getBoundingClientRect();
    return {x:e.clientX-box.left,y:e.clientY-box.top};
  }
  const distance=()=>{const [a,b]=pointers.values();return Math.hypot(a.x-b.x,a.y-b.y)||1;};
  canvas.onpointerdown=e=>{
    if(!geom||e.button!==0)return;
    const p=pos(e);
    canvas.setPointerCapture(e.pointerId);
    pointers.set(e.pointerId,p);clearTimeout(hold);
    if(pointers.size>1){gesture={pinch:distance(),count};return;}
    gesture={start:p,offset};
    if(!drawing&&selected>=0) {
      gesture.handle=lines[selected].findIndex(t=>{const [x,y]=geom.screen(t);return Math.hypot(x-p.x,y-p.y)<16;});
    }
    if(e.pointerType==='touch'&&!drawing) hold=setTimeout(()=>{
      if(gesture&&!gesture.moved){gesture.inspect=true;cursor=p;schedule();}
    },320);
  };
  canvas.onpointermove=e=>{
    if(!geom) return;
    const p=pos(e);
    if(pointers.has(e.pointerId))pointers.set(e.pointerId,p);
    if(!gesture){if(e.pointerType!=='touch'){cursor=p;schedule();}return;}
    if(gesture.pinch){if(pointers.size===2)zoom(gesture.count*gesture.pinch/distance());return;}
    const delta=p.x-gesture.start.x;
    if(Math.hypot(delta,p.y-gesture.start.y)>5){gesture.moved=true;clearTimeout(hold);}
    if(drawing||gesture.inspect){cursor=p;}
    else if(gesture.handle>=0){lines[selected][gesture.handle]=geom.point(p.x,p.y);}
    else if(gesture.moved){focusedLine=historyLine=-1;offset=gesture.offset+Math.round(delta/geom.step);cursor=null;}
    schedule();
  };
  function finish(e){
    clearTimeout(hold);
    pointers.delete(e.pointerId);
    if(!gesture||pointers.size) return;
    const g=gesture,p=pos(e);
    gesture=null;
    if(!geom||g.pinch||e.type==='pointercancel')return;
    if(g.handle>=0){save();return;}
    if(drawing && (p.y<geom.top || p.y>geom.bottom))return;
    if(drawing){
      const b=geom.point(p.x,p.y),a=draft||(g.moved?geom.point(g.start.x,g.start.y):null);
      if(a && (a.t!==b.t || a.ahead!==b.ahead)){
        lines.push([a,b]); toggleDraw(false);selected=lines.length-1;
        $('delete').hidden=false;$('delete').scrollIntoView({block:'nearest',inline:'nearest'});save();
      }else draft=b;
    }else if(!g.moved&&!g.inspect){
      selected=hit(p);$('delete').hidden=selected<0;
      cursor=null;if(selected<0 && offset>0)offset=defaultOffset();
    }
    schedule();
  }
  canvas.onpointerup=canvas.onpointercancel=finish;
  canvas.onpointerleave=e=>{if(!gesture&&e.pointerType!=='touch'){cursor=null;schedule();}};
  canvas.addEventListener('wheel',e=>{
    if(!geom)return;
    e.preventDefault();
    if(Math.abs(e.deltaX)>Math.abs(e.deltaY)) {focusedLine=historyLine=-1;offset-=Math.round(e.deltaX/geom.step);schedule();}
    else zoom(count*(e.deltaY>0?1.16:.86),clamp((pos(e).x-geom.left)/(geom.right-geom.left),0,1));
  },{passive:false});
  canvas.onkeydown=e=>{
    if(!geom)return;
    if(e.key==='Escape') {cursor=null;toggleDraw(false);}
    if(e.key==='Delete'&&selected>=0)$('delete').click();
    if(['ArrowLeft','ArrowRight'].includes(e.key)){
      e.preventDefault();
      cursor={x:clamp((cursor?.x??geom.right)+(e.key==='ArrowLeft'?-1:1)*geom.step,geom.left,geom.right),y:0};
      schedule();
    }
  };
  $('plus').onclick=()=>zoom(count*.75,1);
  $('minus').onclick=()=>zoom(count*1.3,1);
  $('reset').onclick=()=>{toggleDraw(false);reset();};
  $('draw').onclick=()=>{if(geom)toggleDraw(!drawing);};
  $('delete').onclick=()=>{if(selected>=0){focusedLine=-1;lines.splice(selected,1);toggleDraw(false);save();}};
  $('retry').onclick=()=>{stop();start();};
  $('lookup').onsubmit=e=>{
    e.preventDefault();
    const s=normalize($('ticker').value,isSpot());
    if(!s){$('ticker').setCustomValidity($('unavailable').textContent);$('ticker').reportValidity();return;}
    $('ticker').blur();$('ticker').value='';favorites=false;
    if(symbol===s)renderSymbols();
    choose(market,s,interval);
  };
  $('ticker').oninput=()=>$('ticker').setCustomValidity('');
  $('markets').querySelectorAll('button').forEach(b=>b.onclick=()=>{
    const m=b.dataset.market;
    autoOpen=false;
    favorites=m==='favorites';
    if(favorites||m===market){renderSymbols();return;}
    $('ticker').setCustomValidity('');choose(m,markets[m][0],isCrypto(m)?'15m':'1d');
  });
  $('venues').querySelectorAll('button').forEach(b=>b.onclick=()=>{
    const v=b.dataset.venue, m=v==='spot'?'okx':v;
    if(m===market && (v==='spot')===isSpot())return;
    const base=symbol.replace(/-?USDT(-SWAP)?$/,'');
    const name=m==='okx'?base+'-USDT'+(v==='spot'?'':'-SWAP'):m==='bn'?base+'USDT':base;
    $('ticker').setCustomValidity('');
    choose(m,/^[A-Z0-9]{1,30}$/.test(base)?name:markets[m][v==='spot'?1:0],interval);
  });
  $('periods').querySelectorAll('button').forEach(b=>b.onclick=()=>choose(market,symbol,b.dataset.interval));
  const buttons=document.querySelectorAll('[data-study]');
  function syncStudies(){buttons.forEach(b=>b.setAttribute('aria-pressed',studies.has(b.dataset.study)));schedule();}
  buttons.forEach(b=>b.onclick=()=>{
    const name=b.dataset.study;
    if(studies.has(name))studies.delete(name);
    else{if(name==='MA'||name==='BOLL')studies.delete(name==='MA'?'BOLL':'MA');studies.add(name);}
    if(name==='TD'){
      try { localStorage.setItem('island.chart.td',studies.has('TD')?'1':'0'); } catch {}
    }
    syncStudies();
  });
  function theme(dark){
    document.body.classList.toggle('dark',dark);
    $('theme').setAttribute('aria-pressed',dark);schedule();
  }
  try { theme((localStorage.getItem('island.theme')??(matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light'))==='dark'); } catch {}
  $('theme').onclick=()=>{
    theme(!document.body.classList.contains('dark'));
    try { localStorage.setItem('island.theme',document.body.classList.contains('dark')?'dark':'light'); } catch {}
  };
  setInterval(()=>{
    if(!document.hidden && isCrypto(market) && offset<=0 && geom) schedule();
  },1000);
  new ResizeObserver(schedule).observe(canvas);
  // Keep the active ticker alive for the browser tab without drawing a hidden chart.
  document.addEventListener('visibilitychange',()=>{
    if(document.hidden){clearTimeout(quoteTimer);return;}
    if(bars.length)publish();
    queueQuotes();
    if(!streamAt || Date.now()-streamAt>15000){stop();start(true);}
  });
  window.addEventListener('online',()=>{if(!document.hidden){stop();start(true);queueQuotes();}});
  window.addEventListener('pagehide',stop);
  window.addEventListener('pageshow',e=>{if(e.persisted){stop();start(true);queueQuotes();}});
  controls();syncStudies();start();
})();
