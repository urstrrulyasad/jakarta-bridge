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
