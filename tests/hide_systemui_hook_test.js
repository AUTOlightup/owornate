'use strict';
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const path = require('node:path');
const id = 'dev.owornate.hide';
const requestKey = 'owornate_hide_clear_request.' + id;
const resultKey = 'owornate_hide_clear_result.' + id;
const publicKey = 'owornate_hide_public.' + id;
const source = fs.readFileSync(path.join(__dirname, '../plugins/hide/hooks/systemui.js'), 'utf8');
let checks = 0;
function eq(a,b,m) { assert.deepEqual(a,b,m); checks++; }
function fixture(initial) {
  const kv = new Map(Object.entries(initial || {})), calls = [], queue = [];
  let observer, fail = false, absent = false;
  const remaining = [{id:1}, {id:2}];
  const resolver = {registerContentObserver:{overload:()=>({call:(_r,_u,_d,o)=>{observer=o;}})}};
  const settings = {
    getString:{overload:()=>({call:(_s,_r,k)=>kv.get(k) || null})},
    putString:{overload:()=>({call:(_s,_r,k,v)=>{kv.set(k,v);return true;}})}, getUriFor:k=>k
  };
  const manager = {r(){calls.push('bulk');if(fail)throw Error('injected');},f:()=>remaining,
    a:{overload:()=>({call:(_m,r)=>calls.push('remove '+r.id)})}};
  const classes = {
    'android.provider.Settings$System':settings,
    'com.heytap.wearable.systemui.notification.service.NotificationCollectorService':{
      a:()=>absent?null:{cancelAllNotifications(){calls.push('android');}}},
    'b.e.a.p.h.o.d':{y:()=>manager},'b.e.a.p.h.t.b':{},
    'java.util.ArrayList':{$new:()=>{let list=[];return {addAll:a=>{list=a.slice();},size:()=>list.length,get:i=>list[i]};}},
    'android.database.ContentObserver':{},'android.os.Handler':{$new:()=>({})},'android.os.Looper':{getMainLooper:()=>({})}
  };
  const Java = {use:n=>{assert.ok(classes[n], n);return classes[n];},cast:x=>x,retain:x=>x,
    scheduleOnMainThread:fn=>queue.push(fn),registerClass:s=>({$new:()=>({onChange:s.methods.onChange.implementation})})};
  vm.runInNewContext('(function(plugin){'+source+'})',{Java})({id,context:{getContentResolver:()=>resolver},report:e=>calls.push('error '+e)});
  return {kv,calls,fail:()=>{fail=true;},absent:()=>{absent=true;},flush(){while(queue.length)queue.shift()();},
    send(value){kv.set(requestKey,JSON.stringify(value));observer.onChange(false);},
    state(state){kv.set(publicKey,JSON.stringify({version:1,publisher:id,state}));},
    result:()=>JSON.parse(kv.get(resultKey)||'null')};
}
const request = token => ({version:1,publisher:id,token});
{
  const f=fixture({[requestKey]:JSON.stringify(request('1-2-3'))});
  f.state('hidden');f.flush();eq(f.calls,[],'startup does not replay');
  f.send(request('2-2-3'));f.flush();
  eq(f.calls,['bulk','android','remove 1','remove 2'],'OEM history, Android and ongoing presentations clear');
  eq(f.result().ok,true,'receipt success');
  f.send(request('2-2-3'));f.flush();eq(f.calls.length,4,'duplicate event does not clear again');
  f.state('shown');f.send(request('3-2-3'));f.flush();eq(f.calls.length,4,'shown never clears');eq(f.result().ok,false,'shown receipt');
  f.state('hidden');f.send({version:2,publisher:id,token:'4-2-3'});f.flush();eq(f.calls.length,4,'unknown version ignored');
  f.send({version:1,publisher:'other.plugin',token:'4-2-3'});f.flush();eq(f.calls.length,4,'other publisher ignored');
  f.send(request('4-2-3'));f.state('unavailable');f.flush();eq(f.calls.length,4,'withdrawal before execution cancels');
}
{
  const f=fixture();f.state('hidden');f.fail();f.send(request('1-2-3'));f.flush();
  eq(f.result().ok,false,'failure receipt');eq(f.result().error.includes('injected'),true,'failure detail');
  f.send(request('1-2-3'));f.flush();eq(f.calls.length,1,'no automatic retry after partial failure');
  const g=fixture();g.state('hidden');g.absent();g.send(request('1-2-3'));g.flush();
  eq(g.calls,[],'missing collector checked before destructive work');eq(g.result().ok,false,'missing collector failure');
}
for(const name of ['plugin.json','control.sh','hooks/launcher.js','hooks/settings.js','hooks/systemui.js','page/app.js','page/index.html']) {
  const text=fs.readFileSync(path.join(__dirname,'../plugins/hide',name),'utf8');
  eq(/QQ|qqlite|PowerGuard|com\.tencent/i.test(text),false,'generic package: '+name);
}
console.log('hide_systemui_hook_test: OK ('+checks+' checks)');
