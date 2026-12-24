import {pool,transaction} from './lib/db.js';
import {passwordHash} from './lib/password.js';
const {BOOTSTRAP_TENANT:tenant,BOOTSTRAP_ACTOR:actor,BOOTSTRAP_PASSWORD:password,BOOTSTRAP_ROLE:role='admin'}=process.env;
if(!tenant||!actor||!password||password.length<16||!['admin','manager'].includes(role))throw new Error('Set bootstrap tenant, actor, password (16+ characters), and role');
await transaction(pool,async c=>{await c.query('INSERT INTO tenants VALUES($1) ON CONFLICT DO NOTHING',[tenant]);await c.query('INSERT INTO actors VALUES($1,$2,$3,$4)',[actor,tenant,passwordHash(password),role]);});await pool.end();console.log('Actor provisioned');
