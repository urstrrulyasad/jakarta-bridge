import {useEffect, useRef, useState} from 'react';
import {maxComparisonBytes,parseComparison} from './comparison';
import {parseMemberReceipt} from './memberReceipt';

type Preview = ReturnType<typeof parseComparison>;
function Group({title,group}:{title:string;group:Preview['common']}) {
  return <section className={'findings'+(group.count?' warn':'')}>
    <h3>{title} <span>{group.count}</span></h3>
    {group.count===0 ? <p className="sub">None reported.</p> :
      <ul>{group.visible.map((item,i)=><li key={i}><bdi>{item}</bdi></li>)}</ul>}
    {group.count>group.visible.length && <p className="sub">
      Showing first {group.visible.length} of {group.count}. Review the original JSON for the complete findings.
    </p>}
  </section>;
}

function Target({name,target}:{name:string;target:Preview['left']}) {
  return <div className="comparison-target">
    <h3>{name} target</h3>
    <p className={target.passed?'comparison-pass':'comparison-fail'}>
      Reported static linkage {target.passed?'pass':'fail'}
    </p>
    <p>{target.jars} API JARs · {target.missing} findings</p>
  </div>;
}

function useLocalPreview<T>(parse:(bytes:ArrayBuffer)=>T) {
  const [result,setResult] = useState<T>();
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState(false);
  const reader = useRef<FileReader|null>(null);

  // Abandon the in-memory preview and pending local read when Dashboard
  // unmounts (including successful sign-out and session expiration).
  function cancel() {
    const current = reader.current;
    reader.current = null;
    if (current) {
      current.onload = current.onerror = current.onabort = null;
      if (current.readyState===FileReader.LOADING) current.abort();
    }
  }
  useEffect(()=>()=>cancel(),[]);

  function clear() {
    cancel();
    setResult(undefined);
    setBusy(false);
    setError(false);
  }

  function read(file: File) {
    clear();
    if (file.size>maxComparisonBytes) {
      setError(true);
      return;
    }
    setBusy(true);
    const current = new FileReader();
    reader.current = current;
    const fail = () => {
      if (reader.current!==current) return;
      cancel();
      setBusy(false);
      setError(true);
    };
    current.onload = () => {
      if (reader.current!==current) return;
      try {
        if (!(current.result instanceof ArrayBuffer)) throw new Error();
        const preview = parse(current.result);
        cancel();
        setResult(preview);
        setBusy(false);
      } catch {
        fail();
      }
    };
    current.onerror = current.onabort = fail;
    try {current.readAsArrayBuffer(file);}
    catch {fail();}
  }

  return {result,busy,error,clear,read};
}

export function ComparisonReview() {
  const {result,busy,error,clear,read}=useLocalPreview(parseComparison);
  return <details className="panel comparison">
    <summary>Review a CLI target comparison</summary>
    <p>Choose JSON from <code>compare-targets … --json</code> (v1, up to 2 MiB).
      Local preview only. Nothing is uploaded, saved or reverified.</p>
    <input type="file" aria-label="Choose target comparison JSON" disabled={busy} accept=".json,application/json"
      onChange={event=>{
        const file=event.currentTarget.files?.[0];
        event.currentTarget.value='';
        if (file) read(file);
      }}/>
    {busy && <p role="status">Reading comparison… <button className="btn" onClick={clear}>Cancel</button></p>}
    {error && <p role="alert">Cannot read this comparison. Check its format and size.</p>}
    {result && <>
      <button className="btn" onClick={clear}>Clear comparison</button>
      <div className={'verdict'+(!result.passed?' warn':'')} role="status">
        <div>
          <h3>{result.passed?'Both targets report static linkage pass':'At least one target reports static linkage failure'}</h3>
          <p>Imported findings only. The workbench has not verified these results.
            No fallback, migration approval or runtime certification.</p>
        </div>
      </div>
      <div className="comparison-targets">
        <Target name="Left" target={result.left}/>
        <Target name="Right" target={result.right}/>
      </div>
      <p className="sub comparison-overlap">{result.sharedJars} shared API JAR digests;
        {' '}{result.left.jars-result.sharedJars} left only, {result.right.jars-result.sharedJars} right only.
        Target classpaths remain independent.</p>
      <Group title="Only left findings" group={result.onlyLeft}/>
      <Group title="Only right findings" group={result.onlyRight}/>
      <Group title="Common findings" group={result.common}/>
    </>}
  </details>;
}

export function MemberReview() {
  const {result,busy,error,clear,read}=useLocalPreview(parseMemberReceipt);
  return <details className="panel member-review">
    <summary>Review selected companion members</summary>
    <p>Choose JSON from <code>verify-members … --json</code>, <code>verify-target-members … --json</code>, <code>migrate-members … --json</code> or <code>migrate-target-members … --json</code> (v1, up to 2 MiB).
      Local preview only. Nothing is uploaded, saved or reverified.</p>
    <input type="file" aria-label="Choose companion member JSON" disabled={busy} accept=".json,application/json"
      onChange={event=>{
        const file=event.currentTarget.files?.[0];
        event.currentTarget.value='';
        if (file) read(file);
      }}/>
    {busy && <p role="status">Reading member report… <button className="btn" onClick={clear}>Cancel</button></p>}
    {error && <p role="alert">Cannot read this member report. Check its format and size.</p>}
    {result && <>
      <button className="btn" onClick={clear}>Clear member report</button>
      <div className={'verdict'+(!result.passed?' warn':'')} role="status">
        <div>
          <h3>{!result.selected?'No matching references: compatibility unknown':
            result.passed?'Reported pass for selected checks only':'Reported failure or unproven declaration'}</h3>
          <p>Selected references: {result.selected} · Outside supplied companions: {result.outside}</p>
          <p>Only Jakarta checks and direct public declarations on supplied companion owners.
            Not full JVM linkage, migration approval or runtime certification.</p>
          {result.outside>0 && <p className="comparison-fail">Review omitted owners against the intended classpath.</p>}
        </div>
      </div>
      {result.targetJava && <p className="sub">Reported target Java {result.targetJava} (matching local CLI runtime; not runtime certification).</p>}
      {result.receipt && <section className="comparison-target">
        <h3>{result.receipt.output?'CLI reports candidate published':'CLI reports no output published'}</h3>
        <p>Unverified declared digests. No archives or publication were independently checked by the workbench.</p>
        <p>Input SHA-256: <code>{result.receipt.input}</code></p>
        {result.receipt.output && <p>Output SHA-256: <code>{result.receipt.output}</code></p>}
        <details><summary>Classpath SHA-256 in supplied order ({result.receipt.classpath.length})</summary>
          <ol>{result.receipt.classpath.map((hash,i)=><li key={i}><code>{hash}</code></li>)}</ol>
        </details>
      </section>}
      <Group title="Reported findings" group={result.missing}/>
    </>}
  </details>;
}
