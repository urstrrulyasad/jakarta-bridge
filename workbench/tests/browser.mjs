import { spawnSync } from 'node:child_process';
import { chromium } from 'playwright';
import { once } from 'node:events';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createWorkbench } from '../server/main.mjs';

const {server,tokens}=createWorkbench();
server.listen(0,'127.0.0.1');
await once(server,'listening');
const base='http://127.0.0.1:'+server.address().port;
let browser;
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
  await login('reader');
  await page.locator('#report').waitFor();
  assert.equal(await page.locator('#artifact').count(),0);
  assert.equal(await page.evaluate(()=>localStorage.length+sessionStorage.length),0);
  assert.deepEqual(unexpected,[]);
  console.log('PASS: local sign-in, manifest, four downloads, Java scan, mobile, sign-out and reader history');
} finally {
  await browser?.close();
  server.close();
}
