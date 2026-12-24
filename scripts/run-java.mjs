// Optional local helper: load ignored environment files without shell interpolation.
import {spawn} from 'node:child_process';
for(const file of ['.env.local',...(process.argv.includes('--bootstrap')?['.local/reviewer.env']:[])]){try{process.loadEnvFile(file);}catch{}}
const args=process.argv.slice(2).filter(x=>x!=='--bootstrap');
const child=spawn(args.shift()||'java',args,{stdio:'inherit',env:process.env});child.on('exit',code=>process.exit(code??1));
