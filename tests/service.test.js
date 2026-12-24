import {test,before,after} from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {PGlite} from '@electric-sql/pglite';
import request from 'supertest';
import {randomUUID} from 'node:crypto';
import {createApp} from '../src/create-app.js';
import {passwordHash} from '../src/auth.js';
import {ingestSchema,build,worklist} from '../src/domain.js';
const p=new PGlite();
const db={query:async(sql,args)=>{if(sql.includes('pg_advisory_xact_lock'))return {rows:[]};const r=await p.query(sql,args);return {...r,rowCount:r.affectedRows};},connect:async()=>({...db,release(){}})};
const logs=[];const app=createApp(db,{log:x=>logs.push(x)});let token,other;
const fixture=(id,patch={})=>({member_id:id,first_name:'Robert',last_name:'Invented',birth_year:1960,sex:'M',phone:'2025550101',preferred_language:'English',care_manager:'Manager Test',risk_level:'High',open_gaps:['EED','GSD'],outreach_opt_out:'N',enrollment_status:'active',last_contact_at:'2026-12-01T10:00:00Z',last_contact_outcome:'no_answer',...patch});
const batch=data=>({kind:'members',feed:'veridian',snapshot_date:'2026-12-16',data});
const post=(path,body,t=token)=>request(app).post('/v1/'+path).set('Authorization','Bearer '+t).send(body);
before(async()=>{for(const f of ['001_initial.sql','002_auth_limits_redirects.sql','003_outcome_tenant_key.sql'])await p.exec(await readFile(new URL('../migrations/'+f,import.meta.url),'utf8'));for(const t of ['one','two']){await db.query('INSERT INTO tenants VALUES($1)',[t]);await db.query('INSERT INTO actors VALUES($1,$2,$3,$4)',[t,t,passwordHash('invented-password'),'admin']);}token=(await request(app).post('/v1/session').send({actor:'one',password:'invented-password'})).body.token;other=(await request(app).post('/v1/session').send({actor:'two',password:'invented-password'})).body.token;});
after(async()=>{await p.close();});
test('schema normalizes consent, preserves null, rejects missing contact and unknown values',()=>{
 for(const x of ['Y','TRUE',1,true])assert.equal(ingestSchema.parse(batch([fixture('a',{outreach_opt_out:x})])).data[0].outreach_opt_out,true);
 for(const x of ['N','no','',0,false])assert.equal(ingestSchema.parse(batch([fixture('a',{outreach_opt_out:x})])).data[0].outreach_opt_out,false);
 assert.equal(ingestSchema.parse(batch([fixture('a',{last_contact_at:null})])).data[0].last_contact_at,null);
 const r=fixture('a');delete r.last_contact_at;assert.equal(ingestSchema.safeParse(batch([r])).success,false);
 assert.equal(ingestSchema.safeParse(batch([fixture('a',{outreach_opt_out:'maybe'})])).success,false);
});
const events=data=>ingestSchema.parse(batch(data)).data.map(payload=>({kind:'members',payload:{...payload,snapshot_date:'2026-12-16'}}));
test('strong nickname matches; weak/incomplete matches remain separate and flagged',()=>{
 assert.equal(build(events([fixture('a'),fixture('b',{first_name:'Bob'})])).members.length,1);
 const r=build(events([fixture('a'),fixture('b',{phone:'bad'})]));assert.equal(r.members.length,2);assert(r.members.every(m=>m.review_required));
});
test('event ordering, equal-time ties, null preservation, sticky consent and eligibility',()=>{
 const es=events([fixture('a',{last_contact_at:'2026-12-02T00:00:00Z',preferred_language:null}),fixture('a',{preferred_language:'Spanish',outreach_opt_out:'Y',enrollment_status:'pending'}),fixture('b',{first_name:'Bob',care_manager:'Other'})]);
 assert.deepEqual(build(es),build([...es].reverse()));const m=build(es).members[0];assert.equal(m.preferred_language,'Spanish');assert(m.outreach_opt_out);assert.equal(m.enrollment_status,'pending');
});
test('claims resolve aliases; use service date and affect only the mapped gap',()=>{
 const es=events([fixture('a'),fixture('b',{first_name:'Bob'})]);es.push({kind:'claims',payload:{member_id:'b',code:'A1C-LAB',service_date:'2026-12-17',received_date:'2026-12-18'}});
 assert.deepEqual(build(es).members[0].open_gaps,['EED']);assert.deepEqual(build(es),build(es.reverse()));
 es.push({kind:'claims',payload:{member_id:'a',code:'EED',service_date:'2026-12-15'}});assert.deepEqual(build(es).members[0].open_gaps,['EED']);
});
test('priority risk, gaps, never contacted, stable ties, consent/enrollment/review exclusions',()=>{
 const base={care_manager:'M',risk_level:'High',enrollment_status:'active',outreach_opt_out:false,review_required:false,open_gaps:['EED'],last_contact_at:null};
 const rows=[{...base,id:'b'},{...base,id:'a'},{...base,id:'c',risk_level:'Very High'},{...base,id:'d',outreach_opt_out:true},{...base,id:'e',enrollment_status:'pending'},{...base,id:'f',review_required:true},{...base,id:'g',last_contact_at:'2026-12-24T00:00:00Z'}];
 assert.deepEqual(worklist(rows,'M',new Date('2026-12-25')).map(x=>x.id),['c','a','b','g']);
});
test('ingest replay leaves counts and member values unchanged',async()=>{
 assert.equal((await post('ingest',batch([fixture('a'),fixture('b',{first_name:'Bob'})]))).status,200);
 const first=(await post('members/lookup',{id:'a'})).body;
 const replay=await post('ingest',batch([fixture('b',{first_name:'Bob'}),fixture('a')]));assert.equal(replay.body.inserted_events,0);assert.equal(replay.body.members,1);assert.deepEqual((await post('members/lookup',{id:'b'})).body,first);
});
test('tenant isolation protects lookup, writes, search and status',async()=>{
 assert.equal((await post('members/lookup',{id:'a'},other)).status,404);
 assert.equal((await post('outcomes',{member_id:'a',outcome:'reached',request_id:randomUUID()},other)).status,404);
 assert.equal((await post('members/search',{care_manager:'Manager Test',measure:'GSD'},other)).body.data.length,0);
 assert.equal((await post('ingest',{...batch([fixture('c')]),tenant:'one'},other)).status,400);
});
test('outcomes are durable, retry safe and survive rebuilding/merging and app restart',async()=>{
 const v={member_id:'b',outcome:'reached',request_id:randomUUID()};assert.equal((await post('outcomes',v)).status,201);assert.equal((await post('outcomes',v)).status,201);
 await post('ingest',batch([fixture('0',{first_name:'Bob'})]));
 const restarted=createApp(db,{log:()=>{}});const r=await request(restarted).post('/v1/outcomes/history').set('Authorization','Bearer '+token).send({member_id:'0'});assert.equal(r.body.data.length,1);
 assert.equal((await post('members/lookup',{id:'a'})).body.last_contact_outcome,'reached');
});
test('sanitized failures, logs, status and readiness',async()=>{
 const r=await post('ingest',{sensitive:'SHOULD_NOT_LOG'});assert.equal(r.status,400);assert(!JSON.stringify(r.body).includes('SHOULD_NOT_LOG'));
 assert.equal((await post('status',{})).body.failed,true);assert(!JSON.stringify(logs).includes('Invented'));assert(!JSON.stringify(logs).includes('SHOULD_NOT_LOG'));
 assert.equal((await request(app).get('/health')).status,200);assert.equal((await request(app).get('/ready')).status,200);
 const broken=createApp({query:()=>{throw Error('secret')}},{log:()=>{}});assert.equal((await request(broken).get('/ready')).status,503);
});
test('session idle timeout and logout',async()=>{
 await db.query("UPDATE sessions SET last_seen=now()-interval '16 minutes' WHERE actor='two'");assert.equal((await post('status',{},other)).status,401);
 assert.equal((await post('logout',{})).status,204);assert.equal((await post('status',{})).status,401);
});
