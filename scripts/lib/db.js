import pg from 'pg';
const connectionString=process.env.DATABASE_URL?.replace(/sslmode=(require|prefer|verify-ca)/,'sslmode=verify-full');
export const pool = new pg.Pool({connectionString,max:3,idleTimeoutMillis:10000,connectionTimeoutMillis:5000,statement_timeout:15000,application_name:'granite-member-service'});
pool.on('error',()=>console.error(JSON.stringify({event:'database_pool_error'})));
export async function transaction(db, fn) {
 const c=await db.connect();
 try {await c.query('BEGIN'); const result=await fn(c); await c.query('COMMIT'); return result;}
 catch(e){await c.query('ROLLBACK');throw e;} finally {c.release();}
}
