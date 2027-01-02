import {useState} from 'react';
import {maxPlanBytes, parsePlan} from './plan';

export function PlanReview() {
  const [plan,setPlan] = useState<ReturnType<typeof parsePlan>>();
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState(false);

  async function read(file: File) {
    setBusy(true);
    setPlan(undefined);
    setError(false);
    try {
      if (file.size > maxPlanBytes) throw new Error();
      setPlan(parsePlan(await file.arrayBuffer()));
    } catch {
      setError(true);
    } finally {
      setBusy(false);
    }
  }

  return <details className="panel plan">
    <summary>Review a CLI migration plan</summary>
    <p>Choose JSON from <code>plan … --json</code> (v1, up to 2 MiB).
      Local preview only. Nothing is uploaded, saved or verified.</p>
    <input type="file" aria-label="Choose plan JSON" disabled={busy} accept=".json,application/json"
      onChange={e=>{
        const file=e.currentTarget.files?.[0];
        e.currentTarget.value='';
        if (file) void read(file);
      }}/>
    {busy && <p role="status">Reading plan…</p>}
    {error && <p role="alert">Cannot read this plan. Check its format and size.</p>}
    {plan && <>
      <button onClick={()=>setPlan(undefined)}>Clear plan</button>
      <p role="status">{plan.needsReview?'Manual review required':'No review flags'} · {plan.rows.length} inputs · Duplicate classes: {plan.duplicates}</p>
      <ol>{plan.rows.map(row=><li key={row.index}>
        <strong>{row.action}</strong> · Classes changed: {row.changed}/{row.classes} · Mappings: {row.mappings} · Blockers: {row.blockers} · Shared classes: {row.duplicates}
      </li>)}</ol>
    </>}
  </details>;
}
