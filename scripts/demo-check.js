// Public reviewer smoke test. All member fixtures are invented; tokens never print.
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
const url=process.env.SERVICE_URL||'https://granite-peak-member-service.vercel.app';
const credentials={actor:'reviewer-demo',password:'GranitePeak-Demo-2026'}; // Deliberately public launch details.
async function request(path,body,token,status=200){
 const r=await fetch(url+'/v1/'+path,{method:'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},body:JSON.stringify(body)});
 assert.equal(r.status,status,'Unexpected HTTP status');return r.status===204?{}:r.json();
}
const first=await request('session',credentials),second=await request('session',credentials);
assert.equal(first.demo,true);assert.equal(first.expires_in,3600);
try{
 const a=await request('members/lookup',{id:'REV-001'},first.token),b=await request('members/lookup',{id:'REV-002'},first.token);
 assert(a.id===b.id,'Aliases must share a golden member');assert.deepEqual(a.open_gaps,['EED']);
 const list=await request('worklist',{care_manager:'Review Manager'},first.token);assert.equal(list.data.length,2);assert(list.data[0].source_ids.includes('REV-001'));
 for(const name of ['members','claims']){const body=JSON.parse(await readFile(new URL('../src/main/resources/demo/'+name+'.json',import.meta.url),'utf8'));const replay=await request('ingest',body,first.token);assert.equal(replay.inserted_events,0);assert.equal(replay.members,6);}
 const write={member_id:'REV-003',outcome:'no_answer',request_id:randomUUID()};await request('outcomes',write,first.token,201);await request('outcomes',write,first.token,201);
 assert.equal((await request('outcomes/history',{member_id:'REV-003'},first.token)).data.length,1);
 assert.equal((await request('outcomes/history',{member_id:'REV-003'},second.token)).data.length,0);
 await request('outcomes',{member_id:'REV-004',outcome:'no_answer',request_id:randomUUID()},first.token,409);
 const source='review-smoke-'+randomUUID();
 await request('ingest',{kind:'members',feed:'veridian',snapshot_date:'2026-12-16',data:[{member_id:source,first_name:'Unique',last_name:'Fixture',birth_year:1960,phone:'2025550198',enrollment_status:'active',outreach_opt_out:false,last_contact_at:null}]},first.token);
 await request('members/lookup',{id:source},second.token,404);
 await request('members/lookup',{id:'REV-001'},undefined,401);
 console.log(JSON.stringify({demo:'verified',seed_golden_members:6,matching:'verified',claims:'verified',replay:'unchanged',worklist_exclusions:'verified',outcome_retry:'one_history_entry',cross_workspace_isolation:'verified',authentication:'verified'}));
}finally{await request('logout',{},first.token,204);await request('logout',{},second.token,204);}
