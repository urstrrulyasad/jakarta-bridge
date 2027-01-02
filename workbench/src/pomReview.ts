// Local, untrusted CLI receipt. Never use it to approve a migration or act on a dependency.
import {rejectAmbiguousKeys} from './comparison.ts';

export const maxPomReviewBytes = 2 * 1024 * 1024;
export const maxDescriptors = 32;
export const maxReferences = 512;
export const maxVisibleRows = 100;
export const maxBlockers = 4096;
const maxLocation = 2048;
const maxBlockerLength = 4096;
const missing = '(not declared or ambiguous)';
const nonliteral = '(nonliteral; not resolved)';
const unresolvedGuidance = 'Review nonliteral or ambiguous coordinates; no expressions evaluated';
const metadataGuidance = 'Review literal legacy-looking metadata; no value exported';
const exclusionGuidance = 'Review exclusion against the intended resolved graph; do not automatically replace it';
const genericGuidance = 'Review declared coordinate and target requirements; no replacement inferred';
const servletGuidance = 'Review jakarta.servlet:jakarta.servlet-api against the intended container/API version';
const mailGuidance = 'Review Jakarta Mail API and compatible implementation together; no provider version inferred';
const unsupportedPath = 'Unsupported POM path or size';
const malformed = 'Unsupported or malformed POM XML; inspect manually without loading the build';
const unclassified = 'Mapped legacy text remains; locate comments or unclassified metadata manually';

const kinds = ['declared_dependency','managed_dependency','plugin_dependency','exclusion','legacy_metadata'] as const;
type Kind = typeof kinds[number];
export const pomGroups = ['Provided declarations','Test-only declarations','Other declared dependencies',
  'Dependency management','Plugin dependencies','Exclusions','Other legacy-looking metadata'] as const;
type GroupName = typeof pomGroups[number];

type Row = {location:string; groupId:string|null; artifactId:string|null; version:string|null;
  scope:string|null; unresolved:boolean; guidance:string};
type Group = {name:GroupName; count:number; visible:Row[]};
type Descriptor = {entry:string; inspected:boolean; mappedLegacyText:boolean; issue:string|null;
  referenceCount:number; unresolved:number; groups:Group[]};

function check(ok: unknown): asserts ok {
  if (!ok) throw new Error('Invalid POM review');
}
function fields(value: unknown, keys: string): asserts value is Record<string,unknown> {
  check(value && typeof value==='object' && !Array.isArray(value));
  const names=keys.split(' ');
  check(Object.keys(value).length===names.length && names.every(k=>Object.hasOwn(value,k)));
}
function clean(value: string) {
  return value.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu,'�');
}
function literal(value: unknown): value is string {
  return typeof value==='string' && /^[A-Za-z0-9_.+-]{1,120}$/.test(value);
}
function fieldValue(value: unknown): asserts value is string {
  check(literal(value) || value===missing || value===nonliteral);
}
function entryPath(value: unknown): asserts value is string {
  check(typeof value==='string' && value.length<=1024 && value.startsWith('META-INF/maven/')
    && value.endsWith('/pom.xml') && !/[\\:\p{Cc}]/u.test(value)
    && value.split('/').every(part=>part && part!=='.' && part!=='..'));
}
function location(value: unknown): string {
  check(typeof value==='string' && value.length<=maxLocation);
  const parts=value.split('/');
  check(parts[0]==='project' && parts.length<=17);
  const shape=['project'];
  for (const [index,part] of parts.slice(1).entries()) {
    if (part.startsWith('@')) {
      check(index===parts.length-2 && /^@(?:[A-Za-z0-9_.-]{1,80}|<other>)$/.test(part));
      shape.push(part);
    } else {
      const match=/^([A-Za-z0-9_.-]{1,80}|<other>)\[([1-9]\d{0,4})\]$/.exec(part);
      check(match && Number(match[2])<=20000);
      shape.push(match[1]);
    }
  }
  return shape.join('/');
}
function expectedGuidance(kind:Kind, group:string, artifact:string, unresolved:boolean) {
  if (unresolved) return unresolvedGuidance;
  if (kind==='exclusion') return exclusionGuidance;
  switch (group+':'+artifact) {
    case 'javax.servlet:servlet-api': case 'javax.servlet:javax.servlet-api': return servletGuidance;
    case 'com.sun.mail:javax.mail': case 'javax.mail:mail': case 'javax.mail:javax.mail-api': return mailGuidance;
    default: return genericGuidance;
  }
}
function groupFor(kind:Kind, scope:string|null): GroupName {
  switch (kind) {
    case 'declared_dependency':
      return scope==='provided'?'Provided declarations':scope==='test'?'Test-only declarations':'Other declared dependencies';
    case 'managed_dependency': return 'Dependency management';
    case 'plugin_dependency': return 'Plugin dependencies';
    case 'exclusion': return 'Exclusions';
    case 'legacy_metadata': return 'Other legacy-looking metadata';
  }
}
function parseReference(value:unknown): {name:GroupName;row:Row} {
  fields(value,'location kind groupId artifactId declaredVersion declaredScope guidance');
  const shape=location(value.location);
  check(kinds.includes(value.kind as Kind));
  const kind=value.kind as Kind;
  if(kind==='legacy_metadata') {
    check(value.groupId===null && value.artifactId===null && value.declaredVersion===null
      && value.declaredScope===null && value.guidance===metadataGuidance);
    return {name:groupFor(kind,null),row:{location:value.location as string,groupId:null,artifactId:null,
      version:null,scope:null,unresolved:false,guidance:metadataGuidance}};
  }
  const dependency=/^project\/(?:profiles\/profile\/)?(?:dependencyManagement\/)?dependencies\/dependency$/;
  const plugin=/^project\/(?:profiles\/profile\/)?build\/(?:pluginManagement\/)?plugins\/plugin\/dependencies\/dependency$/;
  if(kind==='declared_dependency') check(dependency.test(shape) && !shape.includes('/dependencyManagement/'));
  if(kind==='managed_dependency') check(dependency.test(shape) && shape.includes('/dependencyManagement/'));
  if(kind==='plugin_dependency') check(plugin.test(shape));
  if(kind==='exclusion') {
    check(shape.endsWith('/exclusions/exclusion'));
    const parent=shape.slice(0,-'/exclusions/exclusion'.length);
    check(dependency.test(parent) || plugin.test(parent));
  }
  fieldValue(value.groupId);
  fieldValue(value.artifactId);
  fieldValue(value.declaredVersion);
  fieldValue(value.declaredScope);
  const unresolved=!literal(value.groupId)||!literal(value.artifactId);
  const guidance=expectedGuidance(kind,value.groupId,value.artifactId,unresolved);
  check(value.guidance===guidance);
  return {name:groupFor(kind,value.declaredScope),row:{location:value.location as string,
    groupId:value.groupId,artifactId:value.artifactId,version:value.declaredVersion,
    scope:value.declaredScope,unresolved,guidance}};
}

