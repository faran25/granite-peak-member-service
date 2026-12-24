import express from 'express';
import {pathToFileURL} from 'node:url';
import {createApp} from './create-app.js';
import {pool} from './db.js';
const app=createApp(pool,{app:express()});
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href)app.listen(process.env.PORT||3000,()=>console.log(JSON.stringify({event:'server_started'})));
export default app;
