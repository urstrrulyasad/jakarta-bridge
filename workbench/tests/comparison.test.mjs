import assert from 'node:assert/strict';
import test from 'node:test';
import {parseComparison,maxComparisonBytes,maxFindingLength,maxFindings,maxVisibleFindings} from '../src/comparison.ts';

const hash = ch=>ch.repeat(64);
const left={classpathSha256:[hash('b'),hash('c')],linkagePassed:false,missing:['Left callback','Shared class']};
const right={classpathSha256:[hash('c'),hash('d')],linkagePassed:false,missing:['Right method','Shared class']};
const report={schemaVersion:1,command:'compare-targets',inputSha256:hash('a'),linkagePassed:false,
  left,right,onlyLeft:['Left callback'],onlyRight:['Right method'],common:['Shared class']};
const read=value=>parseComparison(new TextEncoder().encode(JSON.stringify(value)).buffer);

test('reconciles independent targets, only-side and common findings',()=>{
  const view=read(report);
  assert.deepEqual(view.left,{passed:false,jars:2,missing:2});
  assert.deepEqual(view.right,{passed:false,jars:2,missing:2});
  assert.equal(view.sharedJars,1);
  assert.equal(view.passed,false);
  assert.deepEqual(view.onlyLeft,{count:1,visible:['Left callback']});
  assert.deepEqual(view.onlyRight,{count:1,visible:['Right method']});
  assert.deepEqual(view.common,{count:1,visible:['Shared class']});
  for (const ch of ['a','b','c','d']) assert.ok(!JSON.stringify(view).includes(hash(ch)));
});

test('both pass or one pass is never mistaken for aggregate success',()=>{
  const passed={...right,linkagePassed:true,missing:[]};
  const half=read({...report,right:passed,onlyLeft:left.missing,onlyRight:[],common:[]});
  assert.equal(half.passed,false);
  assert.equal(half.left.passed,false);
  assert.equal(half.right.passed,true);
  const both=read({...report,left:{...left,linkagePassed:true,missing:[]},right:passed,
    onlyLeft:[],onlyRight:[],common:[],linkagePassed:true});
  assert.equal(both.passed,true);
  assert.equal(both.left.missing+both.right.missing,0);
});

test('rejects invalid shape, digests, inconsistent pass and altered set partitions',()=>{
  const changes=[
    {schemaVersion:2},{command:'verify'},{error:'operation_failed'},{inputSha256:'BAD'},
    {linkagePassed:true},{linkagePassed:'false'},{left:null},{right:[]},
    {onlyLeft:[]},{onlyRight:['Left callback']},{common:['Other']},{common:['Shared class','Shared class']},
    {left:{...left,path:'secret'}},{left:{...left,missing:[]}},
    {left:{...left,linkagePassed:true}},{left:{...left,classpathSha256:[]}},
    {right:{...right,classpathSha256:[hash('d'),hash('d')]}},
    {right:{...right,classpathSha256:[hash('a')]}},{right:{...right,classpathSha256:['not-sha']}},
    {right:{...right,classpathSha256:Array.from({length:257},(_,i)=>i.toString(16).padStart(64,'0'))}},
    {left:{...left,missing:['Shared class','Left callback']}},
    {left:{...left,missing:['Left callback','Left callback']}},
    {left:{...left,missing:['']}},{left:{...left,missing:['  ']}},{left:{...left,missing:[{finding:'private'}]}},
    {left:{...left,missing:['x'.repeat(maxFindingLength+1)]}},
    {left:{...left,missing:Array.from({length:maxFindings+1},(_,i)=>String(i).padStart(5,'0'))}}
  ];
  for (const change of changes) assert.throws(()=>read({...report,...change}),undefined,JSON.stringify(change).slice(0,120));
  assert.throws(()=>parseComparison(new ArrayBuffer(maxComparisonBytes+1)));
  assert.throws(()=>parseComparison(new Uint8Array([255]).buffer));
});

test('bounds retained findings and visibly sanitizes control and bidi characters',()=>{
  const raw=Array.from({length:maxVisibleFindings+20},(_,i)=>'finding '+i.toString().padStart(4,'0')+'\u202e\n');
  const rightPass={...right,linkagePassed:true,missing:[]};
  const result=read({...report,left:{...left,missing:raw},right:rightPass,onlyLeft:raw,onlyRight:[],common:[]});
  assert.equal(result.onlyLeft.count,raw.length);
  assert.equal(result.onlyLeft.visible.length,maxVisibleFindings);
  assert.ok(result.onlyLeft.visible[0].endsWith('��'));
  assert.ok(!JSON.stringify(result).includes(raw.at(-1).slice(0,-2)));
});

test('rejects duplicate JSON keys including escaped aliases and excessive nesting',()=>{
  const raw=JSON.stringify(report);
  for (const bad of [
    raw.replace('"schemaVersion":1','"schemaVersion":2,"schemaVersion":1'),
    raw.replace('"linkagePassed":false','"linkagePassed":true,"\\u006cinkagePassed":false'),
    raw.replace('"classpathSha256":','"classpathSha256":[],"classpathSha256":'),
    '['.repeat(20)+'0'+']'.repeat(20)
  ]) assert.throws(()=>parseComparison(new TextEncoder().encode(bad).buffer));
});
