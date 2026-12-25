import {readFile} from 'node:fs/promises';
import {pool,transaction} from './lib/db.js';
await transaction(pool,async c=>{await c.query('SELECT pg_advisory_xact_lock(10101)');for(const file of ['001_initial.sql','002_auth_limits_redirects.sql','003_outcome_tenant_key.sql','004_demo_workspaces.sql','005_v2_event_identity.sql'])await c.query(await readFile(new URL('../migrations/'+file,import.meta.url),'utf8'));});
await pool.end(); console.log('Migrations applied');
