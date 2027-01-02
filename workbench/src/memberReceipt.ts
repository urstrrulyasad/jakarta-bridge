// The workbench previews local CLI output; it never recomputes or trusts a verdict.
import {fields,findings,maxComparisonBytes,preview,rejectAmbiguousKeys} from './comparison.ts';

const scope='direct public declarations on explicitly supplied non-platform, non-Jakarta owners';
const noMatch='No selected companion member references inspected; companion compatibility unknown';

function check(ok:unknown):asserts ok {
  if (!ok) throw new Error('Invalid selected member receipt');
}

function digest(v:unknown): asserts v is string {
  check(typeof v==='string' && /^[a-f0-9]{64}$/.test(v));
}

type Migration = {input:string;classpath:string[];output:string|null};

export function parseMemberReceipt(bytes:ArrayBuffer) {
  check(bytes.byteLength<=maxComparisonBytes);
  const text=new TextDecoder('utf-8',{fatal:true}).decode(bytes);
  rejectAmbiguousKeys(text);
  const data:unknown=JSON.parse(text);
  check(data && typeof data==='object' && !Array.isArray(data));
  const command=(data as Record<string,unknown>).command;
  const targetMigration=command==='migrate-target-members';
  const migration=command==='migrate-members' || targetMigration;
  const targeted=command==='verify-target-members' || targetMigration;
  const hasOutput=Object.hasOwn(data,'outputSha256');
  fields(data,'schemaVersion command selectedMemberCheckPassed selectedReferences unselectedReferences scope missing'
    +(migration?' inputSha256 classpathSha256'+(hasOutput?' outputSha256':''):'')
    +(targeted?' targetJava':''));
  check(data.schemaVersion===1 && (migration || targeted || data.command==='verify-members') && data.scope===scope);
  if(targeted) check(data.targetJava===17 || data.targetJava===21);
  const selected=data.selectedReferences, outside=data.unselectedReferences;
  check(typeof selected==='number' && Number.isInteger(selected) && selected>=0);
  check(typeof outside==='number' && Number.isInteger(outside) && outside>=0);
  // Same distinct-member budget as LinkageVerifier, including unselected owners.
  check(selected+outside<=50_000);
  const missing=findings(data.missing);
  check(missing.includes(noMatch)===(selected===0));
  const passed=selected>0 && missing.length===0;
  check(data.selectedMemberCheckPassed===passed);
  let receipt:Migration|undefined;
  if(migration) {
    check(hasOutput===passed);
    digest(data.inputSha256);
    const cp=data.classpathSha256;
    check(Array.isArray(cp) && cp.length>=1 && cp.length<=256);
    const seen=new Set<string>([data.inputSha256]);
    const classpath:string[]=[];
    for(const value of cp) {
      digest(value);
      check(!seen.has(value));
      seen.add(value);
      classpath.push(value);
    }
    let output:string|null=null;
    if(hasOutput) {
      digest(data.outputSha256);
      output=data.outputSha256;
    }
    receipt={input:data.inputSha256,classpath,output};
  }
  return {passed,selected,outside,missing:preview(missing),...(receipt?{receipt}:{}),...(targeted?{targetJava:data.targetJava as 17|21}:{})};
}
