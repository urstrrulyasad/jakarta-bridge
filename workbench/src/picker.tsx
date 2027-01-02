import {useState} from 'react';
import {Icon} from './graphics';
import {display} from './results';

function validate(file:File, jvm:boolean) {
  const jar=/\.jar$/i.test(file.name);
  if (!jar && !['pom.xml','build.gradle','build.gradle.kts'].includes(file.name))
    return 'Choose a JAR, pom.xml, build.gradle or build.gradle.kts file.';
  if (jar && !jvm) return 'The Java CLI is unavailable. Only build files can be inspected.';
  if (file.size===0) return 'This file is empty. Choose a different file.';
  if (file.size>(jar ? 16*1024*1024 : 256*1024))
    return jar?'Choose a JAR of 16 MiB or less.':'Choose a build file of 256 KiB or less.';
  return '';
}

export function Picker({jvm,busy,submit}:{jvm:boolean;busy:boolean;submit:(file:File)=>Promise<boolean>}) {
  const [file,setFile]=useState<File|null>(null);
  const [error,setError]=useState('');
  const [drag,setDrag]=useState(false);
  function select(files:FileList|null) {
    if (!files?.length || busy) return;
    const reason=files.length!==1?'Choose one file at a time.':validate(files[0],jvm);
    setError(reason);
    setFile(reason?null:files[0]);
  }
  return <section className="panel picker" aria-label="New inspection">
    <div className={'drop'+(drag?' drag':'')}
      onDragOver={e=>{e.preventDefault();if(!busy)setDrag(true)}}
      onDragLeave={()=>setDrag(false)}
      onDrop={e=>{e.preventDefault();setDrag(false);select(e.dataTransfer.files)}}>
      <span className="square"><Icon name={file?'file':'upload'} size={22}/></span>
      <div className="choice">
        <label htmlFor="artifact">
          <strong>{file?<bdi>{display(file.name)}</bdi>:'Choose a file'}</strong>
          {!file && <span className="drag-text"> or drop it here</span>}
        </label>
        <input type="file" id="artifact" accept={jvm?'.jar,.xml,.gradle,.kts':'.xml,.gradle,.kts'}
          aria-label="Choose a file" aria-describedby="supported" disabled={busy}
          onChange={e=>{select(e.currentTarget.files);e.currentTarget.value='';}}/>
        <p id="supported" className="sub">{file ? Math.ceil(file.size/1024).toLocaleString()+' KiB · Choose another file'
          : (jvm?'JAR up to 16 MiB · ':'')+'pom.xml, build.gradle or build.gradle.kts up to 256 KiB'}</p>
      </div>
    </div>
    <button className="btn primary" disabled={!file||busy} onClick={async()=>{
      if (file && await submit(file)) setFile(null);
    }}>Run inspection <Icon name="arrow"/></button>
    {error && <p role="alert" className="notice"><Icon name="warning"/>{error}</p>}
  </section>;
}
