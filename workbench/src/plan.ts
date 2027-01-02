// Keep file names, hashes, mapping text and class names out of UI state.
export const maxPlanBytes = 2 * 1024 * 1024;

function check(ok: unknown): asserts ok {
  if (!ok) throw new Error('Invalid migration plan');
}

function fields(value: unknown, keys: string): asserts value is Record<string, unknown> {
  check(value && typeof value === 'object' && !Array.isArray(value));
  const names = keys.split(' ');
  check(Object.keys(value).length === names.length && names.every(k => Object.hasOwn(value, k)));
}

function count(n: unknown): asserts n is number {
  check(typeof n === 'number' && Number.isSafeInteger(n) && n >= 0);
}

function strings(values: unknown) {
  check(Array.isArray(values) && values.every(v => typeof v === 'string' && v.length));
  return values.length;
}

export function parsePlan(bytes: ArrayBuffer) {
  check(bytes.byteLength <= maxPlanBytes);
  const data: unknown = JSON.parse(new TextDecoder('utf-8', {fatal:true}).decode(bytes));
  fields(data, 'schemaVersion command needsReview artifacts duplicateClasses');
  check(data.schemaVersion === 1 && data.command === 'plan');
  check(Array.isArray(data.artifacts) && data.artifacts.length >= 1 && data.artifacts.length <= 256);
  const rows = data.artifacts.map((item: unknown, i) => {
    fields(item, 'index action inputSha256 classes changedClasses mappings blockers');
    check(item.index === i+1 && typeof item.inputSha256 === 'string' && /^[a-f0-9]{64}$/.test(item.inputSha256));
    count(item.classes);
    count(item.changedClasses);
    check(item.changedClasses <= item.classes);
    const mappings = strings(item.mappings);
    const blockers = strings(item.blockers);
    const action = blockers ? 'REVIEW' : mappings ? 'MIGRATE' : 'NO_MAPPING';
    check(item.action === action);
    return {index:i+1, action, classes:item.classes, changed:item.changedClasses, mappings, blockers, duplicates:0};
  });
  check(Array.isArray(data.duplicateClasses));
  const seen = new Set<string>();
  for (const group of data.duplicateClasses as unknown[]) {
    fields(group, 'entry inputs');
    check(typeof group.entry === 'string' && group.entry.length && !seen.has(group.entry));
    seen.add(group.entry);
    check(Array.isArray(group.inputs) && group.inputs.length >= 2);
    let last = 0;
    for (const index of group.inputs) {
      count(index);
      check(index > last && index <= rows.length);
      const row = rows[index-1];
      check(++row.duplicates <= row.classes);
      last = index;
    }
  }
  const needsReview = seen.size > 0 || rows.some(r => r.blockers);
  check(needsReview === data.needsReview);
  return {rows, needsReview, duplicates:seen.size};
}
