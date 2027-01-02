// The workbench previews local CLI output; it never recomputes or trusts a verdict.
import {fields,findings,maxComparisonBytes,preview,rejectAmbiguousKeys} from './comparison.ts';

const scope='direct public declarations on explicitly supplied non-platform, non-Jakarta owners';
const noMatch='No selected companion member references inspected; companion compatibility unknown';

function check(ok:unknown):asserts ok {
  if (!ok) throw new Error('Invalid selected member receipt');
}

export function parseMemberReceipt(bytes:ArrayBuffer) {
  check(bytes.byteLength<=maxComparisonBytes);
  const text=new TextDecoder('utf-8',{fatal:true}).decode(bytes);
  rejectAmbiguousKeys(text);
  const data:unknown=JSON.parse(text);
  fields(data,'schemaVersion command selectedMemberCheckPassed selectedReferences unselectedReferences scope missing');
  check(data.schemaVersion===1 && data.command==='verify-members' && data.scope===scope);
  const selected=data.selectedReferences, outside=data.unselectedReferences;
  check(typeof selected==='number' && Number.isInteger(selected) && selected>=0);
  check(typeof outside==='number' && Number.isInteger(outside) && outside>=0);
  // Same distinct-member budget as LinkageVerifier, including unselected owners.
  check(selected+outside<=50_000);
  const missing=findings(data.missing);
  check(missing.includes(noMatch)===(selected===0));
  const passed=selected>0 && missing.length===0;
  check(data.selectedMemberCheckPassed===passed);
  return {passed,selected,outside,missing:preview(missing)};
}
