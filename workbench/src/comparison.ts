// A comparison is untrusted local CLI JSON, not verified by the workbench.
// Keep file names, digests and undisplayed findings out of preview state.
export const maxComparisonBytes = 2 * 1024 * 1024;
export const maxFindings = 4096;
export const maxFindingLength = 4096;
export const maxVisibleFindings = 100;

function check(ok: unknown): asserts ok {
  if (!ok) throw new Error('Invalid target comparison');
}

export function fields(value: unknown, keys: string): asserts value is Record<string, unknown> {
  check(value && typeof value === 'object' && !Array.isArray(value));
  const names = keys.split(' ');
  check(Object.keys(value).length === names.length && names.every(k => Object.hasOwn(value,k)));
}

// JSON.parse accepts duplicate object keys, which could make the reported
// outcome ambiguous. Inspect property tokens (including escaped spellings)
// and bound nesting before ordinary JSON parsing checks the full grammar.
export function rejectAmbiguousKeys(text: string) {
  const containers: (Set<string>|null)[]=[];
  for (let i=0;i<text.length;i++) {
    const ch=text[i];
    if (ch==='{' || ch==='[') {
      check(containers.length<8);
      containers.push(ch==='{'?new Set<string>():null);
    } else if (ch==='}' || ch===']') {
      containers.pop();
    } else if (ch==='"') {
      const start=i;
      for (i++;i<text.length && text[i]!=='"';i++) {
        if (text[i]==='\\') i++;
      }
      check(i<text.length);
      let next=i+1;
      while (next<text.length && /[ \t\r\n]/.test(text[next])) next++;
      if (text[next]===':') {
        const keys=containers.at(-1);
        check(keys instanceof Set);
        const key: unknown=JSON.parse(text.slice(start,i+1));
        check(typeof key==='string' && !keys.has(key));
        keys.add(key);
      }
    }
  }
}

function digest(value: unknown): asserts value is string {
  check(typeof value === 'string' && /^[a-f0-9]{64}$/.test(value));
}

// CLI emits TreeSet order (UTF-16 lexicographic), with no duplicates.
export function findings(value: unknown): string[] {
  check(Array.isArray(value) && value.length <= maxFindings);
  const result: string[]=[];
  for (const item of value) {
    check(typeof item === 'string' && item.trim().length > 0 && item.length <= maxFindingLength);
    check(result.length === 0 || result[result.length-1] < item);
    result.push(item);
  }
  return result;
}

function target(value: unknown, input: string) {
  fields(value, 'classpathSha256 linkagePassed missing');
  check(Array.isArray(value.classpathSha256) && value.classpathSha256.length >= 1 && value.classpathSha256.length <= 256);
  const jars = new Set<string>();
  for (const hash of value.classpathSha256) {
    digest(hash);
    check(hash !== input && !jars.has(hash));
    jars.add(hash);
  }
  const missing = findings(value.missing);
  const passed = missing.length === 0;
  check(value.linkagePassed === passed);
  return {jars, missing, passed};
}

function equal(left: string[], right: string[]) {
  check(left.length === right.length && left.every((item,i)=>item===right[i]));
}

export function preview(rows: string[]) {
  return {count: rows.length, visible: rows.slice(0,maxVisibleFindings)
    .map(item => item.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu,'�'))};
}

export function parseComparison(bytes: ArrayBuffer) {
  check(bytes.byteLength <= maxComparisonBytes);
  const text=new TextDecoder('utf-8',{fatal:true}).decode(bytes);
  rejectAmbiguousKeys(text);
  const data: unknown = JSON.parse(text);
  fields(data,'schemaVersion command inputSha256 linkagePassed left right onlyLeft onlyRight common');
  check(data.schemaVersion === 1 && data.command === 'compare-targets');
  digest(data.inputSha256);
  const left = target(data.left,data.inputSha256);
  const right = target(data.right,data.inputSha256);
  const passed = left.passed && right.passed;
  check(data.linkagePassed === passed);
  const lset = new Set(left.missing);
  const rset = new Set(right.missing);
  const onlyLeft = left.missing.filter(item=>!rset.has(item));
  const onlyRight = right.missing.filter(item=>!lset.has(item));
  const common = left.missing.filter(item=>rset.has(item));
  equal(onlyLeft,findings(data.onlyLeft));
  equal(onlyRight,findings(data.onlyRight));
  equal(common,findings(data.common));
  const sharedJars = [...left.jars].filter(hash=>right.jars.has(hash)).length;
  return {passed, sharedJars,
    left:{passed:left.passed, jars:left.jars.size, missing:left.missing.length},
    right:{passed:right.passed, jars:right.jars.size, missing:right.missing.length},
    onlyLeft:preview(onlyLeft), onlyRight:preview(onlyRight), common:preview(common)};
}
