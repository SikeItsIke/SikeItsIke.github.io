/* Stands in for the phone when Waymark runs in a browser: location, compass, voice, address lookup and sharing.
   It has the same functions as Bridge in MainActivity.java. Saving maps for use without internet needs the Android app. */
(()=>{
const tell=(fn,...a)=>{try{window[fn]&&window[fn](...a)}catch(e){console.warn('waymark',fn,e)}};
const answer=(id,v)=>tell('packAnswer',id,v);
const note=t=>{try{toast(t)}catch{}};

// ---------- location
let watch=null,last=null;
function fix(p){
  const c=p.coords,t=p.timestamp;
  // A rough fix must not pull the dot away from a fresh good one.
  if(last&&t-last.t<8000&&c.accuracy>last.acc*2+25)return;
  last={t,acc:c.accuracy,lat:c.latitude,lng:c.longitude};
  tell('liveFix',[c.longitude,c.latitude,c.accuracy,t,c.heading==null||isNaN(c.heading)?-1:c.heading,c.speed||0]);
}
function locate(){
  if(!navigator.geolocation){tell('fromApp','denied');return}
  if(watch!=null)navigator.geolocation.clearWatch(watch);
  watch=navigator.geolocation.watchPosition(fix,e=>{if(e.code===1||!last&&e.code===2)tell('fromApp',e.code===1?'denied':'off')},{enableHighAccuracy:true,maximumAge:1000,timeout:30000});
}

// ---------- compass
let sent=0,shown=null;
function turned(h){
  h=((h+(screen.orientation?.angle||0))%360+360)%360;const now=Date.now();
  if(now-sent<80||shown!=null&&Math.abs((h-shown+540)%360-180)<1.5)return;
  sent=now;shown=h;tell('compass',Math.round(h*10)/10);
}
const onTurn=e=>{if(e.webkitCompassHeading!=null)turned(e.webkitCompassHeading);else if(e.absolute&&e.alpha!=null)turned(360-e.alpha)};
function compass(){addEventListener('ondeviceorientationabsolute'in window?'deviceorientationabsolute':'deviceorientation',onTurn)}
// iPhones only give the compass after being asked from a tap.
const askTurn=window.DeviceOrientationEvent&&DeviceOrientationEvent.requestPermission;
if(askTurn)document.addEventListener('click',e=>{if(e.target.closest?.('.fab'))DeviceOrientationEvent.requestPermission().then(r=>{if(r==='granted')compass()}).catch(()=>{})});

// ---------- voice
const tts=window.speechSynthesis;let best=null;
function pickVoice(){const l=tts.getVoices().filter(v=>/^en[-_]US/i.test(v.lang));best=l.find(v=>/natural|neural|enhanced|premium/i.test(v.name))||l.find(v=>/^Google US/i.test(v.name))||l.find(v=>v.default)||l[0]||null}
if(tts){pickVoice();tts.addEventListener?.('voiceschanged',pickVoice)}

// ---------- screen stays on while driving
let lock=null,awake=false;
const hold=async()=>{try{if(awake&&!document.hidden)lock=await navigator.wakeLock.request('screen')}catch{}};
document.addEventListener('visibilitychange',hold);

// ---------- addresses
const json=async(u,ms=8000)=>{const c=new AbortController,t=setTimeout(()=>c.abort(),ms);try{const r=await fetch(u,{signal:c.signal});if(!r.ok)throw Error(r.status);return await r.json()}finally{clearTimeout(t)}};
/** The US Census Bureau's address finder. It only answers to a script tag, not to fetch. */
let n=0;
function census(q){return new Promise(ok=>{
  const cb='wmCensus'+ ++n,s=document.createElement('script'),end=v=>{clearTimeout(t);s.remove();window[cb]=()=>{};ok(v)},t=setTimeout(()=>end([]),8500);
  window[cb]=j=>end(j?.result?.addressMatches||[]);s.onerror=()=>end([]);
  s.src='https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?benchmark=Public_AR_Current&format=jsonp&callback='+cb+'&address='+encodeURIComponent(q);
  document.head.append(s)})}
const UP=new Set('N S E W NE NW SE SW US'.split(' '));
const title=s=>s.split(' ').map(w=>UP.has(w)?w:/^\d+(ST|ND|RD|TH)$/.test(w)?w.toLowerCase():w.replace(/^(MC)?([A-Z])(.*)$/,(m,c,a,b)=>(c?'Mc':'')+a+b.toLowerCase())).join(' ');
const reverse=(lat,lng)=>json(`https://photon.komoot.io/reverse?lat=${lat.toFixed(5)}&lon=${lng.toFixed(5)}&limit=1&lang=en`).then(j=>j.features[0]?.properties||null);
/** Towns from a second service, for when the usual place search doesn't answer. */
async function spare(q){
  const[name,...rest]=q.split(','),want=rest.join(' ').trim().toLowerCase(),j=await json('https://geocoding-api.open-meteo.com/v1/search?count=20&language=en&countryCode=US&name='+encodeURIComponent(name.trim()));
  const st=s=>STATES.find(x=>x.name===s)?.id;
  return(j.results||[]).filter(r=>!want||r.admin1?.toLowerCase().startsWith(want)||st(r.admin1)===want).slice(0,8).map(r=>({n:r.name,a:[r.admin2&&r.admin2!==r.name?r.admin2:'',r.admin1].filter(Boolean).join(', '),p:[r.longitude,r.latitude],k:'town'}));
}
/** "York, Pennsylvania" for where the person or the map is, so a street typed without a town is looked for there. */
const towns=new Map;
function town(){
  let p=last&&[last.lat,last.lng];if(!p)try{const c=map.getCenter();if(map.getZoom()<8)return Promise.resolve('');p=[c.lat,c.lng]}catch{return Promise.resolve('')}
  const k=p.map(v=>v.toFixed(2)).join();
  if(!towns.has(k))towns.set(k,reverse(...p).then(r=>r&&r.state?[r.city||r.county||r.name,r.state].filter(Boolean).join(', '):'').catch(()=>{towns.delete(k);return''}));
  return towns.get(k);
}

window.App={
  ready(){locate();if(!askTurn)compass();
    try{const first=photon;photon=(q,...a)=>first(q,...a).catch(()=>spare(q))}catch{}
    // Downloading maps is the one thing a browser can't do, so that page says where it works.
    try{downTab=()=>[h('h1',{},'Downloads'),h('div',{className:'body'},h('div',{className:'wrap sub'},'Saving maps to use with no internet works in the Waymark app for Android.'),h('div',{className:'row wrap'},h('button',{className:'btn main wide',on:()=>{location.href='../#waymark'}},ic('down'),'Get the Android app')))]}catch{}},
  mine:()=>'[]',
  packs:()=>'{"items":[],"smart":[],"used":0,"free":0}',
  index(id){setTimeout(answer,0,id,null)},weigh(id){setTimeout(answer,0,id,-1)},route(id){setTimeout(answer,0,id,null)},
  getPack(){note('Saving maps works in the Android app')},resumePack(){},removePack(){},
  sql:()=>'[]',
  say(t){if(!tts)return;tts.cancel();const u=new SpeechSynthesisUtterance(t);u.lang='en-US';if(best)u.voice=best;tts.speak(u)},
  prepare(){},voice(){},naturalPossible:()=>false,hush(){tts&&tts.cancel()},
  keepAwake(on){awake=on;if(on)hold();else{lock?.release?.().catch(()=>{});lock=null}},
  async geocode(id,text,near){
    try{
      if(!/^\s*\d+\w?\s+\S{2,}/.test(text))return answer(id,[]);
      const q=near&&!/\b\d{5}\b/.test(text)?text+', '+await town():text,m=await census(q);
      answer(id,m.slice(0,5).map(x=>{const[st,city,state,zip]=x.matchedAddress.split(', ');return{n:title(st),a:title(city)+', '+state+' '+(zip||''),p:[x.coordinates.x,x.coordinates.y],x:true}}));
    }catch{answer(id,[])}
  },
  async reverse(id,lat,lng){
    try{const r=await reverse(lat,lng),st=r&&[r.housenumber,r.street].filter(Boolean).join(' ')||r?.name;
      answer(id,st&&['US','PR','VI'].includes(r.countrycode)?[{n:st,a:[r.city||r.county,[r.state,r.postcode].filter(Boolean).join(' ')].filter(Boolean).join(', '),p:[lng,lat],x:!!r.housenumber}]:[])}
    catch{answer(id,[])}
  },
  async share(t){try{if(navigator.share)await navigator.share({text:t});else{await navigator.clipboard.writeText(t);note('Copied. Paste it anywhere.')}}catch(e){if(e?.name!=='AbortError')note("Couldn't share that")}},
  checkUpdate(){tell('updState','newest')},install(){},version:()=>'online',
  fixLocation(){locate();note('Allow location for this page in your browser')}
};

// The app answers a missing letter file with an empty one. A browser gets "not found", which would hide every name on that map square.
const f=window.fetch;
window.fetch=(u,o)=>{const s=typeof u==='string'?u:u.url;return f(u,o).then(r=>r.status===404&&/\/fonts\/.+\.pbf$/.test(s)?new Response(new ArrayBuffer(0)):r)};
})();
