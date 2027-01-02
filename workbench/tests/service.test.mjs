import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { createWorkbench } from '../server/main.mjs';
import { openHistory } from '../server/store.mjs';

async function start(t,scan) {
  const {server,tokens}=createWorkbench({scan,available:async()=>false});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>server.close());
  const origin='http://127.0.0.1:'+server.address().port;
  const call=(path,headers={},method='GET',body)=>fetch(origin+'/api/v1/'+path,{method,body,headers:{origin,...headers}});
  async function login(role) {
    const res=await call('session',{'content-type':'application/json'},'POST',JSON.stringify({token:tokens[role]}));
    const cookie=res.headers.get('set-cookie');
    assert.match(cookie,/HttpOnly; SameSite=Strict/);
    const session=await res.json();
    assert.equal(session.role,role);
    return {cookie:cookie.split(';')[0],'x-csrf-token':session.csrf,'content-type':'application/octet-stream'};
  }
  return {call,login,origin};
}
test('reject anonymous, mismatched origin, reader writes, missing CSRF and signed-out sessions',async t=>{
  const {call,login}=await start(t);
  assert.equal((await call('jobs')).status,401);
  assert.equal((await call('health',{origin:'http://localhost:3000'})).status,403);
  const reader=await login('reader'), operator=await login('operator');
  const upload=h=>call('jobs?name=pom.xml',h,'POST','<project/>');
  assert.equal((await upload(reader)).status,403);
  assert.equal((await upload({cookie:operator.cookie})).status,403);
  assert.equal((await upload({...operator,'x-csrf-token':reader['x-csrf-token']})).status,403);
  assert.equal((await call('session',operator,'DELETE')).status,204);
  assert.equal((await upload(operator)).status,401);
});
test('bound the input and use only a display name',async t=>{
  const {call,login}=await start(t);
  const h=await login('operator');
  assert.equal((await call('jobs?name=..%2Fx.jar',h,'POST','test')).status,400);
  assert.equal((await call('jobs?name=pom.xml',h,'POST',Buffer.alloc(262145))).status,413);
  assert.deepEqual((await (await call('jobs',h)).json()).jobs,[]);
});
test('running job is delivered via SSE and terminal failures never include raw exception text',async t=>{
  let release;
  const {call,login}=await start(t,()=>new Promise((_,reject)=>{release=()=>reject(Error('private information'));}));
  const h=await login('operator');
  const job=await (await call('jobs?name=a.jar',h,'POST','fixture')).json();
  const path='jobs/'+job.id;
  const stream=await call(path+'/events',h);
  assert.equal((await call(path+'/export/json',h)).status,409);
  release();
  const data=await stream.text();
  assert.match(data,/"running"/);
  assert.match(data,/"failed"/);
  assert.doesNotMatch(data,/private information/);
  assert.equal((await (await call(path,h)).json()).error,'inspection-failed');
});
test('restart marks unfinished scans interrupted and corrupted history fails closed',t=>{
  const dir=mkdtempSync(join(tmpdir(),'bridge-history-'));
  t.after(()=>rmSync(dir,{recursive:true,force:true}));
  const file=join(dir,'test.sqlite');
  const history=openHistory(file);
  history.append({id:'a',status:'running'});
  history.close();
  const restored=openHistory(file);
  assert.equal(restored.get('a').error,'interrupted');
  restored.close();
  const raw=new DatabaseSync(file);
  raw.exec("UPDATE events SET payload='{}' WHERE seq=1");
  raw.close();
  assert.throws(()=>openHistory(file),/integrity/);
});
test('baseline requires a session and excludes private filesystem locations',async t=>{
  const {call,login}=await start(t);
  assert.equal((await call('baseline')).status,401);
  const result=await (await call('baseline',await login('reader'))).json();
  assert.equal(result.verified,true);
  assert.equal(result.artifacts.length,8);
  assert.equal(JSON.stringify(result).includes(process.cwd()),false);
});
