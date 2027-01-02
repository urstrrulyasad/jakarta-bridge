import {createHash} from 'node:crypto';
import {existsSync} from 'node:fs';
import { spawnSync } from 'node:child_process';
import { chromium } from 'playwright';
import { once } from 'node:events';
import assert from 'node:assert/strict';
import { copyFile, readFile, mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createWorkbench } from '../server/main.mjs';

const {server,tokens}=createWorkbench();
server.listen(0,'127.0.0.1');
await once(server,'listening');
const base='http://127.0.0.1:'+server.address().port;
let browser, fixture;
function runLocal(command,args,expected=0) {
  const result=spawnSync(command,args,{maxBuffer:2*1024*1024,timeout:90000});
  assert.equal(result.status,expected,result.error?.message||result.stderr?.toString());
  return result.stdout;
}

async function comparisonFixture() {
  fixture=await mkdtemp(join(tmpdir(),'jb-workbench-compare-'));
  const src=join(fixture,'src'), apiDir=join(fixture,'api'), appDir=join(fixture,'app');
  await mkdir(src); await mkdir(apiDir); await mkdir(appDir);
  const sources=[];
  for(const name of ['Alpha','Beta','Gamma']) {
    const file=join(src,name+'.java');
    await writeFile(file,`package jakarta.servlet; public interface ${name} {}`);
    sources.push(file);
  }
  const client=join(src,'Client.java');
  await writeFile(client,'package example; public class Client { jakarta.servlet.Alpha left; jakarta.servlet.Beta right; jakarta.servlet.Gamma common; }');
  runLocal('javac',['--release','17','-d',apiDir,...sources]);
  runLocal('javac',['--release','17','-cp',apiDir,'-d',appDir,client]);
  const candidate=join(fixture,'candidate.jar');
  runLocal('jar',['--create','--file',candidate,'-C',appDir,'.']);
  const target=(name,classes)=>{
    const output=join(fixture,name+'.jar');
    runLocal('jar',['--create','--file',output,...classes.flatMap(c=>['-C',apiDir,'jakarta/servlet/'+c+'.class'])]);
    return output;
  };
  const full=target('full',['Alpha','Beta','Gamma']), left=target('left',['Beta']), right=target('right',['Alpha']);
  const compare=(a,b,exit)=>runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar',
    'compare-targets',candidate,'--left',a,'--right',b,'--json'],exit);
  return {bothFail:compare(left,right,1),half:compare(full,right,1),bothPass:compare(full,full,0)};
}
async function memberFixture() {
  const dir=join(fixture,'members');
  await mkdir(dir);
  const helper=join(dir,'Helper.java'),client=join(dir,'Consumer.java'),other=join(dir,'Other.java');
  await writeFile(helper,'package example; public class Helper { public static void call() {} }');
  await writeFile(other,'package example; public class Other { public static void run() {} }');
  await writeFile(client,'package example; public class Consumer { void use() { Helper.call(); Other.run(); } }');
  runLocal('javac',['--release','17','-d',dir,helper,other,client]);
  const pack=(name,owner)=>{
    const file=join(dir,name+'.jar');
    runLocal('jar',['--create','--file',file,'-C',dir,'example/'+owner+'.class']);
    return file;
  };
  const input=pack('consumer','Consumer'),good=pack('good','Helper');
  const goodClass=join(dir,'goodHelper.class');
  await copyFile(join(dir,'example','Helper.class'),goodClass);
  const inspect=(file,exit)=>runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar',
    'verify-members',input,file,'--json'],exit);
  await writeFile(helper,'package example; public class Helper {}');
  runLocal('javac',['--release','17','-d',dir,helper]);
  const bad=pack('bad','Helper'), full=join(fixture,'full.jar');
  const output=join(dir,'published.jar'), rejected=join(dir,'rejected.jar');
  const migrate=(dest,cp,exit)=>runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar',
    'migrate-members',input,dest,...cp,'--json'],exit);
  const migrated=migrate(output,[good,full],0);
  const rejectedMigration=migrate(rejected,[bad,full],1);
  const digest=async file=>createHash('sha256').update(await readFile(file)).digest('hex');
  const receipt=JSON.parse(migrated);
  assert.equal(receipt.inputSha256,await digest(input));
  assert.equal(receipt.outputSha256,await digest(output));
  assert.deepEqual(receipt.classpathSha256,[await digest(good),await digest(full)]);
  assert.equal(existsSync(rejected),false);
  assert.equal(Object.hasOwn(JSON.parse(rejectedMigration),'outputSha256'),false);
  const javaSettings=spawnSync('java',['-XshowSettings:properties','-version'],{encoding:'utf8'});
  const javaMajor=/java\.specification\.version = (17|21)\b/.exec(javaSettings.stderr)?.[1];
  assert.ok(javaMajor, 'Use a Java 17 or 21 test runtime');
  const target=runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar',
    'verify-target-members',input,javaMajor,good,'--json'],0);
  assert.equal(JSON.parse(target).targetJava,Number(javaMajor));
  // Build synthetic MR companions with the same working base class and
  // alternative effective class bodies. No generated classes are executed.
  const manifest=join(dir,'manifest.mf');
  await writeFile(manifest,'Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n');
  const mrCompanion=async(name,overlay)=>{
    const root=join(dir,name), baseDir=join(root,'example');
    const versionDir=join(root,'META-INF','versions','17','example');
    await mkdir(baseDir,{recursive:true});
    await mkdir(versionDir,{recursive:true});
    await copyFile(goodClass,join(baseDir,'Helper.class'));
    await copyFile(overlay,join(versionDir,'Helper.class'));
    const archive=join(dir,name+'.jar');
    // Use physical archive paths rather than jar --release (which rejects
    // a changed public API, the very incompatibility this fixture tests).
    runLocal('jar',['--create','--file',archive,'--manifest',manifest,'-C',root,'.']);
    return archive;
  };
  const mrGood=await mrCompanion('mr-good',goodClass);
  const mrBad=await mrCompanion('mr-bad',join(dir,'example','Helper.class'));
  const mrOutput=join(dir,'mr-published.jar'),mrRejected=join(dir,'mr-rejected.jar');
  const targetedMigrate=(dest,cp,exit)=>runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar',
    'migrate-target-members',input,dest,javaMajor,...cp,'--json'],exit);
  const targetedMigration=targetedMigrate(mrOutput,[mrGood,full],0);
  const rejectedTargetedMigration=targetedMigrate(mrRejected,[mrBad,full],1);
  const targetReceipt=JSON.parse(targetedMigration);
  assert.equal(targetReceipt.targetJava,Number(javaMajor));
  assert.equal(targetReceipt.inputSha256,await digest(input));
  assert.equal(targetReceipt.outputSha256,await digest(mrOutput));
  assert.deepEqual(targetReceipt.classpathSha256,[await digest(mrGood),await digest(full)]);
  const rejectedTargetReceipt=JSON.parse(rejectedTargetedMigration);
  assert.equal(rejectedTargetReceipt.targetJava,Number(javaMajor));
  assert.equal(rejectedTargetReceipt.inputSha256,await digest(input));
  assert.deepEqual(rejectedTargetReceipt.classpathSha256,[await digest(mrBad),await digest(full)]);
  assert.equal(existsSync(mrRejected),false);
  assert.equal(Object.hasOwn(rejectedTargetReceipt,'outputSha256'),false);
  return {pass:inspect(good,0),fail:inspect(bad,1),unknown:inspect(full,1),migrated,rejectedMigration,target,javaMajor,
    targetedMigration,rejectedTargetedMigration};
}

