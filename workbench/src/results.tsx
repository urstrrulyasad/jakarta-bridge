import { useState } from 'react';
import { base, jobPath } from './api';
import type { Job, Report } from './api';
import { Icon } from './graphics';

export function time(value:string) {
  return new Date(value).toLocaleString(undefined, {dateStyle:'medium',timeStyle:'short'});
}

export function display(text:string) {
  return text.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu,'�');
}

export function Tag({status}:{status:Job['status']}) {
  return <span className={'pill '+status}>{status}</span>;
}

function Findings({title, list, empty, warn=false}:{title:string; list:string[]; empty:string; warn?:boolean}) {
  const [limit, setLimit] = useState(30);
  return <section className={'findings'+(warn && list.length?' warn':'')}>
    <h3>{title} <span>{list.length}</span></h3>
    {list.length === 0 ? <p className="sub">{empty}</p> :
      <ul>{list.slice(0,limit).map((item,i)=><li key={i}><bdi>{display(item)}</bdi></li>)}</ul>}
    {limit<list.length && <button className="btn" onClick={()=>setLimit(limit+30)}>
      Show more {title.toLowerCase()}
    </button>}
  </section>;
}

export function Results({job,report}:{job:Job;report:Report}) {
  const jar = report.command==='scan';
  const blocked = jar && report.eligible!==true;
  return <div id="report">
    <div className={'verdict'+(blocked?' warn':'')}>
      <Icon name={blocked?'warning':jar?'check':'file'} size={22}/>
      <div>
        <h3>{!jar?'Declared dependencies only':blocked?'Manual review required':'No scan blockers found'}</h3>
        <p>{jar?'Static scan only. Linkage and runtime behavior have not been verified.'
          :'Unverified declarations. No build was run and dependencies were not resolved.'}</p>
      </div>
    </div>
    {jar && <dl className="metrics">
      <div><dt>Classes scanned</dt><dd>{report.classes??'—'}</dd></div>
      <div><dt>Migration candidates</dt><dd>{report.changedClasses??'—'}</dd></div>
      <div><dt>Blockers</dt><dd>{report.blockers?.length??'—'}</dd></div>
    </dl>}
    {jar ? <>
      <Findings title="Blockers" list={report.blockers??[]} empty="No known layout or resource blockers reported." warn/>
      <Findings title="Namespace mappings" list={report.mappings??[]} empty="No namespace changes reported."/>
    </> : <>
      <Findings title="Warnings" list={report.warnings??[]} empty="No parser warnings reported." warn/>
      <Findings title="Declared dependencies" list={report.dependencies??[]} empty="No dependency declarations recognized."/>
    </>}
    <div className="digest"><p className="label">Input SHA-256</p><code>{report.inputSha256}</code></div>
    <div className="exports">
      <h3>Download report</h3>
      <p className="sub">Reports can contain internal names. Review before sharing.</p>
      <div className="actions">
        {['json','html','sarif','csv'].map(format=><a key={format} className="btn"
          href={base+jobPath(job.id)+'/export/'+format} download aria-label={'Export '+format.toUpperCase()}>
          <Icon name="download" size={16}/>{format.toUpperCase()}
        </a>)}
      </div>
    </div>
  </div>;
}