export function parsePomReview(bytes:ArrayBuffer) {
  check(bytes.byteLength<=maxPomReviewBytes);
  const text=new TextDecoder('utf-8',{fatal:true}).decode(bytes);
  rejectAmbiguousKeys(text);
  const data:unknown=JSON.parse(text);
  fields(data,'schemaVersion command needsReview complete inputSha256 archiveBlockers descriptors');
  check(data.schemaVersion===1 && data.command==='pom-review' && data.needsReview===true
    && typeof data.complete==='boolean' && typeof data.inputSha256==='string' && /^[a-f0-9]{64}$/.test(data.inputSha256));
  check(Array.isArray(data.archiveBlockers) && data.archiveBlockers.length<=maxBlockers);
  const blockers:string[]=[];
  let previous='';
  for(const finding of data.archiveBlockers) {
    check(typeof finding==='string' && finding.trim().length>0 && finding.length<=maxBlockerLength && previous<finding);
    previous=finding;
    if(blockers.length<maxVisibleRows) blockers.push(clean(finding));
  }
  check(Array.isArray(data.descriptors) && data.descriptors.length<=maxDescriptors);
  let referenceCount=0, retained=0, unresolved=0;
  const seen=new Set<string>();
  const descriptors:Descriptor[]=data.descriptors.map((descriptor:unknown)=>{
    fields(descriptor,'entry inspected mappedLegacyText issue references');
    entryPath(descriptor.entry);
    check(!seen.has(descriptor.entry));
    seen.add(descriptor.entry);
    check(typeof descriptor.inspected==='boolean' && typeof descriptor.mappedLegacyText==='boolean'
      && Array.isArray(descriptor.references));
    const count=descriptor.references.length;
    referenceCount+=count;
    check(referenceCount<=maxReferences);
    const validPath=/^META-INF\/maven\/[A-Za-z0-9_.-]{1,120}\/[A-Za-z0-9_.-]{1,120}\/pom\.xml$/.test(descriptor.entry);
    if(descriptor.inspected) {
      check(validPath && descriptor.issue===(descriptor.mappedLegacyText && count===0?unclassified:null));
    } else {
      check(count===0 && (descriptor.issue===unsupportedPath || (validPath && descriptor.issue===malformed)));
    }
    const groups:Group[]=pomGroups.map(name=>({name,count:0,visible:[]}));
    let unresolvedCount=0;
    for(const value of descriptor.references) {
      const {name,row}=parseReference(value);
      const group=groups.find(g=>g.name===name)!;
      group.count++;
      if(row.unresolved) unresolvedCount++;
      if(retained<maxVisibleRows) {
        group.visible.push(row);
        retained++;
      }
    }
    unresolved+=unresolvedCount;
    return {entry:clean(descriptor.entry),inspected:descriptor.inspected,mappedLegacyText:descriptor.mappedLegacyText,
      issue:descriptor.issue as string|null,referenceCount:count,unresolved:unresolvedCount,
      groups:groups.filter(g=>g.count>0)};
  });
  check(data.complete===descriptors.every(d=>d.inspected));
  return {complete:data.complete,descriptors,referenceCount,unresolved,
    blockerCount:data.archiveBlockers.length,blockers,visibleRows:retained};
}
