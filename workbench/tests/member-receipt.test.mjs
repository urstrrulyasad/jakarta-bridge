import test from 'node:test';
import assert from 'node:assert/strict';
import {parseMemberReceipt} from '../src/memberReceipt.ts';

const pass={schemaVersion:1,command:'verify-members',selectedMemberCheckPassed:true,
  selectedReferences:1,unselectedReferences:2,
  scope:'direct public declarations on explicitly supplied non-platform, non-Jakarta owners',missing:[]};
const noMatch='No selected companion member references inspected; companion compatibility unknown';
const unknown={...pass,selectedReferences:0,selectedMemberCheckPassed:false,missing:[noMatch]};
const raw=text=>parseMemberReceipt(new TextEncoder().encode(text).buffer);
const read=data=>raw(JSON.stringify(data));

test('selected pass retains counts, not a whole-classpath verdict',()=>{
  assert.deepEqual(read(pass),{passed:true,selected:1,outside:2,missing:{count:0,visible:[]}});
  assert.equal(read(unknown).passed,false);
  assert.equal(read({...pass,unselectedReferences:49999}).outside,49999);
});

test('rejects ambiguous, inconsistent and wrong-scope verdicts',()=>{
  for (const patch of [{schemaVersion:2},{command:'verify'},{scope:'all'},{input:'private.jar'},
      {selectedReferences:'1'},{selectedReferences:0},{selectedReferences:1.1},
      {unselectedReferences:-1},{unselectedReferences:50000},{selectedMemberCheckPassed:1},
      {selectedMemberCheckPassed:false},{missing:['failed']},{missing:undefined},
      {missing:[noMatch],selectedMemberCheckPassed:false}]) {
    assert.throws(()=>read({...pass,...patch}));
  }
  assert.throws(()=>read({...unknown,selectedMemberCheckPassed:true}));
  assert.throws(()=>read({...unknown,missing:['failure']}));
  assert.throws(()=>raw('{"selected\\u0052eferences":0,'+JSON.stringify(pass).slice(1)));
});

test('bounds, sorts and sanitizes the displayed subset',()=>{
  const fail={...pass,selectedMemberCheckPassed:false};
  for (const missing of [[null],[' '],['b','a'],['a','a'],['a'.repeat(4097)],Array.from({length:4097},(_,i)=>String(10000+i))]) {
    assert.throws(()=>read({...fail,missing}));
  }
  const rows=Array.from({length:101},(_,i)=>String(1000+i)+'\u202e\n');
  const {missing}=read({...fail,missing:rows});
  assert.equal(missing.count,101);
  assert.equal(missing.visible.length,100);
  assert.equal(missing.visible[0],'1000��');
  assert.throws(()=>parseMemberReceipt(Uint8Array.of(255).buffer));
  assert.throws(()=>raw(' '.repeat(2*1024*1024)+JSON.stringify(pass)));
});

test('migration publication receipt requires strict ordered digest evidence',()=>{
  const input='1'.repeat(64), dep1='2'.repeat(64), dep2='3'.repeat(64), output='4'.repeat(64);
  const m={...pass,command:'migrate-members',inputSha256:input,classpathSha256:[dep1,dep2]};
  assert.deepEqual(read({...m,outputSha256:output}).receipt,{input,classpath:[dep1,dep2],output});
  const failed={...m,selectedMemberCheckPassed:false,missing:['failure']};
  assert.equal(read(failed).receipt.output,null);
  assert.throws(()=>read(m));
  assert.throws(()=>read({...failed,outputSha256:output}));
  for(const bad of [{inputSha256:dep1},{classpathSha256:[]},{classpathSha256:[dep1,dep1]},
    {classpathSha256:[dep1,'x']},{classpathSha256:Array.from({length:257},(_,i)=>i.toString(16).padStart(64,'0'))},
    {outputSha256:null},{outputSha256:'a'.repeat(63)}]){
    assert.throws(()=>read({...m,outputSha256:output,...bad}));
  }
  assert.throws(()=>raw('{"outputSha256":"'+output+'",'+JSON.stringify({...m,outputSha256:output}).slice(1)));
});

test('targeted member receipt identifies one explicit supported runtime',()=>{
  const targeted={...pass,command:'verify-target-members'};
  assert.equal(read({...targeted,targetJava:17}).targetJava,17);
  assert.equal(read({...targeted,targetJava:21}).targetJava,21);
  assert.equal(read({...targeted,targetJava:21,selectedReferences:0,selectedMemberCheckPassed:false,missing:[noMatch]}).passed,false);
  for(const targetJava of [undefined,null,8,20,22,'17',17.1]) assert.throws(()=>read({...targeted,targetJava}));
  assert.throws(()=>read({...pass,targetJava:17}));
  assert.throws(()=>raw('{"targetJava":17,'+JSON.stringify({...targeted,targetJava:21}).slice(1)));
});

test('targeted migration requires both ordered archive digests and target Java',()=>{
  const input='a'.repeat(64), companion='b'.repeat(64), output='d'.repeat(64);
  const valid={...pass,command:'migrate-target-members',targetJava:17,inputSha256:input,
    classpathSha256:[companion],outputSha256:output};
  for(const targetJava of [17,21]) {
    const parsed=read({...valid,targetJava});
    assert.equal(parsed.targetJava,targetJava);
    assert.deepEqual(parsed.receipt,{input,classpath:[companion],output});
  }
  const rejected={...valid,selectedMemberCheckPassed:false,missing:['unresolved'],outputSha256:undefined};
  assert.equal(read(rejected).receipt.output,null);
  for(const bad of [{targetJava:undefined},{targetJava:'17'},{targetJava:8},
    {inputSha256:undefined},{classpathSha256:[]},{classpathSha256:[input]},
    {classpathSha256:[companion,companion]},{outputSha256:null},{outputSha256:undefined}]) {
    assert.throws(()=>read({...valid,...bad}));
  }
  assert.throws(()=>read({...rejected,outputSha256:output}));
  assert.throws(()=>read({...valid,command:'migrate-members'}));
  assert.throws(()=>read({...valid,command:'verify-target-members'}));
  assert.throws(()=>raw('{"target\\u004aava":21,'+JSON.stringify(valid).slice(1)));
});
