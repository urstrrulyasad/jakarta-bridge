import assert from 'node:assert/strict';
import test from 'node:test';
import {parsePlan,maxPlanBytes} from '../src/plan.ts';

const item = {index:1,action:'MIGRATE',classes:2,changedClasses:1,inputSha256:'a'.repeat(64),
  mappings:['private'],blockers:[]};
const plan = {schemaVersion:1,command:'plan',needsReview:false,artifacts:[item],duplicateClasses:[]};
const read = value => parsePlan(new TextEncoder().encode(JSON.stringify(value)).buffer);

test('preview only retains decisions and counts',()=>{
  const result=read({...plan,needsReview:true,artifacts:[item,
    {...item,index:2,action:'REVIEW',blockers:['private']},
    {...item,index:3,action:'NO_MAPPING',mappings:[],changedClasses:0}],
    duplicateClasses:[{entry:'private.class',inputs:[1,2]}]});
  assert.deepEqual(result.rows.map(r=>[r.action,r.duplicates]),[['MIGRATE',1],['REVIEW',1],['NO_MAPPING',0]]);
  assert.ok(!JSON.stringify(result).includes('private'));
});

test('reject malformed, oversized or contradictory plans',()=>{
  for(const bad of [{schemaVersion:2},{command:'scan'},{path:'secret'},{artifacts:[]},
    {artifacts:Array.from({length:257},(_,i)=>({...item,index:i+1}))},{needsReview:true},
    ...[{index:0},{changedClasses:3},{classes:-1},{inputSha256:'bad'},{action:'REVIEW'},
      {blockers:['blocked']},{mappings:[{}]}].map(change=>({artifacts:[{...item,...change}]})),
    ...[[1],[1,1],[1,3],[2,1]].map(inputs=>({needsReview:true,artifacts:[item,{...item,index:2}],
      duplicateClasses:[{entry:'a.class',inputs}]}))]) {
    assert.throws(()=>read({...plan,...bad}));
  }
  assert.throws(()=>parsePlan(new ArrayBuffer(maxPlanBytes+1)));
  assert.throws(()=>parsePlan(new Uint8Array([255]).buffer));
});
