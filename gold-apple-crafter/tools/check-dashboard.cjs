const fs=require('fs'),vm=require('vm'),assert=require('assert');
const file=require('path').join(__dirname,'../src/main/resources/assets/goldcrafter/web/index.html');
const html=fs.readFileSync(file,'utf8');
const script=html.match(/<script>([\s\S]*?)<\/script>/)[1];
new vm.Script(script);
class Element{
 constructor(){this.value='';this.children=[];this.dataset={};this.style={};this.classList={add(){},remove(){},toggle(){}};this.hidden=false;this.textContent='';}
 set id(v){els.set(v,this)} appendChild(e){this.children.push(e);return e}setAttribute(){}addEventListener(){}getBoundingClientRect(){return {left:0,top:0,width:100,height:100}}remove(){}
}
const els=new Map();const get=id=>{if(!els.has(id))els.set(id,new Element());return els.get(id)};
let response, calls=[];
const context=vm.createContext({console,URLSearchParams,AbortSignal,URL,Date,Math,Set,Promise,Error,document:{hidden:false,getElementById:get,querySelectorAll:()=>[],createElement:()=>new Element(),activeElement:null},location:{search:'',hostname:'localhost'},localStorage:{getItem:()=>'',setItem(){}},addEventListener(){},setInterval(){},setTimeout(){},clearTimeout(){},fetch:async(path,opts)=>{calls.push([path,opts]);return response}});
// Do not start live polling; exercise functions against controlled responses.
vm.runInContext(script.slice(0,script.indexOf("setTap('left');refresh().then(loadHistory);")),context);
const run=code=>vm.runInContext(code,context);
(async()=>{
 await run("build({maxGoldPrice:'50K'});$('f_maxGoldPrice').value='55K';$('f_maxGoldPrice').oninput();build({maxGoldPrice:'40K'});");
 assert.equal(get('f_maxGoldPrice').value,'55K');
 response={ok:false,status:503,json:async()=>({message:'Server unavailable'})};
 await run('saveFields()');assert.equal(run('dirty.size'),1);assert.equal(get('f_maxGoldPrice').value,'55K');assert.equal(get('saveSettings').disabled,false);
 assert.deepEqual([...new URLSearchParams(calls.find(x=>x[0]==='/api/action')[1].body).keys()],['name','maxGoldPrice']);
 calls=[];get('cmd').value='/bal';await run('sendCmd()');assert.equal(get('cmd').value,'/bal');
 response={ok:true,json:async()=>({message:'Saved.'})};await run('saveFields()');assert.equal(run('dirty.size'),0);
 await new Promise(r=>setImmediate(r));response={ok:false,status:401,json:async()=>({})};await run('refresh()');assert.match(get('connectionText').textContent,/Token expired/);assert.equal(run('refreshing'),false);
 calls=[];await run("clickAt({clientX:5,clientY:5},'left')");assert.equal(calls.length,0);
 calls=[];let release;context.fetch=()=>{calls.push(1);return new Promise(r=>release=r)};
 const p=run('refresh()');await run('refresh()');assert.equal(calls.length,1);release({ok:false,status:503,json:async()=>({})});await p;
 assert.match(html,/\[hidden\]\{display:none!important\}/);assert.match(html,/minmax\(min\(100%,330px\),1fr\)/);
 console.log('PASS: script syntax, unsaved edit preservation, failed save, partial save, failed command retention, successful save, auth errors, stale click guard, non-overlapping status requests, responsive CSS.');
})().catch(e=>{console.error(e);process.exitCode=1});


