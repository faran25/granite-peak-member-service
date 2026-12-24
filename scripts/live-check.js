// Never prints member data, credentials, bodies or source paths.
import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import {performance} from 'node:perf_hooks';
import {hash} from './lib/hash.js';
import {pool} from './lib/db.js';
const requestIds=[];
const url=process.env.SERVICE_URL||'https://granite-peak-member-service.vercel.app';
async function call(path,body,token){const r=await fetch(url+path,{method:body?'POST':'GET',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},...(body?{body:JSON.stringify(body)}:{})});assert(r.ok,'Unexpected HTTP status '+r.status);if(path==='/v1/members/lookup')requestIds.push(r.headers.get('x-request-id'));return r.json();}
try{
 assert.equal((await call('/health')).status,'ok');assert.equal((await call('/ready')).status,'ready');
 const {token}=await call('/v1/session',{actor:process.env.BOOTSTRAP_ACTOR,password:process.env.BOOTSTRAP_PASSWORD});
 const inputs=[];for(const f of ['members_page_1','members_page_2','members_page_3','recent_claims']){const raw=JSON.parse(await readFile('.local/input/'+f+'.json','utf8'));inputs.push({kind:raw.snapshot_date?'members':'claims',feed:'veridian',data:raw.data,...(raw.snapshot_date?{snapshot_date:raw.snapshot_date}:{})});}
 let result;for(const input of inputs)result=await call('/v1/ingest',input,token);
 const rows=async()=> (await pool.query('SELECT id,data FROM members WHERE tenant=$1 ORDER BY id',[process.env.BOOTSTRAP_TENANT])).rows;
 const digest=hash(await rows());const replay=await Promise.all(inputs.map(input=>call('/v1/ingest',input,token)));assert(replay.every(r=>r.inserted_events===0));assert.equal(hash(await rows()),digest);
 const timings=[];for(let i=0;i<30;i++){const start=performance.now();await call('/v1/members/lookup',{id:inputs[0].data[0].member_id},token);timings.push(performance.now()-start);}
 timings.sort((a,b)=>a-b);const p95=Math.round(timings[Math.ceil(timings.length*0.95)-1]);
 let previous;try{previous=JSON.parse(await readFile('.local/persistence.json','utf8'));}catch{}
 if(process.argv.includes('--verify-persistence')){assert(previous);assert.equal(previous.digest,digest);}
 await writeFile('.local/lookup-requests.json',JSON.stringify({request_ids:requestIds}),{mode:0o600});
 await writeFile('.local/persistence.json',JSON.stringify({digest,members:result.members}),{mode:0o600});
 console.log(JSON.stringify({health:'ok',readiness:'ready',members:result.members,concurrent_replay:'unchanged',lookup_samples:timings.length,lookup_p95_ms:p95,persistence:process.argv.includes('--verify-persistence')?'verified':'baseline_saved'}));
 await fetch(url+'/v1/logout',{method:'POST',headers:{Authorization:'Bearer '+token}});
}finally{await pool.end();}
