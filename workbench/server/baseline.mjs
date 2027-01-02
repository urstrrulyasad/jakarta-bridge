// Read-only comparison with the repository's published SHA-256 sidecars.
// Matching a sidecar does not establish authenticity or release qualification.
import { constants } from 'node:fs';
import { lstat, open, realpath } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../maven-repository', import.meta.url));
const group = 'io/github/urstrrulyasad/jakartabridge';
const entries = [
  ['bridge-cli', 'jar'], ['bridge-cli', 'pom'], ['bridge-cli', 'all.jar'],
  ['bridge-core', 'jar'], ['bridge-core', 'pom'],
  ['bridge-maven-plugin', 'jar'], ['bridge-maven-plugin', 'pom'],
  ['jakarta-bridge', 'pom']
];
const maxArtifactSize = 64 * 1024 * 1024;

async function readKnownFile(base, parts, maxBytes) {
  let path = base;
  for (const part of parts.slice(0, -1)) {
    path = join(path, part);
    const info = await lstat(path);
    if (!info.isDirectory() || info.isSymbolicLink()) throw Error('invalid path');
  }
  path = join(path, parts.at(-1));
  const info = await lstat(path);
  if (!info.isFile() || info.isSymbolicLink() || info.nlink !== 1 ||
      info.size > maxBytes || await realpath(path) !== path) throw Error('invalid file');
  const fd = await open(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0));
  try {
    const opened = await fd.stat();
    if (!opened.isFile() || opened.nlink !== 1 || opened.size !== info.size ||
        opened.dev !== info.dev || opened.ino !== info.ino ||
        opened.mtimeMs !== info.mtimeMs || opened.ctimeMs !== info.ctimeMs ||
        await realpath(path) !== path) throw Error('invalid file');
    const data = Buffer.alloc(opened.size + 1);
    let total = 0;
    while (total < data.length) {
      const { bytesRead } = await fd.read(data, total, data.length - total, total);
      if (!bytesRead) break;
      total += bytesRead;
    }
    const checked = await fd.stat();
    if (total !== opened.size || checked.size !== opened.size ||
        checked.mtimeMs !== opened.mtimeMs || checked.ctimeMs !== opened.ctimeMs ||
        checked.nlink !== 1) throw Error('changed file');
    return data.subarray(0, total);
  } finally {
    await fd.close();
  }
}

async function verifyAt(base, module, name) {
  try {
    if (!(await lstat(base)).isDirectory() || await realpath(base) !== base) return false;
    const prefix = [...group.split('/'), module, '0.1.0'];
    const sidecar = await readKnownFile(base, [...prefix, name + '.sha256'], 128);
    const expected = sidecar.toString('utf8').trim();
    if (!/^[a-f0-9]{64}$/i.test(expected)) return false;
    const data = await readKnownFile(base, [...prefix, name], maxArtifactSize);
    return createHash('sha256').update(data).digest('hex') === expected.toLowerCase();
  } catch {
    return false;
  }
}

export async function baseline() {
  const artifacts = [];
  for (const [module, ext] of entries) {
    const name = module + '-0.1.0' + (ext === 'all.jar' ? '-all.jar' : '.' + ext);
    artifacts.push({ name, verified: await verifyAt(root, module, name) });
  }
  return { verified: artifacts.every(artifact => artifact.verified), artifacts };
}
