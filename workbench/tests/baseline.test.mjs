import test from 'node:test';
import assert from 'node:assert/strict';
import { cp, mkdir, mkdtemp, rename, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { baseline } from '../server/baseline.mjs';

const names = [
  'bridge-cli-0.1.0.jar', 'bridge-cli-0.1.0.pom', 'bridge-cli-0.1.0-all.jar',
  'bridge-core-0.1.0.jar', 'bridge-core-0.1.0.pom',
  'bridge-maven-plugin-0.1.0.jar', 'bridge-maven-plugin-0.1.0.pom',
  'jakarta-bridge-0.1.0.pom'
];

test('all eight published files match checked-in SHA-256 sidecars', async () => {
  assert.deepEqual(await baseline(), {
    verified: true,
    artifacts: names.map(name => ({name, verified:true}))
  });
});

// Move a copy of the module and its fixed relative artifact directory together.
// Tamper only with synthetic test copies, never the original published artifacts.
async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), 'jakartabridge-baseline-'));
  t.after(() => rm(root, { recursive:true, force:true }));
  const server = join(root, 'workbench', 'server');
  await mkdir(server, { recursive:true });
  await cp(new URL('../server/baseline.mjs', import.meta.url), join(server,'baseline.mjs'));
  await cp(new URL('../../maven-repository', import.meta.url), join(root,'maven-repository'), { recursive:true });
  return {
    check: (await import(pathToFileURL(join(server,'baseline.mjs')))).baseline,
    path: join(root,'maven-repository','io','github','urstrrulyasad','jakartabridge','bridge-core','0.1.0'),
    root
  };
}

test('changed artifact and missing or malformed sidecar fail closed', async t => {
  const { check, path } = await fixture(t);
  const jar = join(path,'bridge-core-0.1.0.jar');
  const pomHash = join(path,'bridge-core-0.1.0.pom.sha256');
  await writeFile(jar, 'not the published binary');
  await writeFile(pomHash, 'not a digest');
  const result = await check();
  assert.equal(result.verified,false);
  assert.deepEqual(result.artifacts.filter(a=>!a.verified).map(a=>a.name),[
    'bridge-core-0.1.0.jar','bridge-core-0.1.0.pom'
  ]);
  await rm(pomHash);
  assert.deepEqual(await check(),result);
});

test('matching file behind symlink is still refused', {
  skip: process.platform === 'win32' ? 'Windows symlink creation may require privilege' : false
}, async t => {
  const { check, path, root } = await fixture(t);
  const jar = join(path,'bridge-core-0.1.0.jar');
  const sidecar = join(path,'bridge-core-0.1.0.pom.sha256');
  await rename(jar,join(root,'linked.jar'));
  await symlink(join(root,'linked.jar'),jar);
  await rename(sidecar,join(root,'linked.sha256'));
  await symlink(join(root,'linked.sha256'),sidecar);
  const result = await check();
  assert.equal(result.verified,false);
  assert.deepEqual(result.artifacts.filter(a=>!a.verified).map(a=>a.name),[
    'bridge-core-0.1.0.jar','bridge-core-0.1.0.pom'
  ]);
  await rename(path,join(root,'linked-folder'));
  await symlink(join(root,'linked-folder'),path,'dir');
  assert.equal((await check()).verified,false);
});
