import {createHash} from 'node:crypto';
export const hash=x=>createHash('sha256').update(typeof x==='string'?x:canonical(x)).digest('hex');
export function canonical(x){return JSON.stringify(x===null?null:Array.isArray(x)?x.map(v=>JSON.parse(canonical(v))):typeof x==='object'?Object.fromEntries(Object.keys(x).sort().map(k=>[k,JSON.parse(canonical(x[k]))])):x);}
