import { baseline } from './baseline.mjs';
import { createServer } from 'node:http';
import { randomBytes, randomUUID, timingSafeEqual, scryptSync } from 'node:crypto';
import { readFileSync, realpathSync, mkdirSync, lstatSync, openSync, closeSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { homedir } from 'node:os';
import { join, resolve } from 'node:path';
import { openHistory } from './store.mjs';
import { jvmAvailable, scanJar } from './scanner.mjs';
import { inspectManifest, renderReport } from './reports.mjs';

const secret = () => randomBytes(32).toString('base64url');
const dist = fileURLToPath(new URL('../dist/', import.meta.url));
const mime = {json:'application/json',sarif:'application/sarif+json',html:'text/html',csv:'text/csv'};
const fail = (status,code) => {throw Object.assign(new Error(code),{status});};
function json(res, status, body) {
  res.writeHead(status,{'Content-Type':'application/json; charset=utf-8'});
  res.end(JSON.stringify(body));
}

function staticFile(path, res) {
  const asset = path === '/' ? 'index.html' : path.slice(1);
  if (asset !== 'index.html' && !/^assets\/[A-Za-z0-9_-]+\.(?:css|js)$/.test(asset)) fail(404,'not_found');
  const file = join(dist,asset);
  let data;
  try {
    if (realpathSync(file) !== file) fail(404,'not_found');
    data = readFileSync(file);
  } catch { fail(404,'not_found'); }
  res.writeHead(200, {'Content-Type':asset.endsWith('.js')?'text/javascript':asset.endsWith('.css')?'text/css':'text/html; charset=utf-8'});
  res.end(data);
}

async function read(req, limit, type) {
  if (req.headers['content-type']?.split(';')[0] !== type) fail(415,'wrong_type');
  if (Number(req.headers['content-length']) > limit) fail(413,'too_large');
  let size=0;
  const chunks=[];
  for await (const chunk of req.iterator({destroyOnReturn:false})) {
    size += chunk.length;
    if (size > limit) fail(413,'too_large');
    chunks.push(chunk);
  }
  if (!size) fail(400,'empty');
  return Buffer.concat(chunks);
}

export function createWorkbench({database, scan=scanJar, available=jvmAvailable}={}) {
  const history=openHistory(database);
  const tokens={operator:secret(),reader:secret()};
  const salt=randomBytes(16);
  const keys=Object.entries(tokens).map(([role,key])=>[role,scryptSync(key,salt,32)]);
  const sessions=new Map(), streams=new Map();
  const cookie='jb_'+secret().slice(0,12);
  let failedLogins=[], active=0, fault=false;
  const current = id => sessions.get(id)?.expires > Date.now();
  const sendEvent = (res,job) => res.write('data: '+JSON.stringify(job)+'\n\n');

  async function processFile(job,bytes) {
    let done;
    try {
      const report = /\.jar$/i.test(job.name) ? await scan(bytes) : inspectManifest(job.name,bytes);
      done={...job,status:'complete',report};
    } catch(e) {
      done={...job,status:'failed',error:e.message==='jvm-unavailable'?'jvm-unavailable':'inspection-failed'};
    } finally { bytes.fill(0); }
    try { history.append(done); } catch { fault=true; }
    active--;
    for (const [res,sub] of streams) if (sub.id===job.id) {
      if (current(sub.sid) && !fault) sendEvent(res,done);
      res.end();
      streams.delete(res);
    }
  }

  async function route(req,res) {
    const authority='127.0.0.1:'+req.socket.localPort;
    const origin='http://'+authority;
    const method=req.method;
    if (req.headers.host!==authority || !req.url.startsWith('/') || req.url.startsWith('//') ||
        (req.headers.origin!==undefined && req.headers.origin!==origin) ||
        (method!=='GET' && req.headers.origin!==origin) ||
        (req.headers['sec-fetch-site'] && !['same-origin','none'].includes(req.headers['sec-fetch-site']))) fail(403,'local_only');
    const url=new URL(req.url,origin);
    if (url.origin!==origin) fail(403,'local_only');
    if (!url.pathname.startsWith('/api/v1/') && method==='GET') return staticFile(url.pathname,res);
    const path=url.pathname.slice('/api/v1'.length);
    if (method==='GET' && path==='/health') return json(res,fault?503:200,{ok:!fault});
    if (fault) fail(503,'restart_required');
    const sid=req.headers.cookie?.split(/;\s*/).find(s=>s.startsWith(cookie+'='))?.slice(cookie.length+1);
    for (const id of sessions.keys()) if (!current(id)) sessions.delete(id);
    if (path==='/session' && method==='POST') {
      const data=await read(req,512,'application/json');
      let token;
      try { token=JSON.parse(data.toString('utf8')).token; } catch { fail(400,'bad_request'); }
      failedLogins=failedLogins.filter(t=>Date.now()-t<60000);
      if (failedLogins.length>=10 || sessions.size>=32) fail(429,'busy');
      const hash=scryptSync(typeof token==='string'?token:'',salt,32);
      const role=keys.filter(([,key])=>timingSafeEqual(hash,key))[0]?.[0];
      if (!role) { failedLogins.push(Date.now()); fail(401,'unauthorized'); }
      const id=secret(), csrf=secret();
      sessions.delete(sid);
      sessions.set(id,{role,csrf,expires:Date.now()+3600000});
      res.setHeader('Set-Cookie',cookie+'='+id+'; Path=/api/v1; HttpOnly; SameSite=Strict; Max-Age=3600');
      return json(res,200,{role,csrf,jvmAvailable:await available()});
    }
    if (!current(sid)) fail(401,'unauthorized');
    const {role,csrf}=sessions.get(sid);
    if (method!=='GET' && req.headers['x-csrf-token']!==csrf) fail(403,'csrf');
    if (path==='/session' && method==='GET') return json(res,200,{role,csrf,jvmAvailable:await available()});
    if (path==='/session' && method==='DELETE') {
      sessions.delete(sid);
      for (const [stream,sub] of streams) if (sub.sid===sid) stream.end();
      res.setHeader('Set-Cookie',cookie+'=; Path=/api/v1; HttpOnly; SameSite=Strict; Max-Age=0');
      res.writeHead(204);res.end();return;
    }
    if (path==='/baseline' && method==='GET') return json(res,200,await baseline());
    if (path==='/jobs' && method==='GET') return json(res,200,{jobs:history.list()});
    if (path==='/jobs' && method==='POST') {
      if (role!=='operator') fail(403,'operator_required');
      const name=url.searchParams.get('name');
      if (!name || name.length>144 || [...url.searchParams].length!==1 ||
          !(/^[a-zA-Z0-9_][a-zA-Z0-9_+ .()-]*\.jar$/i.test(name) ||
            ['pom.xml','build.gradle','build.gradle.kts'].includes(name))) fail(400,'invalid_name');
      if (active>=2 || history.size()+active>=500) fail(429,'busy');
      const job={id:randomUUID(),name,status:'running',createdAt:new Date().toISOString()};
      active++;
      let bytes;
      try {
        bytes=await read(req,/\.jar$/i.test(name)?16777216:262144,'application/octet-stream');
        if (!current(sid)) fail(401,'unauthorized');
        history.append(job);
      } catch(e) { active--; throw e; }
      json(res,202,job);
      setImmediate(()=>void processFile(job,bytes));
      return;
    }
    const match=/^\/jobs\/([0-9a-f-]{36})(?:\/(events|export\/(json|csv|sarif|html)))?$/.exec(path);
    if (!match || method!=='GET') fail(404,'not_found');
    const job=history.get(match[1]);
    if (!job) fail(404,'not_found');
    if (!match[2]) return json(res,200,job);
    if (match[2]==='events') {
      if (streams.size>=32) fail(429,'busy');
      res.writeHead(200,{'Content-Type':'text/event-stream'});
      sendEvent(res,job);
      if (job.status!=='running') return res.end();
      streams.set(res,{id:job.id,sid});
      res.on('close',()=>streams.delete(res));
      return;
    }
    if (job.status!=='complete') fail(409,'not_complete');
    const format=match[3], body=renderReport(job.report,format);
    res.writeHead(200,{'Content-Type':mime[format]+'; charset=utf-8',
      'Content-Disposition':'attachment; filename="jakartabridge-'+job.id+'.'+format+'"'});
    res.end(body);
  }

  const server=createServer({requestTimeout:30000,headersTimeout:10000},(req,res)=>{
    res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('Cross-Origin-Resource-Policy','same-origin');
    res.setHeader('Cache-Control','no-store');
    route(req,res).catch(e=>{
      if (res.headersSent) return res.end();
      if (!req.complete) res.setHeader('Connection','close');
      json(res,e.status||500,{error:e.status?e.message:'internal_error'});
    });
  });
  server.maxConnections=64;
  server.once('close',()=>history.close());
  return {server,tokens};
}

function privateHistory() {
  if (process.platform==='win32') throw Error('Use session-only mode on Windows');
  const dir=join(realpathSync(homedir()),'.jakartabridge-workbench');
  mkdirSync(dir,{recursive:true,mode:0o700});
  const check=(path,folder)=>{
    const info=lstatSync(path);
    if (!(folder?info.isDirectory():info.isFile() && info.nlink===1) ||
        info.uid!==process.getuid() || (info.mode & 0o077)) throw Error('Expected owner-only local history');
  };
  check(dir,true);
  const file=join(dir,'history.sqlite');
  try { closeSync(openSync(file,'wx',0o600)); } catch(e) { if(e.code!=='EEXIST') throw e; }
  check(file,false);
  return file;
}

if (process.argv[1] && resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
  if (!process.stdout.isTTY) throw Error('Use a private interactive terminal for the local session tokens');
  const args=process.argv.slice(2);
  if (args.length && (args.length!==1 || args[0]!=='--persist')) throw Error('Expected optional --persist');
  const {server,tokens}=createWorkbench({database:args.length?privateHistory():undefined});
  server.listen(3000,'127.0.0.1',()=>{
    console.log('JakartaBridge · http://127.0.0.1:3000\nOperator token: '+tokens.operator+'\nReader token: '+tokens.reader);
  });
}
