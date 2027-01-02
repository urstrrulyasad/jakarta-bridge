import {PlanReview} from './PlanReview';
import {ComparisonReview, MemberReview} from './ComparisonReview';
import {PomReview} from './PomReviewPanel';
import {useCallback, useEffect, useRef, useState} from 'react';
import type {FormEvent} from 'react';
import {createRoot} from 'react-dom/client';
import {api, base, failure, jobPath} from './api';
import type {Job, Session} from './api';
import {Bridge, Icon, Mark} from './graphics';
import {Results, Tag, display, time} from './results';
import {Picker} from './picker';
import './styles.css';

function Login({onLogin,message}:{onLogin:(session:Session)=>void;message:string}) {
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState(message);
  async function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form=event.currentTarget;
    const token=String(new FormData(form).get('token')??'').trim();
    form.reset();
    if (!token) {setError('Enter an access token.');return;}
    setBusy(true);
    setError('');
    try {
      onLogin(await api<Session>('/session',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({token})}));
    } catch {
      setError('Sign-in failed. Check your token and the local service, then try again.');
      setBusy(false);
    }
  }
  return <main className="wrap signin">
    <div className="intro">
      <p className="label">Migration workbench</p>
      <h1>From <span>javax</span><br/>to <span>jakarta</span>.</h1>
      <p>Inspect dependencies, spot migration blockers and review namespace changes before updating your Java application.</p>
      <Bridge/>
    </div>
    <form onSubmit={submit} className="panel login" method="post" autoComplete="off">
      <span className="square"><Icon name="lock" size={23}/></span>
      <h2>Sign in to your workbench</h2>
      <p className="subtext">Use a reader or operator token from your local workbench server.</p>
      <label htmlFor="access-token">Access token</label>
      <input required id="access-token" name="token" type="password" placeholder="Paste access token" autoComplete="off"
        spellCheck={false} disabled={busy}/>
      {error && <p className="notice" role="alert"><Icon name="warning"/>{error}</p>}
      <button className="btn primary" disabled={busy}>{busy?'Signing in…':'Sign in'}<Icon name="arrow"/></button>
      <p className="sub"><Icon name="lock" size={15}/>Files are inspected on this machine. No external upload or dependency resolution.</p>
    </form>
  </main>;
}

