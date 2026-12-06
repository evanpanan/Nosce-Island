const {test}=require('node:test');const assert=require('node:assert/strict');
const {PublicMarketFeed,parseContext,quoteHealth}=require('../../Server/nosce/public/market-feed.js');
test('public quote decoder accepts only valid, supported mark prices',()=>{
 assert.equal(parseContext('BTC',{markPx:'80195',prevDayPx:'80000'},123,'stream').price,80195);
 assert.equal(parseContext('BTC',{markPx:'80195',prevDayPx:'80000'},123,'stream').receivedAt,123);
 for(const price of ['NaN','Infinity','',0,-1,{},null])assert.equal(parseContext('BTC',{markPx:price},123,'stream'),null);
 assert.equal(parseContext('not-supported',{markPx:'4'},123,'stream'),null);
 assert.equal(parseContext('SOL',{markPx:'93',prevDayPx:'0'},123,'stream').change,null);
});
test('late HTTP response cannot replace newer streaming data; stop fences callbacks',async()=>{
 let complete;const quotes=[];let clock=100;class WS{constructor(){WS.last=this;}send(){}close(){}}
 const feed=new PublicMarketFeed(q=>quotes.push(q),()=>{},{WebSocket:WS,now:()=>clock,fetch:()=>new Promise(resolve=>complete=resolve)});
 feed.start();const ws=WS.last;ws.onopen();clock=200;
 ws.onmessage({data:JSON.stringify({channel:'activeAssetCtx',data:{coin:'BTC',ctx:{markPx:'90000',prevDayPx:'80000'}}})});
 complete({ok:true,json:async()=>[{universe:[{name:'BTC'}]},[{markPx:'70000',prevDayPx:'80000'}]]});
 await new Promise(resolve=>setImmediate(resolve));assert.equal(quotes.length,1);assert.equal(quotes[0].price,90000);
 const oldCallback=ws.onmessage;feed.stop();clock=300;oldCallback({data:JSON.stringify({channel:'activeAssetCtx',data:{coin:'BTC',ctx:{markPx:'60000'}}})});assert.equal(quotes.length,1);
});
test('public HTTP fallback decodes the same real mark price and change',async()=>{
 const quotes=[];class WS{send(){}close(){}}
 const feed=new PublicMarketFeed(q=>quotes.push(q),()=>{},{WebSocket:WS,now:()=>500,fetch:async()=>({ok:true,json:async()=>[{universe:[{name:'BTC'},{name:'ETH'},{name:'UNSUPPORTED'}]},[{markPx:'88000',prevDayPx:'80000'},{markPx:'2000',prevDayPx:'2500'},{markPx:'123'}]]})});
 feed.start();await new Promise(resolve=>setImmediate(resolve));feed.stop();assert.deepEqual(quotes.map(q=>q.symbol),['BTC','ETH']);assert(Math.abs(quotes[0].change-10)<1e-8);assert(Math.abs(quotes[1].change+20)<1e-8);assert.equal(quotes[0].transport,'snapshot');
});
test('latest movement is independent of 24h change and survives identical ticks',()=>{
 const quotes=[];
 let clock=100;
 class WS{constructor(){WS.last=this;}send(){}close(){}}
 const feed=new PublicMarketFeed(q=>quotes.push(q),()=>{},{WebSocket:WS,now:()=>clock,fetch:async()=>({ok:false})});
 feed.start();
 try{
  function tick(symbol,price,prevDayPx){
   clock++;
   WS.last.onmessage({data:JSON.stringify({channel:'activeAssetCtx',data:{coin:symbol,ctx:{markPx:price,prevDayPx}}})});
   return quotes.at(-1);
  }
  assert.equal(tick('BTC',100,80).movement,null);
  let quote=tick('BTC',99,80);
  assert.equal(quote.movement,-1);
  assert(quote.change>0);
  assert.equal(tick('ETH',120,130).movement,null);
  assert.equal(tick('BTC',99,80).movement,-1);
  quote=tick('BTC',101,110);
  assert.equal(quote.movement,2);
  assert(quote.change<0);
  clock+=15000;
  assert.equal(tick('BTC',100,110).movement,null);
 }finally{feed.stop();}
});
test('quote health retains the last successful time through reconnect and expiry',()=>{
 const quote={receivedAt:1000};
 assert.deepEqual(quoteHealth([undefined],2000,'connecting'),{state:'connecting',lastReceived:null});
 assert.deepEqual(quoteHealth([quote],2000,'stream'),{state:'current',lastReceived:1000});
 assert.deepEqual(quoteHealth([quote],2000,'reconnecting'),{state:'reconnecting',lastReceived:1000});
 assert.deepEqual(quoteHealth([quote],16000,'reconnecting'),{state:'outdated',lastReceived:1000});
 assert.deepEqual(quoteHealth([quote,undefined],2000,'snapshot'),{state:'outdated',lastReceived:1000});
});
test('stream disconnect is reported immediately and a successful snapshot recovers it',async()=>{
 const states=[];
 let clock=100,complete;
 class WS{constructor(){WS.last=this;}send(){}close(){}}
 const feed=new PublicMarketFeed(()=>{},state=>states.push(state),{WebSocket:WS,now:()=>clock,fetch:()=>new Promise(resolve=>complete=resolve)});
 feed.start();
 try{
  const ws=WS.last;
  ws.onmessage({data:JSON.stringify({channel:'activeAssetCtx',data:{coin:'BTC',ctx:{markPx:'90000'}}})});
  assert.equal(states.at(-1),'stream');
  ws.onclose();
  assert.equal(states.at(-1),'reconnecting');
  complete({ok:true,json:async()=>[{universe:[]},[]]});
  await new Promise(resolve=>setImmediate(resolve));
  clock=200;
  const fallback=feed.poll();
  complete({ok:true,json:async()=>[{universe:[{name:'BTC'}]},[{markPx:'90100'}]]});
  await fallback;
  assert.equal(states.at(-1),'snapshot');
 }finally{feed.stop();}
});
