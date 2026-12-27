'use strict';
// Writes synthetic data. Only run against the isolated acceptance stack.
const assert=require('node:assert/strict');
const {randomUUID}=require('node:crypto');
const {setTimeout:sleep}=require('node:timers/promises');
const base='http://127.0.0.1:18091';
const pass=process.env.RAGDIFF_TEST_ADMIN_PASSWORD;
const id=randomUUID().slice(0,8),user='smoke-'+id,password=randomUUID();
let admin='',member='';
async function api(path,{method='GET',body,token=admin,project,code=200,key}={}){
  const headers={'Content-Type':'application/json'};
  if(token) headers.Authorization='Bearer '+token;
  if(project) headers['X-Project-Id']=String(project);
  if(key) headers['Idempotency-Key']=key;
  const r=await fetch(base+'/api/'+path,{method,headers,body:body&&JSON.stringify(body),signal:AbortSignal.timeout(15000)});
  assert.equal(r.status,code,method+' '+path+' HTTP '+r.status);
  return r.json().catch(()=>null);
}
const login=async(username,password)=>api('auth/login',{method:'POST',body:{username,password}});
async function main(){
  assert.ok(pass,'set RAGDIFF_TEST_ADMIN_PASSWORD');
  assert.equal((await api('auth/status')).team,true);
  await api('history',{code:401});
  await api('auth/login',{method:'POST',body:{username:'admin',password:'wrong'},code:401});
  admin=(await login('admin',pass)).token;
  assert.equal(admin.split('.').length,3);
  await api('auth/me',{token:admin.slice(0,-6),code:401});
  await api('history',{code:400});
  const create=async(path,name)=>(await api('auth/'+path,{method:'POST',body:{name}})).projectId;
  const a=await create('workspaces','验收空间-'+id);
  const space=(await api('auth/me')).projects.find(p=>p.id===a).workspaceId;
  const b=await create('workspaces/'+space+'/projects','独立项目-'+id);
  const grant=(project,role,initialPassword)=>api('auth/members',{method:'PUT',project,body:{username:user,role,initialPassword}});
  await grant(a,'VIEWER',password);
  member=(await login(user,password)).token;
  const profile=await api('auth/me',{token:member});
  assert.deepEqual(profile.projects.map(p=>p.id),[a]);
  await api('datasets',{token:member,project:b,code:403});
  await api('auth/members',{token:member,project:a,code:403});
  await api('auth/workspaces',{token:member,method:'POST',body:{name:'unauthorized'},code:403});
  await api('datasets/demo',{token:member,project:a,method:'POST',code:403});
  await api('evaluate?save=true',{token:member,project:a,method:'POST',body:require('../examples/demo.json'),code:403});
  await api('evaluate',{token:member,project:a,method:'POST',body:require('../examples/demo.json')});
  const lab={datasetId:'demo',version:1,k:2,
    baseline:{split:'FIXED',size:64,overlap:0,search:'BM25',rerank:false,answer:'EXTRACT'},
    candidate:{split:'RECURSIVE',size:96,overlap:12,search:'HYBRID',rerank:true,answer:'EXTRACT'}};
  await api('lab/run',{project:a,token:member,method:'POST',body:lab,code:403});
  await grant(a,'EDITOR');
  const paired=await api('lab/run',{project:a,token:member,method:'POST',body:lab});
  assert.equal(paired.paired,7);
  const labResult='history/'+paired.id+'/result';
  assert.deepEqual((await api(labResult,{project:a})).lab.candidate.strategy,lab.candidate);
  await api(labResult,{project:b,code:404});
  assert.equal((await api('insights/'+paired.id,{project:a})).report.total,7);
  const set=await api('datasets/demo',{token:member,project:a,method:'POST'});
  await api('datasets/'+set.id,{project:b,code:404});
  assert.equal((await api('datasets',{project:b})).items.length,0);
  const enqueue=project=>api('batches/demo',{project,method:'POST',key:id,code:202});
  const job=await enqueue(a);
  assert.equal((await enqueue(a)).id,job.id);
  const other=await enqueue(b);
  assert.notEqual(other.id,job.id);
  await api('batches/'+job.id,{project:b,code:404});
  await api('batches/'+job.id,{project:b,method:'DELETE',code:404});
  const monitor=await api('monitors',{method:'POST',project:b,body:{name:'验收',mode:'DEMO',intervalMinutes:60,webhook:false,policy:require('../examples/regression-policy.json')}});
  await api('monitors/'+monitor.id+'/runs',{method:'POST',body:{},project:a,code:404});
  const triggered=await api('monitors/'+monitor.id+'/runs',{method:'POST',body:{},project:b});
  await grant(b,'VIEWER');
  await api('datasets/demo',{project:b,token:member,method:'POST',code:403});
  const target=(await api('auth/members',{project:a})).find(m=>m.username===user);
  await api('auth/members/'+target.userId,{project:a,method:'DELETE'});
  await api('datasets',{token:member,project:a,code:403});
  await api('auth/password',{token:member,method:'PUT',body:{current:password,replacement:randomUUID()}});
  await api('auth/me',{token:member,code:401});
  let state;
  for(let i=0;i<90;i++){
    await sleep(500);state=await api('monitors',{project:b});
    if(state.runs[0]?.decision)break;
  }
  assert.equal(state.runs[0]?.decision?.status,'PASS');
  assert.equal(state.runs[0].jobId,triggered.jobId);
  assert.equal((await api('monitors',{project:a})).runs.length,0);
  assert.equal((await api('history',{project:a})).total,2);
  assert.equal((await api('history',{project:b})).total,2);
  await api('history/'+job.id+'/result',{project:b,code:404});
  await api('insights/'+job.id,{project:b,code:404});
  assert.equal((await api('insights/'+job.id,{project:a})).report.total,18);
  const spec=await (await fetch(base+'/v3/api-docs')).json();
  assert.ok(spec.paths['/api/batches/run'].post.security[0].project);
  assert.ok(spec.paths['/api/batches/run'].post.requestBody);
  assert.ok(spec.paths['/api/lab/run'].post.security[0].project);
  await api('auth/logout',{method:'POST'});
  await api('auth/me',{code:401});
  console.log('PASS login, revocation, project roles, workspace isolation, immutable history, queue, monitor, Swagger · paths',Object.keys(spec.paths).length);
}
main().catch(e=>{console.error(e.message);process.exitCode=1});
