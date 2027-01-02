import assert from 'node:assert/strict';
import test from 'node:test';
import {parsePomReview,maxPomReviewBytes,maxDescriptors,maxReferences,maxVisibleRows,maxBlockers} from '../src/pomReview.ts';

const hash='a'.repeat(64);
const entry='META-INF/maven/example/library/pom.xml';
const servlet='Review jakarta.servlet:jakarta.servlet-api against the intended container/API version';
const exclusion='Review exclusion against the intended resolved graph; do not automatically replace it';
const unresolved='Review nonliteral or ambiguous coordinates; no expressions evaluated';
const other='Review literal legacy-looking metadata; no value exported';
const missing='(not declared or ambiguous)';
const none='(nonliteral; not resolved)';
const provided={location:'project/dependencies[1]/dependency[1]',kind:'declared_dependency',
  groupId:'javax.servlet',artifactId:'servlet-api',declaredVersion:'2.4',declaredScope:'provided',guidance:servlet};
const testOnly={...provided,location:'project/profiles[1]/profile[1]/dependencies[1]/dependency[1]',declaredScope:'test'};
const managed={...provided,location:'project/dependencyManagement[1]/dependencies[1]/dependency[1]',
  kind:'managed_dependency',declaredVersion:none,declaredScope:missing};
const excluded={...provided,location:'project/dependencies[1]/dependency[1]/exclusions[1]/exclusion[1]',
  kind:'exclusion',declaredVersion:missing,declaredScope:missing,guidance:exclusion};
const unresolvedRef={...excluded,location:'project/dependencies[1]/dependency[1]/exclusions[1]/exclusion[2]',
  groupId:none,guidance:unresolved};
const metadata={location:'project/properties[1]/commons.osgi.import[1]',kind:'legacy_metadata',
  groupId:null,artifactId:null,declaredVersion:null,declaredScope:null,guidance:other};
const descriptor={entry,inspected:true,mappedLegacyText:true,issue:null,
  references:[provided,testOnly,managed,excluded,unresolvedRef,metadata]};
const report={schemaVersion:1,command:'pom-review',needsReview:true,complete:true,inputSha256:hash,
  archiveBlockers:['Unmapped resource reference: '+entry],descriptors:[descriptor]};
const read=value=>parsePomReview(new TextEncoder().encode(JSON.stringify(value)).buffer);

test('groups by declared scope/context without implying effective dependencies',()=>{
  const view=read(report);
  assert.equal(view.complete,true);
  assert.equal(view.referenceCount,6);
  assert.equal(view.unresolved,1);
  assert.equal(view.blockerCount,1);
  assert.ok(!JSON.stringify(view).includes(hash));
  const groups=Object.fromEntries(view.descriptors[0].groups.map(g=>[g.name,g]));
  assert.equal(groups['Provided declarations'].count,1);
  assert.equal(groups['Test-only declarations'].count,1);
  assert.equal(groups['Dependency management'].visible[0].version,none);
  assert.equal(groups.Exclusions.count,2);
  assert.ok(groups.Exclusions.visible[1].unresolved);
  assert.equal(groups['Other legacy-looking metadata'].visible[0].groupId,null);
});

test('partial and empty receipt remain manual-review-only',()=>{
  const issue='Unsupported or malformed POM XML; inspect manually without loading the build';
  const result=read({...report,complete:false,descriptors:[{...descriptor,inspected:false,issue,references:[]}]});
  assert.equal(result.complete,false);
  assert.equal(result.descriptors[0].issue,issue);
  assert.equal(read({...report,descriptors:[],archiveBlockers:[]}).referenceCount,0);
});

test('refuses malformed, misleading and executable-looking fields',()=>{
  for (const change of [
    {schemaVersion:2},{command:'plan'},{needsReview:false},{complete:false},{inputSha256:'private'},
    {archiveBlockers:['B','A']},{archiveBlockers:['A','A']},{archiveBlockers:['']},
    {archiveBlockers:[{command:'scan'}]},{archiveBlockers:Array(maxBlockers+1).fill('x')},
    {descriptors:Array(maxDescriptors+1).fill(descriptor)},{descriptors:[descriptor,descriptor]},
    {descriptors:[{...descriptor,entry:'META-INF/maven/../private/pom.xml'}]},
    {descriptors:[{...descriptor,entry:'file:/secret'}]},
    {descriptors:[{...descriptor,entry:'META-INF/maven/one/pom.xml'}]},
    {descriptors:[{...descriptor,inspected:false,issue:'Unsupported POM path or size'}]},
    {descriptors:[{...descriptor,issue:'fetch this URL'}]},
    {descriptors:[{...descriptor,mappedLegacyText:'true'}]},
    {descriptors:[{...descriptor,references:Array(maxReferences+1).fill(provided)}]},
    {descriptors:[{...descriptor,references:[{...provided,kind:'legacy_metadata'}]}]},
    {descriptors:[{...descriptor,references:[{...provided,kind:'exclusion'}]}]},
    {descriptors:[{...descriptor,references:[{...provided,guidance:'run a remote script'}]}]},
    {descriptors:[{...descriptor,references:[{...provided,groupId:'<img src=x>'}]}]},
    {descriptors:[{...descriptor,references:[{...provided,location:'project/dependencies[99999]'}]}]},
    {descriptors:[{...descriptor,references:[{...metadata,guidance:'Download software'}]}]},
    {descriptors:[{...descriptor,references:[{...metadata,groupId:'hidden'}]}]},
    {descriptors:[{...descriptor,references:[{...provided,declaredScope:'\u202eprovided'}]}]}
  ]) assert.throws(()=>read({...report,...change}),undefined,JSON.stringify(change).slice(0,100));
  assert.throws(()=>parsePomReview(new ArrayBuffer(maxPomReviewBytes+1)));
  assert.throws(()=>parsePomReview(new Uint8Array([255]).buffer));
  for (const bad of [
    JSON.stringify(report).replace('"needsReview":true','"needsReview":false,"needsReview":true'),
    JSON.stringify(report).replace('"complete":true','"complete":false,"\\u0063omplete":true'),
    '['.repeat(20)+'0'+']'.repeat(20)
  ]) assert.throws(()=>parsePomReview(new TextEncoder().encode(bad).buffer));
});

test('limits retained rows, hides digest, sanitizes unsafe archive text',()=>{
  const rows=Array.from({length:maxVisibleRows+10},(_,i)=>({...provided,
    location:'project/dependencies[1]/dependency['+(i+1)+']'}));
  const blockers=Array.from({length:maxVisibleRows+10},(_,i)=>'blocker '+String(i).padStart(3,'0')+'\u202e\n');
  const view=read({...report,archiveBlockers:blockers,descriptors:[{...descriptor,references:rows}]});
  assert.equal(view.referenceCount,rows.length);
  assert.equal(view.visibleRows,maxVisibleRows);
  assert.equal(view.descriptors[0].groups[0].visible.length,maxVisibleRows);
  assert.equal(view.blockerCount,blockers.length);
  assert.equal(view.blockers.length,maxVisibleRows);
  assert.ok(view.blockers[0].endsWith('��'));
  assert.ok(!JSON.stringify(view).includes('blocker 109'));
});
