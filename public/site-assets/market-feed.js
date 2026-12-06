/* Public, read-only Hyperliquid perpetual mark prices. No account or API keys. */
(function(root){
'use strict';
const SYMBOLS=['BTC','ETH','SOL'];
const CANDLE_INTERVAL=15*60*1000;
const CANDLE_LIMIT=43;
function parseContext(symbol,ctx,receivedAt,transport){
 if(!SYMBOLS.includes(symbol)||!ctx||typeof ctx!=='object')return null;
 const price=Number(ctx.markPx),previous=Number(ctx.prevDayPx);
 if(!Number.isFinite(price)||price<=0)return null;
 return {symbol,price,change:Number.isFinite(previous)&&previous>0?(price/previous-1)*100:null,receivedAt,transport};
}
const QUOTE_MAX_AGE=15000;
function parseCandle(value){
 if(value?.s!=='BTC'||value.i!=='15m')return null;
 const time=Number(value.t);
 const [open,high,low,close]=[value.o,value.h,value.l,value.c].map(Number);
 if(!Number.isSafeInteger(time)||time<=0||time%CANDLE_INTERVAL!==0||
    ![open,high,low,close].every(price=>Number.isFinite(price)&&price>0)||
    low>Math.min(open,close)||high<Math.max(open,close))return null;
 return {time,open,high,low,close};
}
function priceMovement(quote,previous){
 if(!previous||quote.symbol!==previous.symbol||quote.receivedAt<previous.receivedAt||
    quote.receivedAt-previous.receivedAt>=QUOTE_MAX_AGE)return null;
 return quote.price===previous.price?(previous.movement??null):quote.price-previous.price;
}
function quoteHealth(quotes,now,transport){
 const observed=quotes.filter(Boolean);
 const lastReceived=observed.length?Math.min(...observed.map(quote=>quote.receivedAt)):null;
 let state='outdated';
 if(observed.some(quote=>now-quote.receivedAt>=QUOTE_MAX_AGE))return {state,lastReceived};
 if(transport==='reconnecting'||(transport==='connecting'&&observed.length))state='reconnecting';
 else if(transport==='connecting')state='connecting';
 else if(quotes.length&&observed.length===quotes.length&&['stream','snapshot'].includes(transport))state='current';
 return {state,lastReceived};
}
class PublicMarketFeed{
 constructor(onQuote,onState,options={}){
  this.onQuote=onQuote;this.onState=onState;this.WebSocket=options.WebSocket||root.WebSocket;this.fetch=options.fetch||root.fetch.bind(root);this.now=options.now||Date.now;this.running=false;this.epoch=0;this.lastStream=0;this.lastPoll=0;this.latest={};this.retryDelay=5000;this.state=null;
  this.onCandles=options.onCandles;this.candles=new Map();
 }
 start(){
  if(this.running)return;
  this.running=true;this.epoch++;this.startedAt=this.now();this.lastPoll=-Infinity;this.retryDelay=5000;
  this.lastCandleStream=null;this.lastCandlePoll=-Infinity;
  this.setState('connecting');this.connect();this.poll();this.pollCandles();
  this.monitor=setInterval(()=>{
   if(!this.running)return;
   const now=this.now();
   if(this.socket&&now-(this.lastStream??this.connectedAt)>QUOTE_MAX_AGE){this.disconnect();this.scheduleReconnect();}
   if(now-(this.lastStream??-Infinity)>10000&&now-this.lastPoll>=5000)this.poll();
   if(now-(this.lastCandleStream??-Infinity)>15000&&now-this.lastCandlePoll>=15000)this.pollCandles();
   // Keep notifying while state is unchanged so age is also evaluated per symbol.
   this.setState(this.transportState(),true);
  },2000);
 }
 setState(state,force=false){
  if(this.state===state&&!force)return;
  this.state=state;this.onState(state);
 }
 publishQuote(quote){
  quote.movement=priceMovement(quote,this.latest[quote.symbol]);
  this.latest[quote.symbol]=quote;
  this.onQuote(quote);
 }
 transportState(){
  const now=this.now();
  if(this.socket&&this.lastStream!=null&&now-this.lastStream<10000)return 'stream';
  const recent=Object.values(this.latest).filter(quote=>now-quote.receivedAt<QUOTE_MAX_AGE);
  if(recent.some(quote=>quote.transport==='snapshot'&&quote.receivedAt>=this.startedAt))return 'snapshot';
  if(recent.length||now-this.startedAt<QUOTE_MAX_AGE)return this.retry||recent.length?'reconnecting':'connecting';
  return 'stale';
 }
 stop(){this.running=false;this.epoch++;clearInterval(this.monitor);clearTimeout(this.retry);this.retry=null;this.pending?.abort();this.pending=null;this.pendingCandles?.abort();this.pendingCandles=null;this.disconnect();}
 disconnect(){const ws=this.socket;this.socket=null;if(ws){ws.onopen=ws.onmessage=ws.onclose=ws.onerror=null;ws.close();}clearInterval(this.ping);}
 scheduleReconnect(){if(!this.running||this.retry)return;this.retry=setTimeout(()=>{this.retry=null;this.connect();},this.retryDelay);this.retryDelay=Math.min(30000,this.retryDelay*2);this.setState(this.transportState());}
 connect(){if(!this.running||this.socket)return;const epoch=this.epoch;this.connectedAt=this.now();this.lastStream=null;let ws;try{ws=new this.WebSocket('wss://api.hyperliquid.xyz/ws');}catch{this.scheduleReconnect();return;}this.socket=ws;
  ws.onopen=()=>{
   if(!this.running||epoch!==this.epoch||ws!==this.socket)return;
   for(const coin of SYMBOLS)ws.send(JSON.stringify({method:'subscribe',subscription:{type:'activeAssetCtx',coin}}));
   if(this.onCandles)ws.send(JSON.stringify({method:'subscribe',subscription:{type:'candle',coin:'BTC',interval:'15m'}}));
   this.ping=setInterval(()=>{if(ws===this.socket&&ws.readyState===1)ws.send(JSON.stringify({method:'ping'}));},20000);
  };
  ws.onmessage=event=>{
   if(!this.running||epoch!==this.epoch||ws!==this.socket)return;
   try{
    const frame=JSON.parse(event.data);
    if(frame.channel==='candle'&&this.onCandles){
     if(this.publishCandles(Array.isArray(frame.data)?frame.data:[frame.data],'stream'))this.lastCandleStream=this.now();
     return;
    }
    if(frame.channel!=='activeAssetCtx')return;
    const quote=parseContext(frame.data?.coin,frame.data?.ctx,this.now(),'stream');
    if(!quote)return;
    this.lastStream=quote.receivedAt;this.retryDelay=5000;this.publishQuote(quote);this.setState('stream');
   }catch{/* Ignore malformed upstream frames, never fabricate a quote. */}
  };
  ws.onclose=()=>{if(ws!==this.socket)return;this.disconnect();this.scheduleReconnect();};ws.onerror=()=>{if(ws!==this.socket)return;this.disconnect();this.scheduleReconnect();};
 }
 async poll(){if(!this.running||this.pending)return;const epoch=this.epoch,started=this.now();this.lastPoll=started;const controller=new AbortController();this.pending=controller;const timeout=setTimeout(()=>controller.abort(),7000);
  try{const response=await this.fetch('https://api.hyperliquid.xyz/info',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({type:'metaAndAssetCtxs'}),credentials:'omit',signal:controller.signal});if(!response.ok)throw Error('Quote source unavailable');const payload=await response.json();if(!this.running||epoch!==this.epoch||!Array.isArray(payload)||!Array.isArray(payload[0]?.universe)||!Array.isArray(payload[1]))return;
   const receivedAt=this.now();payload[0].universe.forEach((asset,index)=>{const quote=parseContext(asset.name,payload[1][index],receivedAt,'snapshot');if(!quote||(this.latest[quote.symbol]?.receivedAt??0)>=started)return;this.publishQuote(quote);});
   this.setState(this.transportState());
  }catch{if(this.running&&epoch===this.epoch)this.setState(this.transportState());}
  finally{clearTimeout(timeout);if(this.pending===controller)this.pending=null;}
 }
 publishCandles(values,transport,started){
  const receivedAt=this.now();
  const latestOpen=Math.floor(receivedAt/CANDLE_INTERVAL)*CANDLE_INTERVAL;
  let accepted=false;
  for(const value of values){
   const candle=parseCandle(value);
   if(!candle||candle.time>latestOpen||candle.time<latestOpen-CANDLE_LIMIT*CANDLE_INTERVAL)continue;
   const previous=this.candles.get(candle.time);
   if(transport==='snapshot'&&previous?.transport==='stream'&&previous.receivedAt>=started)continue;
   this.candles.set(candle.time,{...candle,receivedAt,transport});
   accepted=true;
  }
  if(!accepted)return false;
  const candles=[...this.candles.values()].sort((a,b)=>a.time-b.time).slice(-CANDLE_LIMIT);
  this.candles=new Map(candles.map(candle=>[candle.time,candle]));
  const latest=candles.at(-1);
  this.onCandles(candles,latest);
  return true;
 }
 async pollCandles(){
  if(!this.onCandles||!this.running||this.pendingCandles)return;
  const epoch=this.epoch,started=this.now();
  this.lastCandlePoll=started;
  const controller=new AbortController();
  this.pendingCandles=controller;
  const timeout=setTimeout(()=>controller.abort(),7000);
  const from=Math.floor(started/CANDLE_INTERVAL)*CANDLE_INTERVAL-(CANDLE_LIMIT-1)*CANDLE_INTERVAL;
  try{
   const response=await this.fetch('https://api.hyperliquid.xyz/info',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({type:'candleSnapshot',req:{coin:'BTC',interval:'15m',startTime:from,endTime:started}}),
    credentials:'omit',signal:controller.signal});
   if(!response.ok)return;
   const values=await response.json();
   if(this.running&&epoch===this.epoch&&Array.isArray(values))this.publishCandles(values,'snapshot',started);
  }catch{/* Keep the last confirmed candles visible until the feed recovers. */}
  finally{clearTimeout(timeout);if(this.pendingCandles===controller)this.pendingCandles=null;}
 }
}
root.NoscePublicMarket={PublicMarketFeed,parseContext,parseCandle,quoteHealth};
if(typeof module!=='undefined')module.exports=root.NoscePublicMarket;
})(globalThis);
