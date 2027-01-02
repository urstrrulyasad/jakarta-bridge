import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { inspectManifest, renderReport } from '../server/reports.mjs';

const inspect = (value, file = 'pom.xml') => inspectManifest(file, Buffer.from(value));
const dep = '<dependency><groupId>org.example</groupId><artifactId>lib</artifactId><version>1.0</version></dependency>';
const pom = '<?xml version="1.0" encoding="UTF-8"?>\n<project xmlns="http://maven.apache.org/POM/4.0.0">' +
  '<!-- <dependencies>' + dep.replace('lib', 'comment') + '</dependencies> -->' +
  '<description><![CDATA[<dependencies>' + dep.replace('lib', 'text') + '</dependencies>]]></description>' +
  '<dependencyManagement><dependencies>' + dep.replace('lib','managed') + '</dependencies></dependencyManagement>' +
  '<dependencies>' + dep + dep + dep.replace('lib', 'other').replace('1.0', '${version}') +
  dep.replace('org.example', '${group}') + '</dependencies></project>';

test('Maven: hash the original bytes and inventory unique direct literal declarations only', () => {
  const report = inspect(pom);
  assert.deepEqual(report.dependencies, ['org.example:lib:1.0', 'org.example:other']);
  assert.equal(report.inputSha256, createHash('sha256').update(pom).digest('hex'));
  assert.equal(report.classification, 'DECLARED_ONLY_UNVERIFIED');
  assert.equal(report.linkagePassed, null);
  assert.ok(report.warnings.some(s => s.includes('versions')));
  assert.ok(report.warnings.some(s => s.includes('Skipped')));
});

test('Gradle: ignore comments, quoted examples, nonproject blocks and unsupported expressions', () => {
  const sample = [
    'buildscript { dependencies { implementation("not:project:1") } }',
    '/* dependencies { implementation "comment:example:1" } */',
    'def x = """',
    'dependencies { implementation "example:only:1" }',
    '"""',
    'dependencies {',
    '  // implementation("skip:me:0")',
    '  /* nested',
    '     implementation("skip:this:1")',
    '   */ api("test:abc:1.5-RC1")',
    "  implementation 'javax.servlet:javax.servlet-api:4.0.1' // comment",
    "  compileOnly 'foo:bar:' + property('version')",
    '  testImplementation("com.example:test:${version}")',
    '  implementation(libs.hidden)',
    '  implementation(group: "not", name: "a-literal")',
    '}'
  ].join('\n');
  assert.deepEqual(inspect(sample, 'build.gradle').dependencies,
    ['test:abc:1.5-RC1','javax.servlet:javax.servlet-api:4.0.1','com.example:test']);
  const kts = 'dependencies { /* /* nested */ api("hidden:lib:1") */ implementation("real:lib:2") }';
  assert.deepEqual(inspect(kts, 'build.gradle.kts').dependencies, ['real:lib:2']);
});

test('Unknown paths, oversized uploads, invalid encoding, DTDs and partial syntax are rejected', () => {
  for (const bad of ['', '<!DOCTYPE project><project/>', '<project><!ENTITY x "bad"></project>',
    '<project><!--', '<project></wrong>', '<project>'.repeat(100), '<project/>'.padEnd(262145),
    Buffer.from([0xff, 0xfe])]) assert.throws(() => inspect(bad));
  assert.equal(inspect('<project/>'.padEnd(262144)).dependencies.length, 0);
  assert.throws(() => inspect(pom, '../pom.xml'));
  assert.throws(() => inspect('dependencies { /* hidden }', 'build.gradle'));
  assert.throws(() => inspect('dependencies { api("x:y:1")', 'build.gradle.kts'));
});

test('Manifest report caps distinct declarations, always carries limitations', () => {
  const input = '<project><dependencies>' + Array.from({length: 1001},
    (_, i) => dep.replace('lib','lib' + i)).join('') + '</dependencies></project>';
  const report = inspect(input);
  assert.equal(report.dependencies.length, 1000);
  assert.ok(report.warnings.some(s => s.includes('1000')));
  for (const format of ['csv','json','html','sarif']) {
    const body = renderReport(report, format);
    assert.match(body, /DECLARED_ONLY_UNVERIFIED/);
    assert.match(body, /org.example:lib999:1.0/);
    assert.doesNotMatch(body, /org.example:lib1000:/);
  }
});

const scan = {
  schemaVersion: 1, command: 'scan', inputSha256: 'ab'.repeat(32), classes: 2,
  changedClasses: 1, eligible: false, linkagePassed: null,
  mappings: ['javax.servlet -> jakarta.servlet'],
  blockers: ['<script>alert("x")</script>', ' \t=1+1', '@CMD', '+2', '-9', 'x, "quoted"\r\n=bad', '\u202e{0}']
};

test('Offline exports: escape HTML and spreadsheet formulas; JSON preserves exact input', () => {
  const html = renderReport(scan, 'html');
  assert.match(html, /default-src 'none'/);
  assert.match(html, /&lt;script&gt;/);
  assert.doesNotMatch(html, /<script|<style|<link|<img|<iframe|https?:/i);
  const csv = renderReport(scan, 'csv');
  assert.match(csv, /"'  =1\+1"/);
  for (const formula of ['@CMD','+2','-9']) assert.ok(csv.includes('"' + "'" + formula + '"'));
  assert.ok(csv.includes('"x, ""quoted""  =bad"'));
  assert.doesNotMatch(csv, /\t|\u202e/);
  assert.deepEqual(JSON.parse(renderReport(scan, 'json')), scan);
  assert.throws(() => renderReport(scan, 'other'));
});

test('SARIF 2.1.0 rules resolve, blockers are errors, no invented source locations', () => {
  const sarif = JSON.parse(renderReport(scan, 'sarif'));
  assert.equal(sarif.version,'2.1.0');
  const [run] = sarif.runs;
  assert.equal(run.results.length, scan.mappings.length + scan.blockers.length);
  assert.equal(run.properties.inputSha256, scan.inputSha256);
  assert.equal(run.properties.linkage,'not verified');
  for (const item of run.results) {
    assert.ok(run.tool.driver.rules.some(rule => rule.id === item.ruleId));
    assert.equal(item.level, item.ruleId === 'JB.Blocker' ? 'error' : 'note');
    assert.equal(item.locations, undefined);
  }
  assert.equal(run.results.at(-1).message.text, 'Blocker:  {{0}}');
});

test('Gradle accepts formatted Kotlin literals, excluding nested plugin scopes and method calls', () => {
  const kts = [
    'plugins { id("java") }',
    'dependencies',
    '{',
    '  api(',
    '    "org.example:sample:1.5",',
    '  )',
    '  implementation(project(":sub"))',
    '  constraints { api("not:added:1") }',
    '}',
    'plugin.dependencies { api("not:local:1") }'
  ];
  assert.deepEqual(inspect(kts.join('\r\n'), 'build.gradle.kts').dependencies, ['org.example:sample:1.5']);
});
