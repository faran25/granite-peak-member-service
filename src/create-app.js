import express from 'express';
import {randomUUID} from 'node:crypto';
import {z} from 'zod';
import {auth,login} from './auth.js';
import {ingestSchema,worklist,measures} from './domain.js';
import {ingest,lookup,lock,rebuild,recordFailure,AppError} from './store.js';
import {transaction} from './db.js';
export function createApp(db,{log=line=>console.log(JSON.stringify(line))}={}){
 const app=express();app.disable('x-powered-by');
 app.use((req,res,next)=>{req.requestId=randomUUID();const start=Date.now();res.set({'X-Request-ID':req.requestId,'Cache-Control':'no-store','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer','Content-Security-Policy':"default-src 'none'; style-src 'unsafe-inline'; form-action 'none'; frame-ancestors 'none'"});
 res.on('finish',()=>log({event:'request',request_id:req.requestId,route:req.route?.path||'unmatched',method:['GET','POST'].includes(req.method)?req.method:'other',status:res.statusCode,duration_ms:Date.now()-start}));next();});
 app.use(express.json({limit:'512kb'}));
 app.get('/health',(_,res)=>res.json({status:'ok'}));
 app.get('/ready',async(req,res,next)=>{try{const r=await db.query('SELECT version FROM schema_migrations WHERE version=1');if(r.rows.length!==1)throw new Error('schema');res.json({status:'ready'});}catch{next(new AppError(503,'not_ready'));}});
 app.get('/',(_,res)=>res.type('html').send(`<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Granite Peak | Service status</title><style>body{font:18px system-ui;max-width:760px;margin:10vh auto;padding:24px;background:#f3f5f2;color:#173d36}a{color:#246853}small{color:#52665f}</style><small>GRANITE PEAK COMMUNITY HEALTH PLAN</small><h1>Member ingest &amp; merge service</h1><p>The API is running. Database readiness is checked separately.</p><p><a href="/health">Health</a> · <a href="/ready">Database readiness</a> · <a href="https://github.com/faran25/granite-peak-member-service">API documentation</a></p><p>Authorized administrators can inspect ingestion freshness and failures using <code>POST /v1/status</code>. Member access requires a server-issued session.</p><small>Assessment service · No member information is displayed publicly.</small></html>`));
 app.post('/v1/session',async(req,res,next)=>{try{const v=z.object({actor:z.string().min(1).max(160),password:z.string().min(1).max(256)}).strict().parse(req.body);res.json(await login(db,v.actor,v.password));}catch(e){next(e);}});
 app.use('/v1',auth(db));
 app.post('/v1/logout',async(req,res,next)=>{try{await db.query('DELETE FROM sessions WHERE token_hash=$1',[req.tokenHash]);res.status(204).end();}catch(e){next(e);}});
 app.post('/v1/ingest',async(req,res,next)=>{try{
 if(req.actor.role!=='admin')throw new AppError(403,'forbidden');
 const parsed=ingestSchema.safeParse(req.body);if(!parsed.success){await recordFailure(db,req.actor.tenant,'invalid_ingest');throw new AppError(400,'invalid_request');}
 res.json(await ingest(db,req.actor.tenant,parsed.data));}catch(e){next(e);}});
 app.post('/v1/members/lookup',async(req,res,next)=>{try{const {id}=z.object({id:z.string().min(1).max(160)}).strict().parse(req.body);res.json(await lookup(db,req.actor.tenant,id));}catch(e){next(e);}});
 app.post('/v1/members/search',async(req,res,next)=>{try{const v=z.object({care_manager:z.string().min(1).max(160),measure:z.enum(measures),limit:z.number().int().min(1).max(100).default(50),offset:z.number().int().min(0).max(2000).default(0)}).strict().parse(req.body);
 const r=await db.query(`SELECT data FROM members WHERE tenant=$1 AND data->>'care_manager'=$2 AND (data->'open_gaps') ? $3 ORDER BY id LIMIT $4 OFFSET $5`,[req.actor.tenant,v.care_manager,v.measure,v.limit,v.offset]);res.json({data:r.rows.map(r=>r.data),limit:v.limit,offset:v.offset});}catch(e){next(e);}});
 app.post('/v1/worklist',async(req,res,next)=>{try{const v=z.object({care_manager:z.string().min(1).max(160)}).strict().parse(req.body);const r=await db.query(`SELECT data FROM members WHERE tenant=$1 AND data->>'care_manager'=$2`,[req.actor.tenant,v.care_manager]);res.json({as_of:new Date().toISOString(),data:worklist(r.rows.map(r=>r.data),v.care_manager)});}catch(e){next(e);}});
 app.post('/v1/outcomes',async(req,res,next)=>{try{const v=z.object({member_id:z.string().min(1).max(160),outcome:z.enum(['reached','no_answer','voicemail','declined','wrong_number']),request_id:z.string().uuid()}).strict().parse(req.body);
 const result=await transaction(db,async c=>{await lock(c,req.actor.tenant);const m=await lookup(c,req.actor.tenant,v.member_id);
 const existing=(await c.query('SELECT * FROM outcomes WHERE id=$1 AND tenant=$2',[v.request_id,req.actor.tenant])).rows[0];
 if(existing){if(existing.member_id!==m.id||existing.outcome!==v.outcome||existing.actor!==req.actor.id)throw new AppError(409,'idempotency_conflict');return {id:existing.id};}
 if(m.outreach_opt_out||m.enrollment_status!=='active'||m.review_required)throw new AppError(409,'not_contactable');
 await c.query('INSERT INTO outcomes VALUES($1,$2,$3,$4,$5,$6,now())',[v.request_id,req.actor.tenant,m.id,m.source_ids[0],req.actor.id,v.outcome]);await rebuild(c,req.actor.tenant);return {id:v.request_id};});res.status(201).json(result);}catch(e){next(e);}});
 app.post('/v1/outcomes/history',async(req,res,next)=>{try{const v=z.object({member_id:z.string().min(1).max(160)}).strict().parse(req.body);const m=await lookup(db,req.actor.tenant,v.member_id);const r=await db.query('SELECT id,actor,outcome,occurred_at FROM outcomes WHERE tenant=$1 AND member_id=$2 ORDER BY occurred_at,id',[req.actor.tenant,m.id]);res.json({data:r.rows});}catch(e){next(e);}});
 app.post('/v1/status',async(req,res,next)=>{try{if(req.actor.role!=='admin')throw new AppError(403,'forbidden');const r=await db.query('SELECT last_success,last_failure,snapshot_date,error_code FROM ingest_status WHERE tenant=$1',[req.actor.tenant]);const s=r.rows[0]||{};res.json({...s,stale:!s.last_success||Date.now()-new Date(s.last_success)>86400000,failed:!!s.error_code});}catch(e){next(e);}});
 app.use((req,res)=>res.status(404).json({error:'not_found',request_id:req.requestId}));
 app.use((e,req,res,next)=>{const status=e instanceof z.ZodError?400:e instanceof AppError?e.status:e.type==='entity.too.large'?413:e.type==='entity.parse.failed'?400:500;res.status(status).json({error:e instanceof AppError?e.code:status<500?'invalid_request':'internal_error',request_id:req.requestId});});
 return app;
}
