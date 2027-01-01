/* Opens an app's page in the browser. It gets the newest page the Android app would get, then
   runs it in place of this one. Nothing here is left behind as a global, so it can't clash with the app's own code.

   Settings are on the script tag:
     data-page     the app's page
     data-spare    a copy on this site, for when the newest can't be reached
     data-swap     words to change in the page, as [[from, to], ...]
     data-files    where files the page asks for are, if this site doesn't have them yet
     data-phone    a script that stands in for the phone: runs before the app's own code */
(()=>{
const {page,spare,files,phone,swap}=document.currentScript.dataset,$=i=>document.getElementById(i);
const whole=t=>/<\/html>\s*$/i.test(t.slice(-200));
const bar=p=>{$('bar').style.transform='scaleX('+Math.max(0,Math.min(1,p))+')'};
async function get(u,o,ms){
  const c=new AbortController,t=ms&&setTimeout(()=>c.abort(),ms);
  try{const r=await fetch(u,{...o,signal:c.signal});if(!r.ok)throw Error(r.status);return await r.text()}finally{clearTimeout(t)}
}
async function open(){
  $('bad').hidden=true;$('say').hidden=false;$('say').textContent='Loading';bar(.04);
  let t;
  try{
    try{t=await get(page,{cache:'no-cache'},spare?9000:0);if(!whole(t))throw 0}catch(e){if(!spare)throw e;t=await get(spare)}
  }catch{$('say').hidden=true;$('bad').hidden=false;return}
  bar(1);$('say').textContent='Starting';
  if(swap)for(const[a,b]of JSON.parse(swap))t=t.replaceAll(a,b);
  if(phone)t=t.replace('<script',()=>'<script src="'+phone+'"><\/script><script');
  if(files){const f=window.fetch;window.fetch=(u,o)=>f(u,o).then(r=>r.status===404&&typeof u==='string'&&!/^\w+:|^\//.test(u)?f(files+u,o):r)}
  // One frame first, so that "Starting" is on the screen while a big page is read.
  setTimeout(()=>{document.open();document.write(t);document.close()},60);
}
$('again').onclick=open;open();
})();