async function pomFixture() {
  const root=join(fixture,'pom-files'), maven=join(root,'META-INF','maven','example','library');
  await mkdir(maven,{recursive:true});
  const source=join(maven,'pom.xml');
  await writeFile(source,`<project xmlns="http://maven.apache.org/POM/4.0.0"><properties>
    <secret>private-value javax.portlet</secret></properties>
    <dependencies><dependency><groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId>
    <version>2.4</version><scope>provided</scope></dependency>
    <dependency><groupId>javax.servlet</groupId><artifactId>servlet-api</artifactId>
    <version>2.5</version><scope>test</scope><exclusions>
      <exclusion><groupId>javax.mail</groupId><artifactId>mail</artifactId></exclusion>
      <exclusion><groupId>\${unknown.group}</groupId><artifactId>mail</artifactId></exclusion>
    </exclusions></dependency></dependencies></project>`);
  const jar=join(fixture,'pom.jar');
  runLocal('jar',['--create','--file',jar,'-C',root,'.']);
  const receipt=runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar','pom-review',jar,'--json'],1);
  await writeFile(source,'<project><dependencies></project>');
  const invalid=join(fixture,'malformed.jar');
  runLocal('jar',['--create','--file',invalid,'-C',root,'.']);
  const incomplete=runLocal('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar','pom-review',invalid,'--json'],2);
  return {receipt,incomplete};
}

