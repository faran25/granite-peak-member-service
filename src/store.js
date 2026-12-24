import {transaction} from './db.js';
import {build,hash} from './domain.js';
export class AppError extends Error {constructor(status,code){super(code);this.status=status;this.code=code;}}
export async function lock(c,tenant){await c.query('SELECT pg_advisory_xact_lock(hashtext($1))',[tenant]);}
export async function rebuild(c,tenant){
 const events=(await c.query('SELECT kind,payload FROM source_events WHERE tenant=$1',[tenant])).rows;
 const outcomes=(await c.query('SELECT * FROM outcomes WHERE tenant=$1',[tenant])).rows;
 const {members,aliases}=build(events,outcomes);
 // Deferred tenant-composite FKs keep aliases and histories attached through a merge.
 await c.query(`INSERT INTO golden_redirects(tenant,old_id,source_anchor) SELECT tenant,id,data->'source_ids'->>0 FROM members WHERE tenant=$1 ON CONFLICT DO NOTHING`,[tenant]);
 await c.query('DELETE FROM aliases WHERE tenant=$1',[tenant]);
 await c.query('DELETE FROM members WHERE tenant=$1',[tenant]);
 for(const m of members)await c.query('INSERT INTO members(tenant,id,data) VALUES($1,$2,$3)',[tenant,m.id,JSON.stringify(m)]);
 for(const [source,id] of aliases)await c.query('INSERT INTO aliases VALUES($1,$2,$3)',[tenant,source,id]);
 for(const o of outcomes)await c.query('UPDATE outcomes SET member_id=$1 WHERE tenant=$2 AND id=$3',[aliases.get(o.source_anchor),tenant,o.id]);
 return members.length;
}
export async function ingest(db,tenant,input){
 try{return await transaction(db,async c=>{
  await lock(c,tenant);let inserted=0;
  for(const row of input.data){const payload={...row,...(input.kind==='members'?{snapshot_date:input.snapshot_date}:{})};
   const r=await c.query('INSERT INTO source_events VALUES($1,$2,$3,$4,$5) ON CONFLICT DO NOTHING',[tenant,input.feed,hash({kind:input.kind,payload}),input.kind,JSON.stringify(payload)]);inserted+=r.rowCount;
  }
  const n=Number((await c.query('SELECT count(*) AS n FROM source_events WHERE tenant=$1',[tenant])).rows[0].n);
  if(n>2000)throw new AppError(409,'tenant_capacity_exceeded');
  const count=inserted?await rebuild(c,tenant):Number((await c.query('SELECT count(*) AS n FROM members WHERE tenant=$1',[tenant])).rows[0].n);
  await c.query(`INSERT INTO ingest_status(tenant,last_success,snapshot_date) VALUES($1,now(),$2) ON CONFLICT(tenant) DO UPDATE SET last_success=now(), snapshot_date=GREATEST(ingest_status.snapshot_date,EXCLUDED.snapshot_date),error_code=NULL`,[tenant,input.snapshot_date||null]);
  return {inserted_events:inserted,members:count};
 });}catch(e){await recordFailure(db,tenant,e.code==='tenant_capacity_exceeded'?'tenant_capacity_exceeded':'ingest_failed');throw e;}
}
export async function recordFailure(db,tenant,code){await db.query(`INSERT INTO ingest_status(tenant,last_failure,error_code) VALUES($1,now(),$2) ON CONFLICT(tenant) DO UPDATE SET last_failure=now(),error_code=EXCLUDED.error_code`,[tenant,code]);}
export async function lookup(c,tenant,id){
 const r=await c.query(`SELECT m.data FROM members m WHERE m.tenant=$1 AND (m.id=$2 OR m.id=(SELECT member_id FROM aliases WHERE tenant=$1 AND source_id=$2) OR m.id=(SELECT a.member_id FROM golden_redirects g JOIN aliases a ON a.tenant=g.tenant AND a.source_id=g.source_anchor WHERE g.tenant=$1 AND g.old_id=$2))`,[tenant,id]);
 if(!r.rows.length)throw new AppError(404,'not_found');return r.rows[0].data;
}
