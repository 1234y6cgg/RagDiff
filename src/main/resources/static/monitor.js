'use strict';
const $=id=>document.getElementById(id);
const names={recall:'召回率',answerF1:'答案 F1',ndcg:'nDCG',mrr:'MRR',precision:'精确率',exactMatch:'完全匹配',
  citationRecall:'引用召回率',citationPrecision:'引用精确率',abstention:'拒答准确率',p95Ms:'P95 延迟',
  faithfulness:'忠实度',relevance:'相关性',hallucinationRate:'幻觉率'};
const modes={DEMO:'本机演示',LIVE:'真实接口',JUDGE:'接口 + 裁判'};
const states={PASS:'通过',BLOCK:'拦截',ERROR:'异常',QUEUED:'排队中',CALLING:'评测中',JUDGING:'裁判中',DONE:'判定中',FAILED:'失败',CANCELLED:'取消'};
const sources={LIMIT:'绝对阈值',BASELINE:'同批基线',PREVIOUS:'上次通过'};
const colors={PASS:'up',BLOCK:'down',ERROR:'down'};
const deliveries={NONE:'未发送',PENDING:'等待投递',FAILED:'投递失败',SENT:'已送达'};
const lower=m=>m==='p95Ms'||m==='hallucinationRate';
const safe=s=>String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const time=ms=>new Date(ms).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false});
const fmt=(m,x)=>x==null?'—':m==='p95Ms'?+x.toFixed(2)+' ms':+(x*100).toFixed(2)+'%';
const pill=(s,color='flat')=>'<span class="pill '+color+'">'+safe(s)+'</span>';
const status=s=>pill(states[s]||'未运行',colors[s]);
const blank=text=>'<div class="blank">'+text+'</div>';
let data,selected,chosen,revision=0;
const base='/api/monitors';
async function api(path,method='GET',body){
  const response=await fetch(path,{method,headers:body?{'Content-Type':'application/json'}:{},body:body?JSON.stringify(body):undefined});
  const result=await response.json().catch(()=>null);
  if(!response.ok)throw new Error(result?.error||'请求失败 · HTTP '+response.status);
  return result;
}
function error(e){$('error').hidden=!e;$('error').textContent=e?.message||''}
async function reload(force=false){
  const current=++revision;
  try{
    const next=await api(base);
    if(current!==revision)return;
    if(!force&&JSON.stringify(next)===JSON.stringify(data))return;
    data=next;
    error(null);
    render();
  }catch(e){error(e)}
}
function stats(){
  const runs=data.runs, plans=data.schedules;
  const items=[
    ['定时运行',plans.filter(s=>s.enabled).length+' / '+plans.length,'up','M12 3a9 9 0 1 0 .01 0M12 6v6l4 2'],
    ['门禁通过',runs.filter(r=>r.decision?.status==='PASS').length,'up','M3 12l6 6L21 6'],
    ['退化与异常',runs.filter(r=>r.decision&&r.decision.status!=='PASS').length,'down','M12 3L2 21h20ZM12 9v5m0 2v2'],
    ['通知失败',runs.filter(r=>r.delivery==='FAILED').length,'flat','M2 5h20v14H2ZM2 5l10 8L22 5']
  ];
  $('summary').innerHTML=items.map(([label,value,color,icon])=>'<article class="box"><span class="icon '+color+
    '"><svg aria-hidden="true" viewBox="0 0 24 24"><path d="'+icon+'"/></svg></span><div><div class="sub">'+label+'</div><strong>'+value+'</strong></div></article>').join('');
}
function ruleText(r){
  return '<span>'+names[r.metric]+(r.limit!=null?(lower(r.metric)?' ≤ ':' ≥ ')+fmt(r.metric,r.limit):'')+
    (r.maxRegression!=null?' · 允许退化 '+(r.metric==='p95Ms'?fmt(r.metric,r.maxRegression):+(r.maxRegression*100).toFixed(3)+' 个百分点'):'')+'</span>';
}
function verdict(d,job){
  const failures=d.checks.filter(c=>!c.passed).length;
  const rows=[...d.checks].sort((a,b)=>Number(a.passed)-Number(b.passed));
  const info=d.issues.concat(failures?[failures+' 项检查未通过']:d.status==='PASS'?[rows.length+' 项检查全部通过']:[]);
  return '<div class="result '+colors[d.status]+'"><strong>'+states[d.status]+'</strong><span>'+safe(info.join(' · '))+'</span>'+
    (job?'<a href="/insights.html?id='+encodeURIComponent(job)+'">链路诊断 ↗</a><a href="/?history='+encodeURIComponent(job)+'">实验详情 ↗</a>':'')+'</div>'+
    (rows.length?'<div class="check head"><span>指标</span><span>检查依据</span><span>参考值</span><span>放行线</span><span>实际值</span></div>':'')+
    rows.map(c=>'<div class="check"><b>'+names[c.metric]+'</b><span>'+sources[c.source]+'</span><span>'+fmt(c.metric,c.reference)+'</span><span>'+
      (c.operator==='<='?'≤ ':'≥ ')+fmt(c.metric,c.threshold)+'</span>'+pill(fmt(c.metric,c.actual),c.passed?'up':'down')+'</div>').join('');
}
function render(){
  stats();
  $('service').textContent=data.enabled?'队列已连接':'本机预览';
  $('create').disabled=!data.enabled;
  const plan=data.schedules.find(s=>s.id===selected)||data.schedules[0];
  selected=plan?.id;
  $('plans').innerHTML=data.schedules.map(s=>'<button class="plan" data-id="'+s.id+'" aria-pressed="'+(s.id===selected)+'"><b>'+safe(s.settings.name)+'</b>'+
    '<span>'+status(s.activeId?'CALLING':s.lastStatus)+(s.enabled?'每 '+s.settings.intervalMinutes+' 分钟':'已暂停')+'</span></button>').join('')||blank('暂无回归计划');
  const all=data.runs.filter(r=>r.monitorId===selected);
  const filter=$('filter').value;
  const runs=all.filter(r=>!filter||r.decision&&(filter==='alert'?r.decision.status!=='PASS':r.decision.status==='PASS'));
  const current=runs.find(r=>r.jobId===chosen)||runs[0];
  $('runs').innerHTML=runs.map(r=>'<button class="log" data-job="'+r.jobId+'" aria-pressed="'+(current===r)+'"><b>'+time(r.startedMs)+
    '</b><span>'+(r.automatic?'定时':'手动')+'</span>'+status(r.decision?.status||r.phase)+'<span class="'+(r.delivery==='FAILED'?'down':'sub')+'">'+
    (r.eventType==='RECOVERED'?'恢复 · ':'')+deliveries[r.delivery]+(r.attempts?' × '+r.attempts:'')+'</span><span>›</span></button>').join('')||blank('暂无匹配记录');
  if(!plan){
    $('detail').innerHTML=blank('<strong>从一次本机试跑开始</strong>用 18 道模拟客服问题查看门禁如何拦截退化。<br>'+
      (data.enabled?'新建计划后，可手动执行或启用定时评测。':'使用 start-queue.ps1 启动 MySQL 和 Redis 后可创建定时计划。'));
    return;
  }
  const s=plan.settings;
  $('detail').innerHTML='<div class="line heading"><h2>'+safe(s.name)+'</h2><div class="actions"><button id="toggle">'+(plan.enabled?'暂停定时':'启用定时')+
    '</button><button id="run" class="primary" '+(plan.activeId?'disabled>执行中':'>立即执行')+'</button></div></div>'+
    '<div class="meta">'+modes[s.mode]+' · '+safe(plan.title)+' · '+plan.total+' 题 · 每 '+s.intervalMinutes+' 分钟 · Webhook '+(s.webhook?'开启':'关闭')+
    (plan.enabled?' · 下次 '+time(plan.nextMs):' · 定时已暂停')+'</div><div class="policy">'+s.policy.rules.map(ruleText).join('')+'</div>'+
    (!current?blank('暂无当前筛选条件下的结果。可先立即执行一次。'):
     '<div class="line sub">'+time(current.startedMs)+(current.automatic?' · 定时执行':' · 手动执行')+
      (current.previousId?'<a class="link" href="/?history='+encodeURIComponent(current.previousId)+'">参考实验 ↗</a>':' · 无历史参考')+'</div>'+
      (current.decision?verdict(current.decision,current.phase==='DONE'?current.jobId:null):
        '<div class="result flat">'+status(current.phase)+'<a href="/batch.html#'+encodeURIComponent(current.jobId)+'">查看队列 ↗</a></div>'));
  $('toggle').onclick=()=>action(plan,false);
  $('run').onclick=()=>action(plan,true);
}
async function action(plan,run){
  if(plan.settings.mode!=='DEMO'&&(run||!plan.enabled)&&!confirm('将调用实际配置的接口，可能产生费用。确认继续？'))return;
  $('detail').inert=true;
  try{
    await api(base+'/'+plan.id+(run?'/runs':''),run?'POST':'PUT',run?{}:{enabled:!plan.enabled});
    chosen=null;$('filter').value='';await reload(true);
  }catch(e){error(e)}finally{$('detail').inert=false}
}
$('refresh').onclick=()=>reload(true);
$('plans').onclick=e=>{
  const button=e.target.closest('[data-id]');
  if(button){selected=button.dataset.id;chosen=null;$('filter').value='';render()}
};
$('runs').onclick=e=>{
  const button=e.target.closest('[data-job]');
  if(button){chosen=button.dataset.job;render()}
};
$('filter').onchange=()=>{chosen=null;render()};
$('preview').onclick=async()=>{
  $('preview').disabled=true;$('output').textContent='正在运行本机批量评测…';$('sample').showModal();
  try{
    $('output').innerHTML=verdict(await api(base+'/preview','POST',{rules:[
      {metric:'recall',limit:1,maxRegression:0.02},{metric:'answerF1',limit:0.7},{metric:'ndcg',maxRegression:0.03}]}));
  }catch(e){$('output').textContent=e.message}finally{$('preview').disabled=false}
};
$('dismiss').onclick=()=>$('sample').close();
function addRule(metric,limit='',change=''){
  const row=document.createElement('div');row.className='rule';
  row.innerHTML='<select aria-label="指标">'+Object.entries(names).map(([key,label])=>'<option value="'+key+'">'+label+(lower(key)?' ≤':' ≥')+'</option>').join('')+
    '</select><input type="number" aria-label="绝对阈值" min="0" step="any"><input type="number" aria-label="允许退化" min="0" step="any"><button type="button" aria-label="移除指标">×</button>';
  const [select,a,b,del]=row.children;
  select.value=metric||Object.keys(names).find(key=>![...$('rules').querySelectorAll('select')].some(x=>x.value===key))||'recall';
  function bounds(){for(const el of [a,b]){el.max=select.value==='p95Ms'?'':'1';el.placeholder=el.max?'0–1':'ms'}}
  select.onchange=()=>{a.value=b.value='';bounds()};
  a.value=limit;b.value=change;bounds();del.onclick=()=>row.remove();$('rules').append(row);
}
$('add').onclick=()=>addRule();
$('mode').onchange=()=>{$('live').disabled=$('live').hidden=$('mode').value==='DEMO'};
$('dataset').onchange=async()=>{
  const id=$('dataset').value;$('version').replaceChildren();
  if(!id)return;
  try{
    const list=await api('/api/datasets/'+id+'/versions');
    if(id===$('dataset').value)for(const v of list)$('version').add(new Option('v'+v.number+' · '+v.count+' 题',v.number));
  }catch(e){$('invalid').textContent=e.message}
};
$('create').onclick=async()=>{
  $('config').reset();$('mode').onchange();$('rules').replaceChildren();$('invalid').textContent='';
  addRule('recall',0.8,0.02);addRule('answerF1',0.7,0.02);
  $('hook').disabled=!data.webhook;$('hookState').textContent=data.webhook?'已配置':'服务端未配置';
  $('dataset').replaceChildren(new Option('请选择数据集',''));$('version').replaceChildren();
  $('editor').showModal();
  try{
    const library=await api('/api/datasets');
    for(const item of library.items)if(!item.archived&&item.latest)$('dataset').add(new Option(item.name,item.id));
  }catch(e){$('invalid').textContent=e.message}
};
$('close').onclick=()=>$('editor').close();
$('config').onsubmit=async e=>{
  e.preventDefault();$('invalid').textContent='';
  const mode=$('mode').value;
  const rules=[...$('rules').children].map(row=>{
    const [metric,a,b]=row.children;
    return {metric:metric.value,limit:a.value===''?null:+a.value,maxRegression:b.value===''?null:+b.value};
  });
  const spec={name:$('title').value.trim(),intervalMinutes:+$('interval').value,mode,webhook:$('hook').checked,policy:{rules}};
  if(mode!=='DEMO')Object.assign(spec,{datasetId:$('dataset').value,version:+$('version').value,k:+$('top').value,difficulty:$('level').value||null});
  $('save').disabled=true;
  try{
    selected=(await api(base,'POST',spec)).id;
    $('editor').close();$('filter').value='';chosen=null;await reload(true);$('plans').scrollLeft=0;
  }catch(e){$('invalid').textContent=e.message}finally{$('save').disabled=false}
};
reload();
setInterval(()=>{if(!document.hidden&&!$('editor').open)reload()},4000);
