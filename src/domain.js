import {createHash} from 'node:crypto';
import {z} from 'zod';
export const hash=x=>createHash('sha256').update(typeof x==='string'?x:canonical(x)).digest('hex');
export function canonical(x){return JSON.stringify(x===null?null:Array.isArray(x)?x.map(v=>JSON.parse(canonical(v))):typeof x==='object'?Object.fromEntries(Object.keys(x).sort().map(k=>[k,JSON.parse(canonical(x[k]))])):x);}
const date=z.string().regex(/^\d{4}-\d{2}-\d{2}$/).refine(x=>!isNaN(Date.parse(x))&&new Date(x).toISOString().slice(0,10)===x);
const time=z.string().datetime({offset:true});
const text=z.string().trim().min(1).max(160);
export const measures=['EED','GSD','BCS-E'];
const consent=z.union([z.boolean(),z.number(),z.string()]).transform((v,ctx)=>{
 const s=String(v).trim().toLowerCase();if(['true','1','y','yes'].includes(s))return true;if(['false','0','n','no',''].includes(s))return false;
 ctx.addIssue({code:'custom',message:'Invalid consent'});return z.NEVER;
});
export const memberSchema=z.object({member_id:text,first_name:text.nullish(),last_name:text.nullish(),birth_year:z.number().int().min(1900).max(2026).nullish(),sex:text.nullish(),phone:z.string().max(80).nullish(),preferred_language:text.nullish(),care_manager:text.nullish(),risk_level:z.enum(['Low','Moderate','High','Very High']).nullish(),open_gaps:z.array(z.enum(measures)).max(3).transform(v=>[...new Set(v)].sort()).nullish(),outreach_opt_out:consent.nullish(),enrollment_status:z.enum(['active','pending','deceased']).nullish(),last_contact_at:time.nullable(),last_contact_outcome:text.nullish()}).strict();
export const claimSchema=z.object({member_id:text,code:text,service_date:date,received_date:date,note:z.string().max(2000).nullish()}).strict().refine(c=>c.service_date<=c.received_date);
export const ingestSchema=z.discriminatedUnion('kind',[
 z.object({kind:z.literal('members'),feed:z.literal('veridian'),snapshot_date:date,data:z.array(memberSchema).min(1).max(200)}).strict(),
 z.object({kind:z.literal('claims'),feed:z.literal('veridian'),data:z.array(claimSchema).min(1).max(200)}).strict()
]);
const nick={betty:'elizabeth',eliza:'elizabeth',tom:'thomas',tommy:'thomas',dick:'richard',rick:'richard',joe:'joseph',joey:'joseph',chuck:'charles',charlie:'charles',kate:'katherine',kathy:'katherine',cathy:'katherine',catherine:'katherine',tony:'anthony',andy:'andrew',becky:'rebecca',chris:'christopher',dot:'dorothy',nan:'nancy',peggy:'margaret',maggie:'margaret',jen:'jennifer',jenny:'jennifer',deb:'deborah',debbie:'deborah',jack:'john',johnny:'john',steve:'steven',ron:'ronald',don:'donald',bob:'robert',bobby:'robert',rob:'robert',liz:'elizabeth',beth:'elizabeth',bill:'william',will:'william',jim:'james',jimmy:'james',mike:'michael',sue:'susan',pat:'patricia'};
const norm=s=>String(s??'').normalize('NFKD').replace(/[\u0300-\u036f]/g,'').toLowerCase().replace(/[^a-z0-9]/g,'');
export function identity(m){let p=String(m.phone??'').replace(/\D/g,'');if(p.length===11&&p[0]==='1')p=p.slice(1);const n=norm(m.first_name);const name=n&&norm(m.last_name)&&m.birth_year?[nick[n]||n,norm(m.last_name),m.birth_year].join('|'):null;return {name,phone:p.length===10&&!/^0+$/.test(p)?p:null};}
export const claimMap=Object.freeze({'EED':'EED','GSD':'GSD','BCS-E':'BCS-E','A1C-LAB':'GSD'});
// Rebuild from immutable evidence, so arrival order and replay cannot change values.
export function build(events,local=[]){
 const records=events.filter(e=>e.kind==='members').map(e=>e.payload);const claims=events.filter(e=>e.kind==='claims').map(e=>e.payload);
 const parent=new Map();const find=x=>{if(!parent.has(x))parent.set(x,x);if(parent.get(x)!==x)parent.set(x,find(parent.get(x)));return parent.get(x);};
 const join=(a,b)=>{a=find(a);b=find(b);if(a!==b)parent.set(a<b?b:a,a<b?a:b);};
 const keys=new Map(), sourceKeys=new Map();
 for(const r of records){const i=identity(r);if(i.name&&i.phone){if(!sourceKeys.has(r.member_id))sourceKeys.set(r.member_id,new Set());sourceKeys.get(r.member_id).add(i.name+'|'+i.phone);}}
 for(const r of records){find(r.member_id);const i=identity(r);if(i.name&&i.phone&&sourceKeys.get(r.member_id)?.size===1){const k=i.name+'|'+i.phone;if(keys.has(k))join(r.member_id,keys.get(k));else keys.set(k,r.member_id);}}
 const groups=new Map();for(const r of records){const root=find(r.member_id);if(!groups.has(root))groups.set(root,[]);groups.get(root).push(r);}
 const aliases=new Map(), members=[];
 for(const [root,rs] of groups){
  const id='g_'+hash(root).slice(0,32);const source_ids=[...new Set(rs.map(r=>r.member_id))].sort();for(const s of source_ids)aliases.set(s,id);
  const ordered=[...rs].sort((a,b)=>(Date.parse(a.last_contact_at||a.snapshot_date)-Date.parse(b.last_contact_at||b.snapshot_date))||hash(a).localeCompare(hash(b)));
  const m={};for(const r of ordered)for(const [k,v] of Object.entries(r))if(v!==null&&v!==undefined)m[k]=v;
  const gapRows=[...rs].filter(r=>r.open_gaps!=null).sort((a,b)=>a.snapshot_date.localeCompare(b.snapshot_date)||((Date.parse(a.last_contact_at)||0)-(Date.parse(b.last_contact_at)||0))||hash(a).localeCompare(hash(b)));
  const gapRow=gapRows.at(-1);m.open_gaps=[...(gapRow?.open_gaps||[])];m.snapshot_date=[...rs.map(r=>r.snapshot_date)].sort().at(-1);
  m.outreach_opt_out=rs.some(r=>r.outreach_opt_out===true)||!rs.some(r=>typeof r.outreach_opt_out==='boolean');
  m.enrollment_status=rs.some(r=>r.enrollment_status==='deceased')?'deceased':rs.some(r=>r.enrollment_status==='pending')?'pending':rs.some(r=>r.enrollment_status==='active')?'active':'pending';
  m.open_gaps=m.open_gaps.filter(g=>!claims.some(c=>source_ids.includes(c.member_id)&&claimMap[c.code]===g&&c.service_date>=(gapRow?.snapshot_date||m.snapshot_date)));
  const history=local.filter(o=>source_ids.includes(o.source_anchor)).sort((a,b)=>new Date(a.occurred_at)-new Date(b.occurred_at)||a.id.localeCompare(b.id));
  const latest=history.at(-1);if(latest&&(!m.last_contact_at||new Date(latest.occurred_at)>=new Date(m.last_contact_at))){m.last_contact_at=new Date(latest.occurred_at).toISOString();m.last_contact_outcome=latest.outcome;}
  delete m.member_id;Object.assign(m,{id,source_ids,review_required:source_ids.some(s=>sourceKeys.get(s)?.size>1)});members.push(m);
 }
 for(let a=0;a<members.length;a++)for(let b=a+1;b<members.length;b++){
  const ia=groups.get(find(members[a].source_ids[0])).map(identity),ib=groups.get(find(members[b].source_ids[0])).map(identity);
  if(ia.some(x=>ib.some(y=>(x.name&&x.name===y.name)||(x.phone&&x.phone===y.phone))))members[a].review_required=members[b].review_required=true;
 }
 return {members:members.sort((a,b)=>a.id.localeCompare(b.id)),aliases};
}
export function worklist(members,manager,asof=new Date()){
 const risk={'Very High':4,High:3,Moderate:2,Low:1};
 return members.filter(m=>m.care_manager===manager&&m.enrollment_status==='active'&&!m.outreach_opt_out&&!m.review_required&&m.open_gaps.length).map(m=>{
 const days=m.last_contact_at?Math.max(0,Math.min(365,Math.floor((asof-new Date(m.last_contact_at))/86400000))):366;
 return {...m,priority_score:(risk[m.risk_level]||0)*10000+m.open_gaps.length*1000+days};
 }).sort((a,b)=>b.priority_score-a.priority_score||a.id.localeCompare(b.id));
}
