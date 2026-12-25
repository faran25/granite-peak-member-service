// Owner-only check using ignored exports; never prints records, aliases or credentials.
import fs from 'node:fs/promises';import assert from 'node:assert/strict';import {pool} from './lib/db.js';import {hash} from './lib/hash.js';
const url=process.env.SERVICE_URL||'http://127.0.0.1:8080';const tenant=process.env.BOOTSTRAP_TENANT;
async function call(path,body,token){const r=await fetch(url+'/v1/'+path,{method:'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},body:JSON.stringify(body)});assert.equal(r.status,200,'Unexpected HTTP status');return r.json();}
try{
 const read=async()=> (await pool.query('SELECT id,data FROM members WHERE tenant=$1 ORDER BY id',[tenant])).rows;
 if(process.argv.includes('--backup')){const saved={};for(const t of ['source_events','members','aliases','outcomes'])saved[t]=(await pool.query(`SELECT * FROM ${t} WHERE tenant=$1`,[tenant])).rows;await fs.writeFile('.local/v2-before.json',JSON.stringify(saved),{mode:0o600});console.log(JSON.stringify({backup:'saved_privately',members:saved.members.length}));}
 const old=JSON.parse(await fs.readFile('.local/v2-before.json','utf8'));
 const {token}=await call('session',{actor:process.env.BOOTSTRAP_ACTOR,password:process.env.BOOTSTRAP_PASSWORD});
 const v2=JSON.parse(await fs.readFile('.local/input-v2/members_v2_delta.json','utf8')),v1=JSON.parse(await fs.readFile('.local/input-v2/members_v1_overlap.json','utf8'));
 const responses=[];for(const input of [v2,v1])responses.push(await call('ingest',input,token));
 const before=hash(await read());for(const input of [v1,v2,v2])assert.equal((await call('ingest',input,token)).inserted_events,0);
 await call('reprocess',{},token);assert.equal(hash(await read()),before);
 const aliases=(await pool.query('SELECT source_id,member_id FROM aliases WHERE tenant=$1',[tenant])).rows;
 const current=new Map(aliases.map(a=>[a.source_id,a.member_id]));const groups=new Map();for(const a of old.aliases){if(!groups.has(a.member_id))groups.set(a.member_id,[]);groups.get(a.member_id).push(a.source_id);}
 assert([...groups.values()].every(ids=>new Set(ids.map(id=>current.get(id))).size===1),'Previously merged aliases split');
 const members=await read();const evidence=(await pool.query("SELECT payload FROM source_events WHERE tenant=$1 AND kind='members'",[tenant])).rows.map(r=>r.payload);
 const timestamp=r=>Date.parse(r._time||r.last_contact_at||r.snapshot_date);
 for(const {id,data} of members){const rows=evidence.filter(r=>current.get(r.member_id)===id).sort((a,b)=>timestamp(a)-timestamp(b)||(a._version||0)-(b._version||0)||hash(a).localeCompare(hash(b)));
  for(const field of ['first_name','last_name','sex','birth_year','phone','preferred_language','care_manager','risk_level']){const chosen=rows.filter(r=>r[field]!=null).at(-1);if(chosen)assert.equal(data[field],chosen[field],'Source field precedence mismatch');}
  const revoked=Math.max(-Infinity,...rows.filter(r=>r.outreach_opt_out===true).map(timestamp));const granted=Math.max(-Infinity,...rows.filter(r=>r._version===2&&r.outreach_opt_out===false).map(timestamp));
  const blocked=revoked!==-Infinity?granted<=revoked:!rows.some(r=>typeof r.outreach_opt_out==='boolean');assert.equal(data.outreach_opt_out,blocked,'Consent precedence mismatch');
 }
 const affected=new Set([...v1.data.map(r=>current.get(r.member_id)),...v2.events.map(r=>current.get(r.memberId))]);
 const managers=new Set(members.filter(r=>affected.has(r.id)&&r.data.care_manager).map(r=>r.data.care_manager));
 for(const manager of managers){const result=await call('worklist',{care_manager:manager},token);assert(result.data.every(m=>m.enrollment_status==='active'&&!m.outreach_opt_out&&!m.review_required&&m.open_gaps.length),'Worklist exclusion failure');}
 const outcomes=(await pool.query('SELECT * FROM outcomes WHERE tenant=$1',[tenant])).rows;assert.equal(outcomes.length,old.outcomes.length);
 console.log(JSON.stringify({ingest_results:responses,replay:'unchanged',reprocessing:'stable',existing_alias_groups:'preserved',outcome_count:'preserved',source_field_precedence:'verified',consent:'verified',affected_worklists:'verified'}));
 await fetch(url+'/v1/logout',{method:'POST',headers:{Authorization:'Bearer '+token}});
}finally{await pool.end();}
