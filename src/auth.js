import {randomBytes,scryptSync,timingSafeEqual} from 'node:crypto';
import {hash} from './domain.js';
import {AppError} from './store.js';
export function passwordHash(password){const salt=randomBytes(16).toString('hex');return salt+':'+scryptSync(password,salt,64).toString('hex');}
export function verifyPassword(password,stored){const [salt,key]=stored.split(':');return timingSafeEqual(scryptSync(password,salt,64),Buffer.from(key,'hex'));}
const dummy=passwordHash('not-a-real-password');
export async function login(db,actor,password){
 const bucket=hash(actor);
 const limit=await db.query(`INSERT INTO login_limits VALUES($1,1,now()+interval '15 minutes') ON CONFLICT(key) DO UPDATE SET attempts=CASE WHEN login_limits.reset_at<now() THEN 1 ELSE login_limits.attempts+1 END, reset_at=CASE WHEN login_limits.reset_at<now() THEN now()+interval '15 minutes' ELSE login_limits.reset_at END RETURNING attempts`,[bucket]);
 if(limit.rows[0].attempts>10)throw new AppError(429,'login_rate_limited');
 const a=(await db.query('SELECT * FROM actors WHERE id=$1',[actor])).rows[0];
 if(!verifyPassword(password,a?.password_hash||dummy)||!a)throw new AppError(401,'unauthorized');
 const token=randomBytes(32).toString('base64url');
 await db.query(`INSERT INTO sessions VALUES($1,$2,now(),now()+interval '8 hours')`,[hash(token),a.id]);
 return {token,expires_in:28800,idle_timeout:900};
}
export function auth(db){return async(req,res,next)=>{
 try{const token=req.headers.authorization?.match(/^Bearer ([A-Za-z0-9_-]{43})$/)?.[1];if(!token)throw new AppError(401,'unauthorized');
 const r=await db.query(`UPDATE sessions s SET last_seen=now() FROM actors a WHERE s.actor=a.id AND s.token_hash=$1 AND s.last_seen>now()-interval '15 minutes' AND s.expires_at>now() RETURNING a.id,a.tenant,a.role`,[hash(token)]);
 if(!r.rows.length)throw new AppError(401,'unauthorized');req.actor=r.rows[0];req.tokenHash=hash(token);next();
 }catch(e){next(e);}
};}
