// Opt-in physical Android integration lab. All files live in the supplied directory.
// `node tools/android-codex-lab.mjs <private-lab-directory> [standin|live]`
// live uses a private, temporary copy of the existing local Codex login; never prints it.
import { copyFileSync, chmodSync, mkdirSync, readFileSync, writeFileSync, unlinkSync, existsSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { homedir } from 'node:os';
import { randomBytes, createHash } from 'node:crypto';
import { createServer, request } from 'node:http';
import { startAppServer, lockdownArgs, resolveCodexBin } from '../codex-app-server.mjs';
import { startHost } from '../host.mjs';
import { startFakeRelay } from '../test/support/fake-relay.mjs';

if (!process.argv[2] || ![undefined, 'standin', 'live'].includes(process.argv[3])) {
  console.error('Usage: node tools/android-codex-lab.mjs <fresh-private-directory> [standin|live]');
  process.exit(2);
}
const root = resolve(process.argv[2]);
if (existsSync(root) && readdirSync(root).length) {
  console.error('Use a fresh empty lab directory; refusing to reuse or overwrite an earlier run.');
  process.exit(2);
}
const live = process.argv[3] === 'live';
process.umask(0o077);
for (const p of [root, join(root,'home'), join(root,'work'), join(root,'state')]) mkdirSync(p,{recursive:true,mode:0o700});
const home = join(root,'home'), work = join(root,'work'), socket = join(root,'c.sock');
const marker = randomBytes(4).toString('hex').toUpperCase();
const seedAnswer = `SEED${marker}`, expectedAnswer = `REPLY${marker}`;
const followUp = 'Replace the SEED prefix in your previous answer with REPLY. Preserve its exact identifier. Reply with that word only. Do not use tools.';
let mock, relay, host, seed, checker;
let seedComplete;
const seedDone = new Promise((resolve,reject)=>{seedComplete=resolve;setTimeout(()=>reject(new Error('seed timed out')),120000).unref();});
async function control(body) {
  return new Promise((resolve,reject)=>{
    const payload=JSON.stringify(body);
    const req=request({socketPath:socket,path:'/',method:'POST',headers:{'Content-Length':Buffer.byteLength(payload)}},res=>{
      let data='';res.on('data',x=>data+=x);res.on('end',()=>resolve(JSON.parse(data)));
    });req.on('error',reject);req.end(payload);
  });
}
async function shutdown() {
  host?.stop(); await seed?.stop(); await checker?.stop(); await relay?.stop();
  mock?.closeAllConnections();mock?.close();
  for(const name of ['auth.json']){try{unlinkSync(join(home,name));}catch{}}
  for(const name of ['phone-config.json']){try{unlinkSync(join(root,name));}catch{}}
}
process.on('SIGTERM',()=>shutdown().finally(()=>process.exit(0)));
process.on('SIGINT',()=>shutdown().finally(()=>process.exit(0)));
try {
  let config;
  if(live){
    const source=readFileSync(join(homedir(),'.codex','config.toml'),'utf8').split('\n[')[0];
    const model=/^model\s*=\s*"([\w./-]+)"\s*$/m.exec(source)?.[1];
    if(!model) throw new Error('No configured Codex model');
    copyFileSync(join(homedir(),'.codex','auth.json'),join(home,'auth.json'));chmodSync(join(home,'auth.json'),0o600);
    config=`model = ${JSON.stringify(model)}\nmodel_reasoning_effort = "low"\ncli_auth_credentials_store = "file"\n`;
  } else {
    let calls=0;
    mock=createServer(async(req,res)=>{
      for await(const _ of req){}
      if(req.method!=='POST'||!req.url.endsWith('/responses')){res.writeHead(404).end();return;}
      calls++;const text=calls===1?seedAnswer:expectedAnswer;const id=`resp-${calls}`,itemId=`msg-${calls}`;
      res.writeHead(200,{'Content-Type':'text/event-stream'});
      const emit=(type,fields)=>res.write(`event: ${type}\ndata: ${JSON.stringify({type,...fields})}\n\n`);
      emit('response.created',{response:{id}});
      emit('response.output_item.added',{item:{type:'message',role:'assistant',id:itemId,content:[]}});
      for(const part of [text.slice(0,5),text.slice(5)]){await new Promise(r=>setTimeout(r,250));emit('response.output_text.delta',{item_id:itemId,output_index:0,content_index:0,delta:part});}
      emit('response.output_item.done',{item:{type:'message',role:'assistant',id:itemId,content:[{type:'output_text',text}]}});
      emit('response.completed',{response:{id,usage:{input_tokens:1,output_tokens:1,total_tokens:2}}});res.end();
    });
    await new Promise(r=>mock.listen(0,'127.0.0.1',r));
    config=`model = "standin"\nmodel_provider = "standin"\n[model_providers.standin]\nname="standin"\nbase_url="http://127.0.0.1:${mock.address().port}/v1"\nwire_api="responses"\nrequires_openai_auth=false\n`;
  }
  config+=`\n[projects.${JSON.stringify(work)}]\ntrust_level="trusted"\n`;
  writeFileSync(join(home,'config.toml'),config,{mode:0o600});
  const bin=resolveCodexBin();if(!bin)throw new Error('Codex not available');
  const env={...process.env,CODEX_HOME:home,MAGPIE_CODEX_BIN:bin};
  seed=startAppServer({bin,env,args:lockdownArgs(),onNotification(method,params){if(method==='turn/completed')seedComplete(params.turn);}});
  await seed.ready;
  const {thread}=await seed.request('thread/start',{cwd:work,approvalPolicy:'never',approvalsReviewer:'user',sandbox:'read-only'});
  await seed.request('turn/start',{threadId:thread.id,approvalPolicy:'never',approvalsReviewer:'user',sandboxPolicy:{type:'readOnly',networkAccess:false},input:[{type:'text',text:`Remember the identifier ${marker}. Reply with exactly ${seedAnswer}. Do not use tools.`,text_elements:[]}]});
  const turn=await seedDone;if(turn.status!=='completed')throw new Error('Seed turn did not complete');
  const original=await seed.request('thread/turns/list',{threadId:thread.id,limit:10,itemsView:'full',sortDirection:'asc'});
  if(!original.data.some(t=>t.items.some(i=>i.type==='agentMessage'&&i.text===seedAnswer)))throw new Error('Seed answer mismatch');
  await seed.stop();seed=null;
  relay=await startFakeRelay();
  host=startHost(join(root,'state'),socket,{relay:{endpoint:relay.endpoint,useTls:false},codex:{env,enabled:true}});
  for(let i=0;i<100;i++){if((await control({action:'status'}).catch(()=>({}))).status==='online')break;await new Promise(r=>setTimeout(r,100));}
  const issued=await control({action:'issue'});if(!issued.link)throw new Error('Pairing not ready');
  writeFileSync(join(root,'phone-config.json'),JSON.stringify({pairing:issued.link,threadId:thread.id,seedAnswer,followUp,expectedAnswer}),{mode:0o600});
  writeFileSync(join(root,'metadata.json'),JSON.stringify({threadId:thread.id,seedAnswer,followUp,expectedAnswer,relayPort:Number(relay.endpoint.split(':').at(-1)),mode:live?'live-model':'standin-model'}),{mode:0o600});
  console.log(JSON.stringify({ready:true,mode:live?'live-model':'standin-model',relayPort:Number(relay.endpoint.split(':').at(-1)),threadHash:createHash('sha256').update(thread.id).digest('hex').slice(0,10)}));
} catch(error){console.error('Lab startup failed: '+error.message);await shutdown();process.exitCode=1;}
