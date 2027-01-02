import {useEffect, useRef, useState} from 'react';
import {maxPomReviewBytes, parsePomReview} from './pomReview';

type Preview=ReturnType<typeof parsePomReview>;
type Descriptor=Preview['descriptors'][number];

function DescriptorReview({descriptor,index}:{descriptor:Descriptor;index:number}) {
  return <section className="pom-descriptor">
    <h3>POM {index+1} · {descriptor.inspected?'Parsed receipt':'Not inspected'}</h3>
    <p className="pom-entry"><bdi>{descriptor.entry}</bdi></p>
    {descriptor.mappedLegacyText && <p className="pom-warning">Reported mapped legacy text in this metadata.</p>}
    {descriptor.issue && <p className="pom-warning" role="note">{descriptor.issue}</p>}
    <p className="sub">{descriptor.referenceCount} references · {descriptor.unresolved} unresolved coordinates</p>
    {descriptor.inspected && descriptor.referenceCount===0 &&
      <p>No references reported. This is not migration approval.</p>}
    {descriptor.groups.map(group=><section className="findings warn" key={group.name}>
      <h4>{group.name} <span>({group.count})</span></h4>
      {group.name==='Provided declarations' && <p className="sub">Declared provided scope; review the actual container or application API.</p>}
      {group.name==='Test-only declarations' && <p className="sub">Declared test scope; not evidence of production linkage.</p>}
      {group.name==='Dependency management' && <p className="sub">A managed declaration does not prove that this dependency is present.</p>}
      {group.name==='Plugin dependencies' && <p className="sub">Build-side declaration only; no application classpath inference.</p>}
      {group.name==='Exclusions' && <p className="sub">Review in the intended resolved graph, not as a dependency replacement.</p>}
      {group.visible.length>0 && <ul>
        {group.visible.map((row,i)=><li key={i}>
          {row.groupId!==null && <>
            <strong><bdi>{row.groupId}:{row.artifactId}</bdi></strong>
            {row.unresolved && <p className="pom-warning">Unresolved or ambiguous coordinate</p>}
            <p>Declared version: <bdi>{row.version}</bdi></p>
            <p>Declared scope: <bdi>{row.scope}</bdi></p>
          </>}
          <p className="sub"><bdi>{row.location}</bdi></p>
          <p>{row.guidance}.</p>
        </li>)}
      </ul>}
      {group.count>group.visible.length && <p className="sub">Showing {group.visible.length} of {group.count}.
        Review the original JSON locally for the remaining references.</p>}
    </section>)}
  </section>;
}

export function PomReview() {
  const [result,setResult]=useState<Preview>();
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState(false);
  const reader=useRef<FileReader|null>(null);

  function cancel() {
    const pending=reader.current;
    reader.current=null;
    if(pending) {
      pending.onload=pending.onerror=pending.onabort=null;
      if(pending.readyState===FileReader.LOADING) pending.abort();
    }
  }
  useEffect(()=>()=>cancel(),[]);
  function clear() {
    cancel();
    setResult(undefined);
    setBusy(false);
    setError(false);
  }
  function read(file:File) {
    clear();
    if(file.size>maxPomReviewBytes) {setError(true);return;}
    setBusy(true);
    const current=new FileReader();
    reader.current=current;
    const fail=()=>{
      if(reader.current!==current) return;
      cancel();
      setBusy(false);
      setError(true);
    };
    current.onload=()=>{
      if(reader.current!==current) return;
      try {
        if(!(current.result instanceof ArrayBuffer)) throw new Error();
        const preview=parsePomReview(current.result);
        cancel();
        setResult(preview);
        setBusy(false);
      } catch {fail();}
    };
    current.onerror=current.onabort=fail;
    try {current.readAsArrayBuffer(file);} catch {fail();}
  }

  return <details className="panel pom-review">
    <summary>Review embedded Maven POM findings</summary>
    <p>Choose a JSON receipt from the locally built CLI, <code>pom-review … --json</code> (v1, up to 2 MiB).
      Nothing is uploaded, stored, executed, or reverified.</p>
    <input type="file" aria-label="Choose embedded Maven review JSON" accept=".json,application/json" disabled={busy}
      onChange={event=>{
        const file=event.currentTarget.files?.[0];
        event.currentTarget.value='';
        if(file) read(file);
      }}/>
    {busy && <p role="status">Reading POM findings… <button className="btn" onClick={clear}>Cancel</button></p>}
    {error && <p role="alert">Cannot read this POM review. Check its format and size.</p>}
    {result && <div className="pom-preview">
      <button className="btn" onClick={clear}>Clear POM review</button>
      <div className="verdict warn" role="status">
        <div>
          <h3>{result.complete?'Manual review required':'Incomplete POM inspection — manual review required'}</h3>
          <p>Imported declarations, not effective Maven dependencies. Parsing completeness does not imply migration approval,
            verified linkage or runtime compatibility. The original archive blockers remain in force.</p>
        </div>
      </div>
      <p className="sub">{result.descriptors.length} POM descriptors · {result.referenceCount} references ·
        {' '}{result.unresolved} unresolved coordinates · {result.blockerCount} reported archive blockers</p>
      {result.referenceCount>result.visibleRows && <p className="sub">Showing up to {result.visibleRows} references across descriptors.
        Review the complete original JSON locally.</p>}
      <section className="findings warn">
        <h3>Reported archive blockers <span>{result.blockerCount}</span></h3>
        {result.blockerCount===0?<p>No archive blockers reported. This is not approval.</p>:
          <ul>{result.blockers.map((blocker,i)=><li key={i}><bdi>{blocker}</bdi></li>)}</ul>}
        {result.blockerCount>result.blockers.length && <p className="sub">Showing first {result.blockers.length} of {result.blockerCount}.</p>}
      </section>
      {result.descriptors.length===0 && <p>No embedded Maven POM entries reported.</p>}
      {result.descriptors.map((descriptor,index)=><DescriptorReview key={index} descriptor={descriptor} index={index}/>)}
    </div>}
  </details>;
}