function Dashboard({session,expired}:{session:Session;expired:()=>void}) {
  const [jobs,setJobs]=useState<Job[]>([]);
  const [job,setJob]=useState<Job|null>(null);
  const [loading,setLoading]=useState(true);
  const [sending,setSending]=useState(false);
  const [error,setError]=useState('');
  const request=useRef(0);
  const operator=session.role==='operator';
  const show=useCallback((result:Job)=>{
    setJob(result);
    setJobs(previous=>previous.some(item=>item.id===result.id)
      ? previous.map(item=>item.id===result.id?result:item) : [result,...previous]);
  },[]);

  const inspect=useCallback(async (id:string)=>{
    const generation=++request.current;
    setLoading(true);
    setError('');
    setJob(null);
    try {
      const result=await api<Job>(jobPath(id),{},expired);
      if (generation===request.current) show(result);
    } catch {
      if (generation===request.current) setError('Could not load this inspection. Refresh history to try again.');
    } finally {if (generation===request.current) setLoading(false);}
  },[expired,show]);

  const refresh=useCallback(async (id?:string)=>{
    const generation=++request.current;
    setLoading(true);
    setError('');
    setJob(null);
    try {
      const result=await api<{jobs:Job[]}>('/jobs',{},expired);
      if (generation!==request.current) return;
      setJobs(result.jobs);
      const next=result.jobs.find(item=>item.id===id)??result.jobs[0];
      if (next) await inspect(next.id);
    } catch {
      if (generation===request.current) setError('History unavailable. Check the local server and refresh.');
    } finally {if (generation===request.current) setLoading(false);}
  },[expired,inspect]);

  useEffect(()=>{
    void refresh();
    return ()=>{request.current++};
  },[refresh]);

  async function submit(file:File) {
    setError('');
    setSending(true);
    const generation=++request.current;
    try {
      const result=await api<Job>('/jobs?name='+encodeURIComponent(file.name),{
        method:'POST',headers:{'Content-Type':'application/octet-stream','X-CSRF-Token':session.csrf},body:file
      },expired);
      if (generation!==request.current) return false;
      show(result);
      return true;
    } catch(error) {
      if (generation===request.current) setError(error instanceof Error && !(error instanceof TypeError)
        ? error.message:'Could not start inspection. Check the local server.');
      return false;
    } finally {if (generation===request.current) setSending(false);}
  }

  // Only the selected job may update the report. If the stream closes early,
  // retrieve authoritative state by ID; never re-submit an artifact.
  const running=job?.status==='running' ? job.id : null;
  useEffect(()=>{
    if (!running) return;
    const generation=request.current;
    let active=true;
    let polling=false;
    let timer:number;
    const current=()=>active && generation===request.current;
    const path=jobPath(running);
    const stream=new EventSource(base+path+'/events');
    const stop=()=>{active=false;stream.close();window.clearTimeout(timer);};
    const poll=async ()=>{
      if (!current()) return;
      try {
        const result=await api<Job>(path,{},expired);
        if(!current()) return;
        show(result);
        if (result.status==='running') timer=window.setTimeout(poll,1800);
        else stop();
      } catch {
        if (!current()) return;
        stop();
        setJob(null);
        setError('Connection interrupted. Refresh history to check the result before starting another inspection.');
      }
    };
    const fallback=()=>{
      if (polling || !current()) return;
      polling=true;
      stream.close();
      window.clearTimeout(timer);
      void poll();
    };
    stream.onmessage=event=>{
      if (!current()||polling) return;
      try {
        const next:Job=JSON.parse(event.data);
        if(next.id!==running || (next.status==='complete'&&!next.report)) {fallback();return;}
        show(next);
        if (next.status!=='running') stop();
      } catch {fallback();}
    };
    stream.onerror=fallback;
    timer=window.setTimeout(fallback,15000);
    return stop;
  },[running,expired,show]);

  return <main className="wrap workspace">
    <header className="row heading">
      <div>
        <p className="label">{operator?'Operator':'Reader'} access</p>
        <h1>Migration workbench</h1>
      </div>
      <p className="sub">{operator?'Inspect local Java artifacts without changing the original files.':
        'Read-only access. Select an inspection to view or export its report.'}</p>
    </header>
    {operator && !session.jvmAvailable && <p className="notice" role="status">
      <Icon name="warning"/>Java CLI unavailable. Build files can still be inspected.
    </p>}
    {operator && <Picker jvm={session.jvmAvailable} busy={sending||loading||!!running} submit={submit}/>}
    {operator && <PlanReview/>}
    {operator && <ComparisonReview/>}
    {operator && <MemberReview/>}
    {operator && <PomReview/>}
    {error && <p className="notice" role="alert"><Icon name="warning"/>{error}</p>}
    <div className="panes">
      <section className="panel history" id="history" aria-label="Inspection history">
        <div className="row">
          <h2><Icon name="history" size={20}/>History</h2>
          <button className="icon" disabled={sending||loading} aria-label="Refresh history" title="Refresh history"
            onClick={()=>void refresh(job?.id)}><Icon name="refresh" size={17}/></button>
        </div>
        {!jobs.length ? <p className="sub">{loading?'Loading…':error?'No history loaded.':'No inspections yet.'}</p> :
          <ul>{jobs.map(item=><li key={item.id}><button type="button" aria-current={job?.id===item.id}
            disabled={sending||loading} onClick={()=>void inspect(item.id)}>
            <bdi>{display(item.name)}</bdi>
            <span className="row"><Tag status={item.status}/><time dateTime={item.createdAt}>{time(item.createdAt)}</time></span>
          </button></li>)}</ul>}
      </section>
      <section className="panel result" aria-label="Inspection details">
        <div className="row result-head">
          <h2 id="job-status" aria-live="polite" aria-atomic="true">
            {sending?'Submitting file…':loading?'Loading inspection…':job?'Inspection '+job.status:'Inspection report'}
          </h2>
          {job && !sending && <time className="sub" dateTime={job.createdAt}>{time(job.createdAt)}</time>}
        </div>
        {job&&!sending ? <>
          <p className="filename"><Icon name="file"/><bdi>{display(job.name)}</bdi></p>
          {job.status==='running' && <div className="empty"><span className="spinner"/>
            <h3>Inspecting the file</h3><p>The result will appear here automatically.</p></div>}
          {job.status==='failed' && <p role="alert" className="notice"><Icon name="warning"/>{failure(job.error)}</p>}
          {job.status==='complete' && (job.report ? <Results key={job.id} job={job} report={job.report}/> :
            <p className="notice">The report is unavailable. Refresh history to try again.</p>)}
        </> : !loading && !sending && <div className="empty">
          <Bridge/>
          <h3>{jobs.length?'Select a saved inspection':'No report selected'}</h3>
          <p>{jobs.length?'Choose a file in History to open its report.':operator?
            'Choose a file above and run an inspection to review the findings.':
            'Reports will appear when an operator runs an inspection.'}</p>
        </div>}
      </section>
    </div>
  </main>;
}

function App() {
  const [dark,setDark]=useState(()=>window.matchMedia('(prefers-color-scheme: dark)').matches);
  const [session,setSession]=useState<Session|null|undefined>();
  const [message,setMessage]=useState('');
  const [closing,setClosing]=useState(false);
  const expired=useCallback(()=>{
    setMessage('Your session expired. Sign in again.');
    setSession(null);
  },[]);
  useEffect(()=>{document.documentElement.dataset.theme=dark?'dark':'light';},[dark]);
  useEffect(()=>{
    void api<Session>('/session').then(setSession).catch(()=>setSession(null));
  },[]);
  async function logout() {
    if (!session) return;
    setClosing(true);
    setMessage('');
    try {
      await api<void>('/session',{method:'DELETE',headers:{'X-CSRF-Token':session.csrf}},expired);
      setSession(null);
    } catch {
      setMessage('Sign-out could not be confirmed. Check your connection and try again.');
    } finally {setClosing(false);}
  }
  const themeLabel=dark?'Switch to light mode':'Switch to dark mode';
  return <>
    <div className="top"><div className="wrap bar">
      <div className="brand"><Mark/>JakartaBridge</div>
      <div className="actions">
        <span className="local">Local workspace</span>
        <button id="theme" className="icon" aria-label={themeLabel} title={themeLabel} onClick={()=>setDark(!dark)}>
          <Icon name={dark?'sun':'moon'}/>
        </button>
        {session && <button className="btn logout" disabled={closing} onClick={()=>void logout()}>
          <Icon name="logout" size={16}/>Sign out</button>}
      </div>
    </div></div>
    {session===undefined ? <p className="wrap" role="status">Checking local session…</p> :
      !session ? <Login onLogin={s=>{setMessage('');setSession(s);}} message={message}/> :
        <>
          {message && <div className="wrap"><p className="notice" role="alert">{message}</p></div>}
          <Dashboard session={session} expired={expired}/>
        </>}
  </>;
}

createRoot(document.getElementById('root')!).render(<App/>);
