// Aggregate-only local validation; never prints input values or validation payloads.
import {readFile} from 'node:fs/promises';
import {ingestSchema,build} from '../src/domain.js';
const events=[];let invalid=0;const fields={};
for(const file of process.argv.slice(2)){
 const raw=JSON.parse(await readFile(file,'utf8'));const input={kind:raw.snapshot_date?'members':'claims',feed:'veridian',data:raw.data,...(raw.snapshot_date?{snapshot_date:raw.snapshot_date}:{})};
 const r=ingestSchema.safeParse(input);if(!r.success){invalid++;for(const i of r.error.issues){const field=i.path.filter(x=>typeof x==='string').join('.');fields[field]=(fields[field]||0)+1;}}else for(const payload of r.data.data)events.push({kind:r.data.kind,payload:{...payload,...(raw.snapshot_date?{snapshot_date:raw.snapshot_date}:{})}});
}
const {members,aliases}=build(events);
const claims=events.filter(e=>e.kind==='claims');
console.log(JSON.stringify({invalid_files:invalid,invalid_fields:fields,source_members:aliases.size,golden_members:members.length,review_required:members.filter(m=>m.review_required).length,opted_out:members.filter(m=>m.outreach_opt_out).length,unresolved_claims:claims.filter(c=>!aliases.has(c.payload.member_id)).length}));
