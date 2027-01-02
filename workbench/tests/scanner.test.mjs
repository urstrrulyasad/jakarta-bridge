import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdtemp, readdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { crc32 } from 'node:zlib';
import { jvmAvailable, scanJar } from '../server/scanner.mjs';

const built = existsSync(new URL('../../bridge-cli/target/bridge-cli-0.2.0-all.jar', import.meta.url));
const integration = { skip: built ? false : 'Build bridge-cli with Maven for live scan tests' };

// One stored ZIP entry. No downloaded binaries, generated code or external ZIP tools.
function fixture(name, contents) {
  const filename = Buffer.from(name);
  const data = Buffer.from(contents);
  const header = Buffer.alloc(30);
  header.writeUInt32LE(0x04034b50);
  header.writeUInt16LE(20, 4);
  header.writeUInt32LE(crc32(data), 14);
  header.writeUInt32LE(data.length, 18);
  header.writeUInt32LE(data.length, 22);
  header.writeUInt16LE(filename.length, 26);
  const directory = Buffer.alloc(46);
  directory.writeUInt32LE(0x02014b50);
  directory.writeUInt16LE(20, 4);
  header.copy(directory, 6, 4);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50);
  end.writeUInt16LE(1, 8);
  end.writeUInt16LE(1, 10);
  end.writeUInt32LE(directory.length + filename.length, 12);
  end.writeUInt32LE(header.length + filename.length + data.length, 16);
  return Buffer.concat([header, filename, data, directory, filename, end]);
}

function override(t, key, value) {
  const previous = process.env[key];
  process.env[key] = value;
  t.after(() => {
    if (previous === undefined) delete process.env[key];
    else process.env[key] = previous;
  });
}

test('refuses non-buffer, empty and oversized inputs before spawning', async () => {
  for (const data of ['file.jar', Buffer.alloc(0), Buffer.alloc(16 * 1024 * 1024 + 1)]) {
    await assert.rejects(scanJar(data), { message: 'scan-failed' });
  }
});

test('missing JVM never yields a simulated report or exposes a path', async t => {
  override(t, 'JAVA_HOME', join(tmpdir(), 'missing-jdk-' + process.pid));
  assert.equal(await jvmAvailable(), false);
  await assert.rejects(scanJar(Buffer.from('input')), { message: 'jvm-unavailable' });
});

test('live CLI: strips inherited JVM options and preserves verified digest and blockers', integration, async t => {
  override(t, 'JAVA_TOOL_OPTIONS', '-XX:InvalidWorkbenchTestOption');
  assert.equal(await jvmAvailable(), true);
  const jar = fixture('META-INF/services/javax.servlet.Filter', 'example.FilterImpl\n');
  assert.deepEqual(await scanJar(jar), {
    schemaVersion: 1, command: 'scan', inputSha256: createHash('sha256').update(jar).digest('hex'),
    classes: 0, changedClasses: 0, eligible: true, mappings: ['javax.servlet.Filter -> jakarta.servlet.Filter'],
    blockers: [], linkagePassed: null
  });
  const blocked = await scanJar(fixture('META-INF/EXAMPLE.SF', 'fixture'));
  assert.equal(blocked.eligible, false);
  assert.deepEqual(blocked.blockers, ['Signed JAR: META-INF/EXAMPLE.SF']);
  assert.equal(blocked.linkagePassed, null);
});

test('live CLI: private inputs are removed after success and malformed archive refusal', integration, async t => {
  const root = await mkdtemp(join(tmpdir(), 'jakartabridge test '));
  override(t, process.platform === 'win32' ? 'TEMP' : 'TMPDIR', root);
  try {
    const result = await scanJar(fixture('example.txt', 'fixture'));
    assert.equal(result.eligible, true);
    await assert.rejects(scanJar(Buffer.from('not an archive')), { message: 'scan-failed' });
    assert.deepEqual(await readdir(root), []);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test('live CLI: a valid scan of different bytes cannot satisfy the original digest', integration, async () => {
  const input = fixture('a.txt', 'before');
  const pending = scanJar(input);
  // Mutate between submission and the first I/O: both ZIPs remain valid.
  fixture('b.txt', 'after!').copy(input);
  await assert.rejects(pending, { message: 'scan-failed' });
});
