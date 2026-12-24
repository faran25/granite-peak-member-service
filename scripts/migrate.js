import {readFile} from 'node:fs/promises';
import {pool,transaction} from '../src/db.js';
await transaction(pool,async c=>{await c.query('SELECT pg_advisory_xact_lock(10101)');await c.query(await readFile(new URL('../migrations/001_initial.sql',import.meta.url),'utf8'));});
await pool.end(); console.log('Migration 1 applied');
