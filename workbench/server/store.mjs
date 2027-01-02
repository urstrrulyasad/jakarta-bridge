import { DatabaseSync } from 'node:sqlite';
import { createHash } from 'node:crypto';

function digest(previous, payload) {
  return createHash('sha256').update(previous).update('\n').update(payload).digest('hex');
}

// The log contains job metadata and reports, never upload bytes, tokens or child stderr.
// Integrity checks detect damaged history; they cannot authenticate against a local administrator.
export function openHistory(filename = ':memory:') {
  const db = new DatabaseSync(filename);
  try {
    db.exec('PRAGMA trusted_schema=OFF; PRAGMA synchronous=FULL; PRAGMA busy_timeout=1000');
    if (db.prepare('PRAGMA user_version').get().user_version === 0) {
      db.exec('BEGIN IMMEDIATE; CREATE TABLE events (seq INTEGER PRIMARY KEY, payload TEXT NOT NULL, hash TEXT NOT NULL) STRICT; PRAGMA user_version=1; COMMIT');
    }
    if (db.prepare('PRAGMA user_version').get().user_version !== 1) throw Error('Unsupported database version');
    const jobs = new Map();
    let previous = '0'.repeat(64), count = 0;
    for (const row of db.prepare('SELECT * FROM events ORDER BY seq').iterate()) {
      if (row.seq !== ++count || digest(previous,row.payload) !== row.hash) throw Error('History integrity check failed');
      const record = JSON.parse(row.payload);
      jobs.set(record.id,record);
      previous = row.hash;
    }
    const insert = db.prepare('INSERT INTO events(seq,payload,hash) VALUES(?,?,?)');
    function append(record) {
      const payload = JSON.stringify(record);
      const hash = digest(previous,payload);
      insert.run(count+1,payload,hash);
      previous = hash;
      count++;
      jobs.set(record.id,record);
    }
    for (const job of jobs.values()) {
      if (job.status === 'running') append({...job,status:'failed',error:'interrupted'});
    }
    return {
      append,
      get: id => jobs.get(id),
      list: () => [...jobs.values()].reverse().slice(0,50).map(({report,...summary})=>summary),
      size: () => jobs.size,
      close: () => db.close()
    };
  } catch (error) {
    db.close();
    throw error;
  }
}
