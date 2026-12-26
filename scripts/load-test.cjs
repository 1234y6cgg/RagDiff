'use strict';
// Closed-loop, bounded load against the dedicated local Compose test stack.
const fs=require('node:fs');
const assert=require('node:assert/strict');
const {performance}=require('node:perf_hooks');
const base='http://127.0.0.1:18091/api/';
const fixture=JSON.stringify(require('../examples/demo.json'));
const quick=process.argv.includes('--quick');
const project=1;
const headers={'Content-Type':'application/json','X-Project-Id':String(project)};

async function measure(path,count,concurrency){
  const options=path==='evaluate'?{method:'POST',body:fixture,headers}:{headers};
  const times=[];
  let failed=0,next=0;
  async function worker(){
    while(next++<count){
      const start=performance.now();
      try{
        const response=await fetch(base+path,{...options,signal:AbortSignal.timeout(10000)});
        const payload=await response.json();
        if(response.status!==200 || (path==='evaluate'?payload.rows?.length!==18:!Array.isArray(payload.items)))failed++;
      }catch{failed++}
      times.push(performance.now()-start);
    }
  }
  const start=performance.now();
  await Promise.all(Array.from({length:concurrency},worker));
  const elapsed=performance.now()-start;
  assert.equal(times.length,count);
  times.sort((a,b)=>a-b);
  const percentile=p=>+times[Math.ceil(times.length*p)-1].toFixed(2);
  return {path,count,concurrency,failed,elapsedMs:Math.round(elapsed),okPerSecond:+((count-failed)*1000/elapsed).toFixed(2),
    p50Ms:percentile(.5),p95Ms:percentile(.95),p99Ms:percentile(.99)};
}
async function main(){
  const password=process.env.RAGDIFF_TEST_ADMIN_PASSWORD;
  assert.ok(password,'Set RAGDIFF_TEST_ADMIN_PASSWORD');
  const response=await fetch(base+'auth/login',{method:'POST',headers,body:JSON.stringify({username:'admin',password})});
  assert.equal(response.status,200);
  headers.Authorization='Bearer '+(await response.json()).token;
  const list=await (await fetch(base+'history',{headers})).json();
  if(list.total===0){
    const seed=await fetch(base+'history/examples',{headers,method:'POST'});
    assert.equal(seed.status,200);
  }
  const result={date:new Date().toISOString(),node:process.version,mode:'team',fixture:'examples/demo.json',
    historyRows:(await (await fetch(base+'history',{headers})).json()).total,appCpus:2,appMemoryMiB:1024,tests:[]};
  for(const path of ['history','evaluate']){
    const warm=await measure(path,quick?4:100,4);
    assert.equal(warm.failed,0,'warmup failed');
    for(const c of quick?[4]:[1,8,16]){
      const sample=await measure(path,quick?20:path==='history'?2400:1200,c);
      result.tests.push(sample);
      console.log(JSON.stringify(sample));
    }
  }
  fs.mkdirSync('reports',{recursive:true});
  fs.writeFileSync('reports/load-test.json',JSON.stringify(result,null,2)+'\n');
  if(result.tests.some(t=>t.failed))process.exitCode=1;
}
main().catch(e=>{console.error(e.message);process.exitCode=1});
