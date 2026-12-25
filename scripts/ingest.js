import {readFile,writeFile} from 'node:fs/promises';
const {SERVICE_URL:url,INGEST_ACTOR:actor,INGEST_PASSWORD:password}=process.env;
if(!url||!actor||!password)throw new Error('Set SERVICE_URL, INGEST_ACTOR, INGEST_PASSWORD');
const response=await fetch(url+'/v1/session',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({actor,password})});
if(!response.ok)throw new Error('Authentication failed');const {token}=await response.json();
for(const file of process.argv.slice(2)){
 const raw=JSON.parse(await readFile(file,'utf8'));const body=raw.schema_version?raw:{kind:raw.snapshot_date?'members':'claims',feed:'veridian',data:raw.data,...(raw.snapshot_date?{snapshot_date:raw.snapshot_date}:{})};
 const r=await fetch(url+'/v1/ingest',{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+token},body:JSON.stringify(body)});
 if(!r.ok)throw new Error('Ingest failed with HTTP '+r.status);const v=await r.json();console.log(JSON.stringify({inserted_events:v.inserted_events,members:v.members}));
}
await fetch(url+'/v1/logout',{method:'POST',headers:{Authorization:'Bearer '+token}});