try {
  browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH || undefined});
  const page=await browser.newPage();
  const unexpected=[];
  page.on('pageerror',e=>unexpected.push(e.name));
  page.on('request',req=>{ if(new URL(req.url()).origin!==base) unexpected.push('off-site request'); });
  await page.goto(base);
  async function login(role) {
    await page.locator('#access-token').fill(tokens[role]);
    await page.getByRole('button',{name:'Sign in',exact:true}).click();
    await page.locator('#history').waitFor();
  }
  await login('operator');
  const jar='../bridge-core/target/bridge-core-0.2.0.jar';
  const cli=spawnSync('java',['-jar','../bridge-cli/target/bridge-cli-0.2.0-all.jar','plan',jar,jar,'--json']);
  assert.equal(cli.status,1,cli.stderr?.toString());
  const groups=JSON.parse(cli.stdout).duplicateClasses.length;
  assert.ok(groups>0);
  const panel=page.locator('.plan');
  await panel.locator('summary').click();
  const requests=[];
  const collect=req=>requests.push(req.method());
  page.on('request',collect);
  const choose=buffer=>panel.locator('input').setInputFiles({name:'private.json',mimeType:'application/json',buffer});
  await choose(cli.stdout);
  await panel.getByText('Duplicate classes: '+groups).waitFor();
  assert.equal(await panel.locator('li').count(),2);
  assert.equal(await panel.locator('input').inputValue(),'');
  await choose(Buffer.from('private'));
  await panel.getByRole('alert').waitFor();
  assert.equal(await panel.locator('li').count(),0);
  assert.ok(!(await panel.innerText()).includes('private'));
  page.off('request',collect);
  assert.deepEqual(requests,[]);
  await panel.locator('summary').click();
  // Real compare-targets JSON from synthetic, never executed class files.
  const comparisons=await comparisonFixture();
  const comparePanel=page.locator('.comparison');
  await comparePanel.locator('summary').click();
  const chooseComparison=buffer=>comparePanel.locator('input').setInputFiles({
    name:'private-comparison.json',mimeType:'application/json',buffer});
  const comparisonRequests=[];
  const compareCollect=req=>comparisonRequests.push(req.method());
  page.on('request',compareCollect);
  await chooseComparison(comparisons.bothFail);
  await comparePanel.getByText('At least one target reports static linkage failure',{exact:true}).waitFor();
  assert.equal(await comparePanel.getByText('Reported static linkage fail',{exact:true}).count(),2);
  const comparisonGroups=comparePanel.locator('.findings');
  assert.match(await comparisonGroups.nth(0).innerText(),/Missing Jakarta class: jakarta\/servlet\/Alpha/);
  assert.match(await comparisonGroups.nth(1).innerText(),/Missing Jakarta class: jakarta\/servlet\/Beta/);
  assert.match(await comparisonGroups.nth(2).innerText(),/Missing Jakarta class: jakarta\/servlet\/Gamma/);
  assert.equal(await comparePanel.locator('input').inputValue(),'');
  await chooseComparison(comparisons.half);
  await comparePanel.getByText('Reported static linkage pass',{exact:true}).waitFor();
  assert.equal(await comparePanel.getByText('Reported static linkage fail',{exact:true}).count(),1);
  await chooseComparison(comparisons.bothPass);
  await comparePanel.getByText('Both targets report static linkage pass',{exact:true}).waitFor();
  assert.equal(await comparePanel.getByText('Reported static linkage pass',{exact:true}).count(),2);
  assert.match(await comparePanel.innerText(),/No fallback, migration approval or runtime certification/);
  await chooseComparison(Buffer.from('{"private-invalid":true}'));
  await comparePanel.getByRole('alert').waitFor();
  assert.equal(await comparePanel.locator('.comparison-targets').count(),0);
  assert.ok(!(await comparePanel.innerText()).includes('private-invalid'));
  const ambiguous=Buffer.from(comparisons.bothPass.toString().replace('"schemaVersion":1','"schemaVersion":2,"schemaVersion":1'));
  await chooseComparison(ambiguous);
  await comparePanel.getByRole('alert').waitFor();
  assert.equal(await comparePanel.locator('.comparison-targets').count(),0);
  await chooseComparison(comparisons.bothFail);
  await comparePanel.getByText('At least one target reports static linkage failure',{exact:true}).waitFor();
  await comparePanel.getByRole('button',{name:'Clear comparison'}).click();
  assert.equal(await comparePanel.locator('.comparison-targets').count(),0);
  await chooseComparison(comparisons.bothFail);
  await comparePanel.getByText('At least one target reports static linkage failure',{exact:true}).waitFor();
  page.off('request',compareCollect);
  assert.deepEqual(comparisonRequests,[]);
  assert.ok(!(await comparePanel.innerText()).includes('private-comparison.json'));
  // Import CLI receipts from compiled fixtures. Never run the generated classes.
  const members=await memberFixture();
  const memberPanel=page.locator('.member-review');
  await memberPanel.locator('summary').click();
  const chooseMember=buffer=>memberPanel.locator('input').setInputFiles({
    name:'private-members.json',mimeType:'application/json',buffer});
  const memberRequests=[];
  const recordMember=req=>memberRequests.push(req.method());
  page.on('request',recordMember);
  await chooseMember(members.pass);
  await memberPanel.getByText('Reported pass for selected checks only').waitFor();
  await memberPanel.getByText('Selected references: 1 · Outside supplied companions: 1').waitFor();
  await chooseMember(members.migrated);
  await memberPanel.getByText('CLI reports candidate published').waitFor();
  const migrated=JSON.parse(members.migrated);
  await memberPanel.getByText(migrated.outputSha256,{exact:true}).waitFor();
  await memberPanel.getByText(migrated.inputSha256,{exact:true}).waitFor();
  await memberPanel.locator('.comparison-target details summary').click();
  assert.deepEqual(await memberPanel.locator('ol li code').allTextContents(),migrated.classpathSha256);
  await chooseMember(members.rejectedMigration);
  await memberPanel.getByText('CLI reports no output published').waitFor();
  assert.equal(await memberPanel.getByText('Output SHA-256:',{exact:false}).count(),0);
  const invalid={...JSON.parse(members.rejectedMigration),outputSha256:migrated.outputSha256};
  await chooseMember(Buffer.from(JSON.stringify(invalid)));
  await memberPanel.getByRole('alert').waitFor();
  assert.equal(await memberPanel.locator('.comparison-target').count(),0);
  await chooseMember(members.target);
  await memberPanel.getByText(new RegExp('Reported target Java '+members.javaMajor)).waitFor();
  const malformedTarget={...JSON.parse(members.target),targetJava:8};
  await chooseMember(Buffer.from(JSON.stringify(malformedTarget)));
  await memberPanel.getByRole('alert').waitFor();
  assert.equal(await memberPanel.getByText(/Reported target Java/).count(),0);
  await chooseMember(members.targetedMigration);
  await memberPanel.getByText(new RegExp('Reported target Java '+members.javaMajor)).waitFor();
  await memberPanel.getByText('CLI reports candidate published').waitFor();
  const targetedMigration=JSON.parse(members.targetedMigration);
  await memberPanel.getByText(targetedMigration.outputSha256,{exact:true}).waitFor();
  await memberPanel.locator('.comparison-target details summary').click();
  assert.deepEqual(await memberPanel.locator('ol li code').allTextContents(),targetedMigration.classpathSha256);
  await chooseMember(members.rejectedTargetedMigration);
  await memberPanel.getByText(new RegExp('Reported target Java '+members.javaMajor)).waitFor();
  await memberPanel.getByText('CLI reports no output published').waitFor();
  assert.equal(await memberPanel.getByText('Output SHA-256:',{exact:false}).count(),0);
  const forged={...JSON.parse(members.rejectedTargetedMigration),outputSha256:targetedMigration.outputSha256};
  await chooseMember(Buffer.from(JSON.stringify(forged)));
  await memberPanel.getByRole('alert').waitFor();
  assert.equal(await memberPanel.getByText(/Reported target Java/).count(),0);
  assert.equal(await memberPanel.locator('.comparison-target').count(),0);
  await chooseMember(members.unknown);
  await memberPanel.getByText('No matching references: compatibility unknown').waitFor();
  await chooseMember(members.fail);
  await memberPanel.getByText(/Unresolved selected companion direct declaration method example\/Helper\.call/).waitFor();
  await chooseMember(Buffer.from('{"private-data":1}'));
  await memberPanel.getByRole('alert').waitFor();
  assert.equal(await memberPanel.locator('.findings').count(),0);
  assert.ok(!(await memberPanel.innerText()).includes('private'));
  await chooseMember(members.pass);
  await memberPanel.getByRole('button',{name:'Clear member report'}).click();
  assert.equal(await memberPanel.locator('.verdict').count(),0);
  await chooseMember(members.fail);
  await memberPanel.getByText('Reported failure or unproven declaration').waitFor();
  assert.equal(await memberPanel.locator('input').inputValue(),'');
  page.off('request',recordMember);
  assert.deepEqual(memberRequests,[]);
  // Real CLI receipts from synthetic embedded POMs (never resolved or executed).
  const poms=await pomFixture();
  const pomPanel=page.locator('.pom-review');
  await pomPanel.locator('summary').click();
  const choosePom=buffer=>pomPanel.locator('input').setInputFiles({
    name:'private-pom.json',mimeType:'application/json',buffer});
  const pomRequests=[];
  const pomCollect=req=>pomRequests.push(req.method());
  page.on('request',pomCollect);
  await choosePom(poms.receipt);
  await pomPanel.getByText('Manual review required',{exact:true}).waitFor();
  await pomPanel.getByRole('heading',{name:/Provided declarations/}).waitFor();
  await pomPanel.getByRole('heading',{name:/Test-only declarations/}).waitFor();
  await pomPanel.getByRole('heading',{name:/Exclusions/}).waitFor();
  await pomPanel.getByText('Unresolved or ambiguous coordinate',{exact:true}).waitFor();
  const rendered=await pomPanel.innerText();
  assert.match(rendered,/Declared version: 2.4/);
  assert.match(rendered,/Declared version: 2.5/);
  assert.match(rendered,/not evidence of production linkage/);
  assert.match(rendered,/Unmapped resource reference: META-INF\/maven/);
  assert.ok(!rendered.includes('private-value') && !rendered.includes('private-pom.json'));
  assert.equal(await pomPanel.locator('input').inputValue(),'');
  await choosePom(poms.incomplete);
  await pomPanel.getByText('Incomplete POM inspection — manual review required',{exact:true}).waitFor();
  await pomPanel.getByText('Unsupported or malformed POM XML; inspect manually without loading the build',{exact:true}).waitFor();
  await choosePom(Buffer.from(poms.receipt.toString().replace('"complete":true','"complete":false,"complete":true')));
  await pomPanel.getByRole('alert').waitFor();
  assert.equal(await pomPanel.locator('.pom-preview').count(),0);
  await choosePom(Buffer.from(poms.receipt.toString().replace('Review exclusion against the intended resolved graph; do not automatically replace it','run arbitrary instructions')));
  await pomPanel.getByRole('alert').waitFor();
  assert.equal(await pomPanel.locator('.pom-preview').count(),0);
  await choosePom(poms.receipt);
  await pomPanel.getByText('Manual review required',{exact:true}).waitFor();
  await pomPanel.getByRole('button',{name:'Clear POM review'}).click();
  assert.equal(await pomPanel.locator('.pom-preview').count(),0);
  await choosePom(poms.receipt);
  await pomPanel.getByText('Manual review required',{exact:true}).waitFor();
  page.off('request',pomCollect);
  assert.deepEqual(pomRequests,[]);
  await page.locator('#artifact').setInputFiles('../bridge-cli/pom.xml');
  const run=page.getByRole('button',{name:'Run inspection'});
  await run.click();
  await page.getByText('Declared dependencies only',{exact:true}).waitFor();
  for (const format of ['JSON','CSV','SARIF','HTML']) {
    const event=page.waitForEvent('download');
    await page.getByRole('link',{name:'Export '+format}).click();
    const file=await event;
    const body=await readFile(await file.path(),'utf8');
    assert.ok(body.includes('bridge-core'));
    if(format==='JSON') assert.equal(JSON.parse(body).classification,'DECLARED_ONLY_UNVERIFIED');
    if(format==='SARIF') assert.equal(JSON.parse(body).version,'2.1.0');
  }
  await page.locator('#artifact').setInputFiles('../bridge-core/target/bridge-core-0.2.0.jar');
  await run.click();
  await page.locator('#report').getByText(/No scan blockers found|Manual review required/).waitFor();
  await page.locator('#theme').click();
  await page.setViewportSize({width:360,height:800});
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth),true);
  await page.getByRole('button',{name:'Sign out'}).click();
  await login('operator');
  assert.equal(await page.locator('.comparison-targets').count(),0);
  assert.equal(await page.locator('.comparison input').inputValue(),'');
  assert.equal(await page.locator('.pom-preview').count(),0);
  assert.equal(await page.locator('.pom-review input').inputValue(),'');
  assert.equal(await memberPanel.locator('.verdict').count(),0);
  assert.equal(await memberPanel.locator('input').inputValue(),'');
  await page.getByRole('button',{name:'Sign out'}).click();
  await login('reader');
  assert.equal(await page.locator('.comparison').count(),0);
  assert.equal(await page.locator('.pom-review').count(),0);
  assert.equal(await memberPanel.count(),0);
  await page.locator('#report').waitFor();
  assert.equal(await page.locator('#artifact').count(),0);
  assert.equal(await page.evaluate(()=>localStorage.length+sessionStorage.length),0);
  assert.deepEqual(unexpected,[]);
  console.log('PASS: local sign-in, real CLI plan, target comparison, selected member and POM review, zero preview uploads, manifest, downloads, Java scan, mobile, sign-out and reader history');
} finally {
  await browser?.close();
  if (fixture) await rm(fixture,{recursive:true,force:true});
  server.close();
}
