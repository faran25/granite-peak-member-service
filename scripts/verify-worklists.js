// Read-only owner verification. No member values, manager names, tokens or response bodies print.
import fs from 'node:fs/promises';
import assert from 'node:assert/strict';
import {pool} from './lib/db.js';
import {hash} from './lib/hash.js';
const url=process.env.SERVICE_URL||'https://granite-peak-member-service.vercel.app';
const tenant=process.env.BOOTSTRAP_TENANT;
async function call(path,body,token){const r=await fetch(url+'/v1/'+path,{method:'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},body:JSON.stringify(body)});assert(r.status===200,'Unexpected verification HTTP status');return r.json();}
let token;
try{
 ({token}=await call('session',{actor:process.env.BOOTSTRAP_ACTOR,password:process.env.BOOTSTRAP_PASSWORD}));
 const members=(await pool.query('SELECT id,data FROM members WHERE tenant=$1',[tenant])).rows;
 const aliases=new Map((await pool.query('SELECT source_id,member_id FROM aliases WHERE tenant=$1',[tenant])).rows.map(r=>[r.source_id,r.member_id]));
 const events=(await pool.query("SELECT payload FROM source_events WHERE tenant=$1 AND kind='members'",[tenant])).rows.map(r=>r.payload);
 const delta=JSON.parse(await fs.readFile('.local/input-v2/members_v2_delta.json','utf8'));
 const overlap=JSON.parse(await fs.readFile('.local/input-v2/members_v1_overlap.json','utf8'));
 const backup=JSON.parse(await fs.readFile('.local/v2-before.json','utf8'));
 const affected=new Set([...delta.events.map(r=>aliases.get(r.memberId)),...overlap.data.map(r=>aliases.get(r.member_id))]);
 const managers=new Set(members.filter(m=>affected.has(m.id)&&m.data.care_manager).map(m=>m.data.care_manager));
 for(const old of backup.members)if(old.data.source_ids.some(s=>affected.has(aliases.get(s)))&&old.data.care_manager)managers.add(old.data.care_manager);
 const time=r=>Date.parse(r._time||r.last_contact_at||r.snapshot_date);
 for(const {id,data} of members.filter(m=>affected.has(m.id))){
  const evidence=events.filter(r=>aliases.get(r.member_id)===id).sort((a,b)=>time(a)-time(b)||(a._version||0)-(b._version||0)||hash(a).localeCompare(hash(b)));
  for(const field of ['phone','preferred_language','care_manager','risk_level']){const expected=evidence.filter(r=>r[field]!=null).at(-1);if(expected)assert(data[field]===expected[field],'Source precedence mismatch');}
  const revoked=Math.max(-Infinity,...evidence.filter(r=>r.outreach_opt_out===true).map(time));
  const granted=Math.max(-Infinity,...evidence.filter(r=>r._version===2&&r.outreach_opt_out===false).map(time));
  const blocked=revoked!==-Infinity?granted<=revoked:!evidence.some(r=>typeof r.outreach_opt_out==='boolean');assert(data.outreach_opt_out===blocked,'Consent decision mismatch');
 }
 const risk={'Very High':4,High:3,Moderate:2,Low:1};let visibleAffected=0,returned=0;
 for(const manager of managers){
  const result=await call('worklist',{care_manager:manager},token);const at=Date.parse(result.as_of);
  const eligible=members.map(r=>r.data).filter(m=>m.care_manager===manager&&m.enrollment_status==='active'&&!m.outreach_opt_out&&!m.review_required&&m.open_gaps.length);
  const score=m=>(risk[m.risk_level]||0)*10000+m.open_gaps.length*1000+(m.last_contact_at?Math.max(0,Math.min(365,Math.floor((at-Date.parse(m.last_contact_at))/86400000))):366);
  eligible.sort((a,b)=>score(b)-score(a)||a.id.localeCompare(b.id));
  assert(JSON.stringify(result.data.map(m=>m.id))===JSON.stringify(eligible.map(m=>m.id)),'Worklist membership or priority mismatch');
  for(const row of result.data){const {priority_score,...fields}=row;const expected=members.find(m=>m.id===row.id).data;assert(hash(fields)===hash(expected),'Stale worklist fields');assert(priority_score===score(expected),'Priority score mismatch');if(affected.has(row.id))visibleAffected++;returned++;}
 }
 console.log(JSON.stringify({affected_golden_members:affected.size,old_and_new_manager_worklists:managers.size,returned_entries_checked:returned,affected_contactable_entries_checked:visibleAffected,source_precedence:'verified',consent_exclusions:'verified',contact_fields:'current',assignment_moves:'verified',priority_order:'verified'}));
}finally{
 if(token)await fetch(url+'/v1/logout',{method:'POST',headers:{Authorization:'Bearer '+token}});
 await pool.end();
}
