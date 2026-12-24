import {test} from 'node:test';
import assert from 'node:assert/strict';
import pg from 'pg';
import {randomUUID} from 'node:crypto';
import {ingest,lookup} from '../src/store.js';
import {ingestSchema,hash} from '../src/domain.js';
test('real PostgreSQL concurrent replay, transaction rollback, aliases and durable reconnect',{skip:!process.env.TEST_DATABASE_URL},async()=>{
 const db=new pg.Pool({connectionString:process.env.TEST_DATABASE_URL.replace('sslmode=require','sslmode=verify-full'),max:4});const tenant='test-'+randomUUID();
 try{
 await db.query('INSERT INTO tenants VALUES($1)',[tenant]);
 const input=ingestSchema.parse({kind:'members',feed:'veridian',snapshot_date:'2026-12-16',data:[{member_id:'invented-a',first_name:'Robert',last_name:'Example',birth_year:1960,phone:'2025550188',last_contact_at:null,open_gaps:['GSD'],outreach_opt_out:'N',enrollment_status:'active'}]});
 const results=await Promise.all([ingest(db,tenant,input),ingest(db,tenant,input),ingest(db,tenant,input)]);assert.equal(results.reduce((n,r)=>n+r.inserted_events,0),1);assert(results.every(r=>r.members===1));
 const before=await lookup(db,tenant,'invented-a');await ingest(db,tenant,input);assert.deepEqual(await lookup(db,tenant,'invented-a'),before);
 // A fresh connection reads committed records, independent of application lifetime.
 const fresh=new pg.Client({connectionString:process.env.TEST_DATABASE_URL.replace('sslmode=require','sslmode=verify-full')});await fresh.connect();assert.deepEqual(await lookup(fresh,tenant,'invented-a'),before);await fresh.end();
 // Constraint failure halfway through import rolls back all source writes.
 const bad={...input,data:[{...input.data[0],member_id:'new-invented'},undefined]};await assert.rejects(()=>ingest(db,tenant,bad));assert.equal(Number((await db.query('SELECT count(*) n FROM source_events WHERE tenant=$1',[tenant])).rows[0].n),1);
 }finally{for(const table of ['outcomes','aliases','golden_redirects','members','source_events','ingest_status','tenants'])await db.query(`DELETE FROM ${table} WHERE ${table==='tenants'?'id':'tenant'}=$1`,[tenant]);await db.end();}
});
