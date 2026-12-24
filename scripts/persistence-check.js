// Uses an isolated invented tenant; private credentials and tokens never leave .local.
import {randomBytes,randomUUID} from 'node:crypto';
import {readFile,writeFile,unlink} from 'node:fs/promises';
import assert from 'node:assert/strict';
import {pool,transaction} from './lib/db.js';
import {passwordHash} from './lib/password.js';
import {hash} from './lib/hash.js';
const url=process.env.SERVICE_URL||'http://127.0.0.1:8080',file='.local/outcome-persistence.json';
async function call(path,body,token){const r=await fetch(url+'/v1/'+path,{method:'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},body:JSON.stringify(body)});assert(r.ok,'Unexpected HTTP '+r.status);return r.json();}
try{
 let state;
 if(process.argv.includes('--seed')){
  const tenant='qa-persistence-'+randomUUID(),actor=tenant,password=randomBytes(24).toString('base64url');
  await transaction(pool,async c=>{await c.query('INSERT INTO tenants VALUES($1)',[tenant]);await c.query('INSERT INTO actors VALUES($1,$2,$3,$4)',[actor,tenant,passwordHash(password),'admin']);});
  const {token}=await call('session',{actor,password});
  const member={member_id:'invented-persistence-member',first_name:'Avery',last_name:'Fixture',birth_year:1960,phone:'2025550199',care_manager:'Fixture Manager',risk_level:'High',open_gaps:['EED'],outreach_opt_out:false,enrollment_status:'active',last_contact_at:null};
  const input={kind:'members',feed:'veridian',snapshot_date:'2026-12-16',data:[member]};await call('ingest',input,token);
  const outcomeId=randomUUID();await call('outcomes',{member_id:member.member_id,outcome:'reached',request_id:outcomeId},token);
  state={tenant,actor,password,token,input,outcomeId};await writeFile(file,JSON.stringify(state),{mode:0o600});console.log(JSON.stringify({outcome_persistence:'baseline_saved'}));
 }else{
  state=JSON.parse(await readFile(file,'utf8'));
  if(process.argv.includes('--cleanup')){
   await transaction(pool,async c=>{await c.query('DELETE FROM sessions WHERE actor=$1',[state.actor]);for(const table of ['outcomes','aliases','golden_redirects','members','source_events','ingest_status','actors'])await c.query(`DELETE FROM ${table} WHERE tenant=$1`,[state.tenant]);await c.query('DELETE FROM tenants WHERE id=$1',[state.tenant]);await c.query('DELETE FROM login_limits WHERE key=$1',[hash(state.actor)]);});await unlink(file);console.log(JSON.stringify({outcome_persistence:'test_tenant_cleaned'}));
  }else{
   let token=state.token;
   // Session persistence is checked while the idle window permits it; explicit re-login is optional.
   if(process.argv.includes('--login'))token=(await call('session',{actor:state.actor,password:state.password})).token;
   const id=state.input.data[0].member_id;
   assert.equal((await call('ingest',state.input,token)).inserted_events,0);
   assert.equal((await call('members/lookup',{id},token)).last_contact_outcome,'reached');
   const history=await call('outcomes/history',{member_id:id},token);assert.equal(history.data.length,1);assert.equal(history.data[0].id,state.outcomeId);
   console.log(JSON.stringify({outcome_persistence:'verified',session_persistence:process.argv.includes('--login')?'new_session':'verified'}));
  }
 }
}finally{await pool.end();}
