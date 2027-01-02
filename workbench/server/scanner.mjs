// Trusted local CLI only. The uploaded JAR is data, never a Java classpath or a command.
import { execFile } from 'node:child_process';
import { createHash } from 'node:crypto';
import { lstat, mkdtemp, realpath, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const cli = fileURLToPath(new URL('../../bridge-cli/target/bridge-cli-0.2.0-all.jar', import.meta.url));
const windows = process.platform === 'win32';
const java = windows ? 'java.exe' : 'java';

function invoke(cwd, args, timeout) {
  const home = process.env.JAVA_HOME;
  if (home && !isAbsolute(home)) throw new Error('jvm-unavailable');
  // Do not inherit workbench credentials, CLASSPATH, or JVM option hooks.
  const env = { PATH: process.env.PATH };
  if (windows) env.SystemRoot = process.env.SystemRoot;
  const executable = home ? join(home, 'bin', java) : java;
  const flags = ['-Xmx384m', '-XX:-HeapDumpOnOutOfMemoryError', '-XX:-UsePerfData',
    '-XX:+DisableAttachMechanism', '-Djava.io.tmpdir=' + cwd, '-jar', cli];
  return new Promise(resolveRun => {
    execFile(executable, [...flags, ...args], {
      cwd, env, shell: false, windowsHide: true, timeout, killSignal: 'SIGKILL',
      maxBuffer: 1024 * 1024, encoding: 'utf8'
    }, (error, stdout, stderr) => {
      // Exit 1 is a legitimate blocked scan; never surface raw diagnostics.
      resolveRun({ code: error ? error.code : 0, stdout, stderr });
    });
  });
}

export async function jvmAvailable() {
  try {
    if (!(await lstat(cli)).isFile() || await realpath(cli) !== cli) return false;
    // Probe the CLI itself, so an incompatible Java or missing main class is also unavailable.
    const { code, stderr } = await invoke(dirname(cli), [], 5000);
    return code === 2 && stderr.includes('Usage:') && stderr.includes('scan') && stderr.includes('--json');
  } catch {
    return false;
  }
}

const strings = value => Array.isArray(value) && value.every(item => typeof item === 'string');

function parseReport({ code, stdout }, digest) {
  if (code !== 0 && code !== 1) throw new Error('scan-failed');
  const r = JSON.parse(stdout);
  if (r?.schemaVersion !== 1 || r.command !== 'scan' || r.inputSha256 !== digest ||
      !Number.isInteger(r.classes) || r.classes < 0 || r.classes > 20_000 ||
      !Number.isInteger(r.changedClasses) || r.changedClasses < 0 || r.changedClasses > r.classes ||
      !strings(r.mappings) || !strings(r.blockers) || r.linkagePassed !== null ||
      r.eligible !== (code === 0) || r.eligible !== (r.blockers.length === 0)) {
    throw new Error('scan-failed');
  }
  const { schemaVersion, command, inputSha256, classes, changedClasses, eligible, mappings, blockers, linkagePassed } = r;
  return { schemaVersion, command, inputSha256, classes, changedClasses, eligible, mappings, blockers, linkagePassed };
}

export async function scanJar(buffer) {
  if (!Buffer.isBuffer(buffer) || !buffer.length || buffer.length > 16 * 1024 * 1024) {
    throw new Error('scan-failed');
  }
  const digest = createHash('sha256').update(buffer).digest('hex');
  if (!await jvmAvailable()) throw new Error('jvm-unavailable');
  try {
    const dir = await mkdtemp(join(resolve(tmpdir()), 'jakartabridge-scan-'));
    try {
      await writeFile(join(dir, 'input.jar'), buffer, { flag: 'wx', mode: 0o600 });
      return parseReport(await invoke(dir, ['scan', 'input.jar', '--json'], 30000), digest);
    } finally {
      await rm(dir, { recursive: true, force: true, maxRetries: 3 });
    }
  } catch {
    // File, process, timeout, parse and cleanup errors cannot expose local paths or content.
    throw new Error('scan-failed');
  }
}
