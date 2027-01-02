import { createHash } from 'node:crypto';

// This is a literal inventory, not an XML resolver or a Groovy/Kotlin evaluator.
const literal = /^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,199}$/;
const limit = 256 * 1024;
function invalid() {
  throw new TypeError('Unsupported or malformed build manifest');
}

function pom(text, add) {
  const stack = [];
  let root = false;
  let row;
  // Anchored, contiguous tokens. Reject declarations (including DTDs), unsupported
  // syntax and unbalanced tags instead of searching arbitrary XML for coordinates.
  const tag = /<(\/?)([\w.-]+)((?:\s+[\w:.-]+\s*=\s*(?:"[^"<]*"|'[^'<]*'))*)\s*(\/?)>/y;
  const path = 'project/dependencies/dependency';
  for (let i = 0; i < text.length;) {
    if (text.startsWith('<!--', i)) {
      const end = text.indexOf('--', i + 4);
      if (end < 0 || text[end + 2] !== '>') invalid();
      i = end + 3;
    } else if (i === 0 && text.startsWith('<?xml ', i)) {
      const end = text.indexOf('?>', i);
      if (end < 0) invalid();
      i = end + 2;
    } else if (text[i] !== '<' || text.startsWith('<![CDATA[', i)) {
      const cdata = text[i] === '<';
      let end = text.indexOf(cdata ? ']]>' : '<', i + 1);
      if (end < 0 && cdata) invalid();
      if (end < 0) end = text.length;
      const value = text.slice(i + (cdata ? 9 : 0), end);
      if (!stack.length && (cdata || value.trim())) invalid();
      if (row && stack.length === 4 && Object.hasOwn(row, stack[3])) {
        const field = stack[3];
        if (row[field].length + value.length > 512) invalid();
        row[field] += value;
      }
      i = end + (cdata ? 3 : 0);
    } else {
      tag.lastIndex = i;
      const match = tag.exec(text);
      if (!match) invalid();
      i = tag.lastIndex;
      const [, closing, name, attrs, empty] = match;
      if (!closing) {
        if (!stack.length) {
          if (root || name !== 'project') invalid();
          root = true;
        }
        if (stack.length >= 64) invalid();
        stack.push(name);
        if (stack.length === 3 && stack.join('/') === path) row = Object.create(null);
        if (row && stack.length === 4 && ['groupId','artifactId','version'].includes(name)) {
          if (Object.hasOwn(row, name)) invalid();
          row[name] = '';
        }
        if (row && stack.length === 5 && Object.hasOwn(row, stack[3])) invalid();
      } else if (attrs || empty) invalid();
      if (closing || empty) {
        if (stack.pop() !== name) invalid();
        if (row && stack.length === 2) {
          add(row.groupId?.trim(), row.artifactId?.trim(), row.version?.trim());
          row = undefined;
        }
      }
    }
  }
  if (!root || stack.length) invalid();
}

function gradle(text, kotlin, add) {
  // Keep quoted contents out of the grammar, including multiline string examples.
  // A slashy string or an unterminated comment is outside this tiny grammar.
  const tokens = [];
  const word = /[A-Za-z_]\w*/y;
  for (let i = 0; i < text.length;) {
    if (text.startsWith('//', i)) {
      while (i < text.length && !/[\r\n]/.test(text[i])) i++;
    } else if (text.startsWith('/*', i)) {
      let depth = 1;
      i += 2;
      while (depth && i < text.length) {
        if (text.startsWith('*/', i)) { depth--; i += 2; }
        else if (kotlin && text.startsWith('/*', i)) { depth++; i += 2; }
        else i++;
      }
      if (depth) invalid();
    } else if (text[i] === '"' || text[i] === "'") {
      const quote = text[i].repeat(text.startsWith(text[i].repeat(3), i) ? 3 : 1);
      i += quote.length;
      const start = i;
      while (i < text.length && !text.startsWith(quote, i)) {
        if (text[i] === '\\' && !(kotlin && quote.length === 3)) i++;
        i++;
      }
      if (i >= text.length) invalid();
      tokens.push({ string: quote.length === 1 ? text.slice(start, i) : '' });
      i += quote.length;
    } else if (text[i] === '/' || text[i] === '\\') {
      invalid();
    } else {
      word.lastIndex = i;
      const id = word.exec(text);
      if (id) { tokens.push(id[0]); i = word.lastIndex; }
      else {
        if (/[\r\n]/.test(text[i])) tokens.push('\n');
        else if (!/\s/.test(text[i])) tokens.push(text[i]);
        i++;
      }
    }
  }

  function skipLines(index) {
    while (tokens[index] === '\n') index++;
    return index;
  }
  let depth = 0, inBlock = false;
  const configuration = /^(?:[a-zA-Z_]\w*)?(?:implementation|api|compileOnly|runtimeOnly|annotationProcessor|compile|runtime|providedCompile|providedRuntime|kapt|ksp)$/i;
  for (let i = 0; i < tokens.length; i++) {
    const token = tokens[i];
    if (token === '{') {
      if (depth++ === 0) {
        let prev = i - 1;
        while (tokens[prev] === '\n') prev--;
        inBlock = tokens[prev] === 'dependencies' && (prev === 0 || ['\n',';','}'].includes(tokens[prev - 1]));
      }
    } else if (token === '}') {
      if (--depth < 0) invalid();
    } else if (depth === 1 && inBlock && typeof token === 'string' &&
               ['{',';','}','\n'].includes(tokens[i - 1]) && configuration.test(token)) {
      const call = tokens[i + 1] === '(';
      const j = call ? skipLines(i + 2) : i + 1;
      const value = tokens[j]?.string;
      if (!value) continue;
      let end = j + 1;
      if (call) {
        end = skipLines(end);
        if (kotlin && tokens[end] === ',') end = skipLines(end + 1);
        if (tokens[end++] !== ')') continue;
      }
      if (![';', '{', '}', '\n'].includes(tokens[end])) continue;
      const parts = value.split(':');
      if (parts.length === 2 || parts.length === 3) add(...parts);
    }
  }
  if (depth !== 0) invalid();
}

export function inspectManifest(name, buffer) {
  if (!(buffer instanceof Uint8Array) || !buffer.length || buffer.length > limit) invalid();
  const text = new TextDecoder('utf-8', { fatal: true }).decode(buffer);
  if (!text.trim() || /[\x00-\x08\x0b\x0c\x0e-\x1f]/.test(text)) invalid();
  const dependencies = new Set();
  const warnings = new Set(['Declared only. No build was run, dependencies resolved or compatibility verified.']);
  function add(group, artifact, version) {
    if (!group || !artifact || !literal.test(group) || !literal.test(artifact)) {
      warnings.add('Skipped coordinates without a literal group and artifact.');
      return;
    }
    const pinned = version && literal.test(version);
    if (!pinned) warnings.add('Missing or nonliteral versions are omitted.');
    const value = group + ':' + artifact + (pinned ? ':' + version : '');
    if (dependencies.has(value)) return;
    if (dependencies.size >= 1000) warnings.add('Only the first 1000 unique declarations are shown.');
    else dependencies.add(value);
  }
  if (name === 'pom.xml') {
    warnings.add('Project dependencies only; excludes profiles, plugins, parent and dependency management.');
    pom(text, add);
  } else if (name === 'build.gradle' || name === 'build.gradle.kts') {
    warnings.add('Common literal declarations in top-level dependencies blocks only; excludes aliases and expressions.');
    gradle(text, name.endsWith('.kts'), add);
  } else invalid();
  return {
    schemaVersion: 1, command: 'manifest', classification: 'DECLARED_ONLY_UNVERIFIED',
    inputSha256: createHash('sha256').update(buffer).digest('hex'),
    dependencies: [...dependencies], warnings: [...warnings], linkagePassed: null
  };
}

const clean = value => String(value).replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, ' ');
const html = value => clean(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;')
  .replaceAll('>', '&gt;').replaceAll('"', '&quot;').replaceAll("'", '&#39;');
function cell(value) {
  const text = clean(value);
  const safe = /^\s*[=+@\-＝＋＠－]/u.test(text) ? "'" + text : text;
  return '"' + safe.replaceAll('"', '""') + '"';
}

function entries(report) {
  const rows = [['Input SHA-256', report.inputSha256], ['Linkage', 'Not verified']];
  if (report.command === 'manifest') {
    rows.push(['Classification', report.classification]);
    for (const value of report.dependencies) rows.push(['Declaration', value]);
    for (const value of report.warnings) rows.push(['Limitation', value]);
  } else {
    rows.push(['Classes', report.classes], ['Migration candidates', report.changedClasses],
      ['Layout check', report.eligible ? 'No known blockers' : 'Manual review required']);
    for (const value of report.mappings) rows.push(['Mapping', value]);
    for (const value of report.blockers) rows.push(['Blocker', value]);
  }
  return rows;
}

function sarif(report, rows) {
  const levels = { Declaration: 'note', Limitation: 'note', Mapping: 'note', Blocker: 'error' };
  const rules = Object.keys(levels).map(name => ({ id: 'JB.' + name, name }));
  const results = [];
  const properties = { command: report.command, inputSha256: report.inputSha256, linkage: 'not verified' };
  for (const [label, value] of rows) {
    if (Object.hasOwn(levels, label)) {
      results.push({
        ruleId: 'JB.' + label, level: levels[label],
        message: { text: label + ': ' + clean(value).replace(/[{}]/g, '$&$&') }
      });
    } else properties[label] = value;
  }
  return JSON.stringify({
    version: '2.1.0',
    runs: [{ tool: { driver: { name: 'JakartaBridge', rules } }, properties, results }]
  }, null, 2);
}

export function renderReport(report, format) {
  if (!report || !['scan', 'manifest'].includes(report.command)) throw new TypeError('Unsupported report');
  if (format === 'json') return JSON.stringify(report, null, 2);
  const rows = entries(report);
  if (format === 'csv') {
    return [['Finding', 'Value'], ...rows].map(row => row.map(cell).join(',')).join('\r\n') + '\r\n';
  }
  if (format === 'sarif') return sarif(report, rows);
  if (format !== 'html') throw new TypeError('Unsupported report format');
  const title = report.command === 'scan' ? 'JAR inspection' : 'Declared dependencies';
  return [
    '<!doctype html><html lang="en"><head><meta charset="utf-8">',
    '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; base-uri \'none\'; form-action \'none\'">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    '<title>JakartaBridge · ' + title + '</title></head><body><main><h1>JakartaBridge · ' + title + '</h1>',
    '<p>Local static inspection only. This report does not establish runtime compatibility.</p>',
    '<table><thead><tr><th scope="col">Finding</th><th scope="col">Value</th></tr></thead><tbody>',
    ...rows.map(([label, value]) => '<tr><th scope="row">' + html(label) + '</th><td>' + html(value) + '</td></tr>'),
    '</tbody></table></main></body></html>'
  ].join('\n');
}
