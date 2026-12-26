// Run from the repository root with Node 20+, Java 17+, a built JAR and dedicated test services.
'use strict';
const assert = require('node:assert/strict');
const {spawn} = require('node:child_process');
const {once} = require('node:events');
const {randomUUID} = require('node:crypto');
const {setTimeout: sleep} = require('node:timers/promises');
const http = require('node:http');
const plan = {...require('../examples/suite.json'),concurrency:1,retries:0};
const samples = require('../examples/demo.json').cases;
const keys = [];
const mock = http.createServer(async (req,res)=>{
  let raw='';
  for await (const chunk of req) raw+=chunk;
  const {id,topK}=JSON.parse(raw);
  keys.push(req.headers['idempotency-key']);
  const run=samples.find(s=>s.id===id)[req.url.slice(1)];
  await sleep(170);
  res.end(JSON.stringify({...run,id,retrieved:run.retrieved.slice(0,topK)}));
});
let proc;
const base='http://127.0.0.1:18976/api/batches/';
async function api(path,opts) {
  const response=await fetch(base+path,{...opts,signal:AbortSignal.timeout(5000)});
  assert.ok(response.ok, path+' HTTP '+response.status);
  return response.json();
}
async function until(fn) {
  for (let i=0;i<250;i++) {
    const value=await fn();
    if (value) return value;
    await sleep(200);
  }
  throw Error('Timed out');
}
async function boot() {
  const env = {...process.env};
  for (const k of Object.keys(env)) if (k.startsWith('RAGDIFF_')) delete env[k];
  const url='http://127.0.0.1:'+mock.address().port;
  const e=process.env;
  assert.match(e.RAGDIFF_TEST_DB_URL,/\/ragdiff_test\?/);
  assert.ok(e.RAGDIFF_TEST_REDIS_PORT && e.RAGDIFF_TEST_DB_PASSWORD);
  Object.assign(env,{
    RAGDIFF_DB_URL:e.RAGDIFF_TEST_DB_URL, RAGDIFF_DB_PASSWORD:e.RAGDIFF_TEST_DB_PASSWORD,
    RAGDIFF_REDIS_HOST:'127.0.0.1', RAGDIFF_REDIS_PORT:e.RAGDIFF_TEST_REDIS_PORT,
    RAGDIFF_REDIS_PASSWORD:e.RAGDIFF_TEST_REDIS_PASSWORD||'',
    RAGDIFF_BASELINE_URL:url+'/baseline', RAGDIFF_CANDIDATE_URL:url+'/candidate'
  });
  proc=spawn('java',['-jar','target/ragdiff.jar','--server.port=18976'],{env,stdio:'inherit',windowsHide:true});
  await until(async()=>{
    assert.equal(proc.exitCode,null);
    const config=await api('config').catch(()=>null);
    return config?.queue && config.baseline===mock.address().address+':'+mock.address().port;
  });
}
async function stop() {
  if (proc && proc.exitCode===null && proc.signalCode===null) {
    const exited=once(proc,'exit');
    proc.kill('SIGKILL');
    await exited;
  }
}
async function main() {
  mock.listen(0,'127.0.0.1');
  await once(mock,'listening');
  await boot();
  const opts={method:'POST',headers:{'Content-Type':'application/json','Idempotency-Key':randomUUID()},body:JSON.stringify(plan)};
  const {id}=await api('run',opts);
  assert.equal((await api('run',opts)).id,id);
  const before=await until(async()=>{ const p=await api(id); return p.completed>=5 && p; });
  const second=await api('demo',{method:'POST'});
  assert.equal(second.phase,'QUEUED');
  assert.equal((await api(second.id,{method:'DELETE'})).phase,'CANCELLED');
  await stop();
  console.log('Stopped after',before.completed,'saved calls');
  await boot();
  await until(async()=> (await api(id)).phase==='DONE');
  const report=await api(id+'/result');
  assert.equal(report.paired,plan.cases.length);
  assert.equal(report.attempts,plan.cases.length*2);
  assert.equal((await api(second.id)).phase,'CANCELLED');
  assert.equal(new Set(keys).size,report.attempts);
  for(let i=0;i<before.completed;i++) assert.equal(keys.filter(k=>k===id+'-'+i).length,1);
  console.log('PASS: saved calls were not repeated, distinct keys:',new Set(keys).size,'HTTP requests:',keys.length);
}
main().catch(e=>{console.error(e);process.exitCode=1;}).finally(async()=>{await stop();mock.close();});
