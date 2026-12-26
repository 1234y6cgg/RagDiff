'use strict';
const $ = id => document.getElementById(id);
const phases = {QUEUED:'排队中',CALLING:'请求中',JUDGING:'裁判评审中',SCORING:'计算中',DONE:'已完成',SAVING:'保存中',SAVE_FAILED:'未入库',
  CANCELLING:'正在取消',CANCELLED:'已取消',FAILED:'执行异常'};
let config, template, uploaded, isDemo = true, result, active, polling;
const plan = () => isDemo ? template : uploaded;
async function request(path, options) {
  const response = await fetch('/api/batches/'+path,options);
  if (response.status===404) throw Error('批次已过期或被替换，请重新运行。');
  const body = await response.json();
  if (!response.ok) throw Object.assign(Error(body.error || '请求失败'),{retryable:response.status===503});
  return body;
}
function error(e) {
  $('error').textContent = e.message;
  $('error').hidden = false;
}
function settings() {
  const p = plan();
  $('custom').hidden = isDemo;
  $('demo').setAttribute('aria-pressed',isDemo);
  $('live').setAttribute('aria-pressed',!isDemo);
  $('name').textContent = p?.name || '请上传题集';
  $('spec').textContent = p ? p.cases.length+' 题　·　'+p.baseline+' → '+p.candidate+'　·　K = '+p.k : '';
  $('workers').value = p?.concurrency ?? 4;
  $('limit').textContent = $('workers').value;
  $('config').textContent = config.enabled ? config.baseline+' → '+config.candidate+'。'+
    (config.judge ? '裁判 '+config.judge : '裁判未配置') : config.message;
  $('judge').disabled = !config.judge;
  $('start').disabled = !isDemo && (!config.enabled || !p);
  $('explain').textContent = isDemo ? '在本机通过 HTTP 回放两组模拟回答。耗时为实测值，不调用外部模型。' :
    '每次超时 '+(p?.timeoutMs ?? 30000)+' ms，最多重试 '+(p?.retries ?? 0)+' 次。两版接口共享并发上限。';
  if (!result && !active) $('done').textContent = '0 / '+(p ? p.cases.length*2 : 0);
}
function busy(flag) {
  $('options').disabled = flag && !config.queue;
  $('cancel').hidden = !flag;
  $('start').hidden = flag && !config.queue;
}
function progress(p) {
  $('phase').textContent = phases[p.phase];
  $('done').textContent = p.completed+' / '+p.total;
  $('bad').textContent = p.failures;
  $('attempts').textContent = p.attempts;
  $('elapsed').textContent = (p.elapsedMs/1000).toFixed(2)+' s';
  const judging = p.phase==='JUDGING';
  $('progress').value = judging ? p.judgeCompleted/p.judgeTotal : p.completed/p.total;
  $('note').textContent = judging ? '裁判处理进度 '+p.judgeCompleted+' / '+p.judgeTotal+'（包括拒答跳过）' :
    (p.mode==='DEMO' ? '本机演示' : '真实接口')+'　·　'+p.id.slice(0,8)+'　·　'+phases[p.phase];
  const step = p.phase==='DONE'?3:judging||p.phase==='SCORING'?2:1;
  [...$('steps').children].forEach((el,i)=>el.classList.toggle('active',i<step));
}
function table() {
  const items = result?.calls || [];
  const list = $('trace');
  list.replaceChildren();
  let rows = 0;
  for (let i=0;i<items.length;i+=2) {
    const a=items[i], b=items[i+1], failed=a.error || b.error;
    if ($('failOnly').checked && !failed) continue;
    const tr = list.insertRow();
    const duration = call => call.error || call.elapsedMs+' ms'+(call.attempts===0?'（复用）':'');
    for (const value of [a.id,duration(a),duration(b),a.attempts+' / '+b.attempts]) tr.insertCell().textContent=value;
    const pill=document.createElement('b');
    pill.className='pill '+(failed?'down':'up');
    pill.textContent=failed?'已排除':'已配对';
    tr.insertCell().append(pill);
    rows++;
  }
  $('count').textContent=rows;
  $('empty').hidden=rows>0;
  $('empty').textContent=result?'没有符合条件的记录':'暂无运行记录';
}
function finish(value) {
  result = value;
  $('complete').hidden = false;
  $('resultTitle').textContent = result.name+' · 已配对 '+result.paired+' / '+result.total+' 题';
  $('pass').textContent = ['通过','异常','门槛未通过','裁判异常','接口异常'][result.exitCode];
  $('pass').className = 'pill '+(result.passed?'up':'down');
  $('open').hidden = $('records').hidden = !result.report;
  $('open').href = '/?batch='+result.id;
  $('insights').href='/insights.html?id='+encodeURIComponent(result.id);
  $('note').textContent = (result.mode==='DEMO'?'本机演示':'真实接口')+'　·　并发上限 '+result.concurrency+
    '　·　耗时包含重试等待。失败的题目不计入分数。';
  const analysis=result.report?.judge?.analysis;
  $('batchUsage').hidden=!analysis;
  if (analysis) {
    const t=CostView.totals(CostView.lines(analysis));
    $('batchUsage').textContent=analysis.models.length+' 个裁判 · 已知 '+(t.input+t.output)+' Token · 已知费用估算 '+
      CostView.money(t.cost).replace("&lt;","<")+'（'+t.priced+'/'+t.calls+' 次可计费） · 复用 '+t.reused+' 次。打开逐题对比可查看明细。';
  }
  const m = result.report?.metrics || {};
  const keys = [['recall','召回率'],['answerF1','回答 F1'],['ndcg','nDCG'],['p95Ms','P95 延迟']];
  if (result.report?.judge) keys.push(['faithfulness','忠实度'],['relevance','相关性'],['hallucinationRate','疑似幻觉率']);
  $('metrics').replaceChildren();
  for (const [key,label] of keys) {
    if (!m[key]) continue;
    const div=document.createElement('div'), span=document.createElement('span'), strong=document.createElement('strong');
    span.textContent='候选 '+label;
    strong.textContent=key==='p95Ms'?m[key].candidate+' ms':(m[key].candidate*100).toFixed(1)+'%';
    div.append(span,strong);
    $('metrics').append(div);
  }
  table();
}
let selected, generation=0, submitting=false, queueVersion='';
function recovery(p) {
  const retry = config.queue && (p.code>=3 || ['CANCELLED','FAILED'].includes(p.phase));
  $('recovery').hidden = !retry && !p.parentId;
  $('retry').hidden = !retry;
  const info = [];
  if (p.parentId) info.push('源批次 '+p.parentId.slice(0,8)+' · 复用 '+p.reused+' 项');
  if (p.judgeFailures) info.push('裁判异常 '+p.judgeFailures+' 项');
  if (retry) info.push('补跑保留原报告，每批只生成一个后续批次');
  $('resumeInfo').textContent=info.join(' · ');
}

async function refreshQueue() {
  if (!config.queue) return;
  try {
    const jobs = await request('queue');
    const pending = jobs.filter(p=>p.phase==='QUEUED').length;
    const running = jobs.filter(p=>['CALLING','JUDGING'].includes(p.phase)).length;
    $('queueCount').textContent=running+' 运行中 · '+pending+' 排队中';
    $('queueHint').textContent='最近 50 批 · Redis 调度 · MySQL 断点保存';
    const version=selected+JSON.stringify(jobs.map(p=>[p.id,p.phase,p.completed,p.judgeCompleted,p.code]));
    if (version===queueVersion) return;
    queueVersion=version;
    const list=$('jobs'), position=list.scrollTop;
    list.replaceChildren();
    if (!jobs.length) list.textContent='暂无批次，提交后可在这里切换任务。';
    for (const p of jobs) {
      const item=document.createElement('button');
      item.className='job';
      item.setAttribute('aria-current',p.id===selected);
      item.onclick=()=>watch(p.id);
      const label=p.phase==='DONE'?['通过','','未达标','裁判异常','接口异常'][p.code]:phases[p.phase];
      const fields=[p.id.slice(0,8),p.name,p.phase==='JUDGING'?p.judgeCompleted+' / '+p.judgeTotal+' 评审':p.completed+' / '+p.total+' 请求',
        p.parentId?'复用 '+p.reused+' 项':({DEMO:'本机演示',LIVE:'双接口',JUDGE:'双接口 + 裁判'})[p.mode],
        (p.elapsedMs/1000).toFixed(1)+' s',label];
      fields.forEach((v,i)=>{
        const el=document.createElement(['code','b'][i]||'span');
        el.textContent=v;
        if (i===5) el.className='pill '+(p.code===0?'up':p.code>0||p.phase==='FAILED'?'down':'chip');
        else if (i>1) el.className='sub';
        item.append(el);
      });
      list.append(item);
    }
    list.scrollTop=position;
  } catch(e) { $('queueHint').textContent='暂时无法刷新队列，正在重连…'; }
}

function watch(id) {
  clearTimeout(polling);
  selected=active=id;
  generation++;
  history.replaceState(null,'','#'+id);
  result=null;
  $('error').hidden=$('complete').hidden=$('recovery').hidden=true;
  $('failOnly').checked=false;
  table();
  busy(true);
  refreshQueue();
  poll(generation,id);
}

async function poll(version,id) {
  const later=ms=>{ polling=setTimeout(()=>poll(version,id),ms); };
  try {
    const p = await request(id);
    if (version!==generation) return;
    $('error').hidden=true;
    progress(p);
    recovery(p);
    if (p.phase==='DONE'||p.phase==='SAVE_FAILED') {
      const value=await request(id+'/result');
      if (version!==generation) return;
      finish(value);
      if (p.phase==='SAVE_FAILED') error(Error('写入 MySQL 失败，请立即下载完整报告。'));
    } else if (!['CANCELLED','FAILED'].includes(p.phase)) {
      later(450);
      return;
    }
    if (p.phase==='FAILED') error(Error('执行中断，请检查服务和接口配置后补跑。'));
  } catch(e) {
    if (version!==generation) return;
    error(e);
    if (config.queue && (e instanceof TypeError || e.retryable)) { later(2000); return; }
  }
  active=null;
  busy(false);
  refreshQueue();
}
async function submit(path, options) {
  if (submitting) return;
  submitting=true;
  $('start').disabled=$('retry').disabled=true;
  try {
    const p=await request(path,{method:'POST',...options});
    watch(p.id);
  } catch(e) { error(e); }
  finally {
    submitting=false;
    $('start').disabled=!isDemo && (!config.enabled || !uploaded);
    $('retry').disabled=false;
  }
}
$('start').onclick = async () => {
  const concurrency=Number($('workers').value);
  const judge=$('judge').checked;
  if (!isDemo && !confirm('即将向 '+config.baseline+' 和 '+config.candidate+' 发送 '+uploaded.cases.length+
    ' 道问题。'+(judge?'还会向 '+config.judge+' 发送问题、回答及文档原文。':'')+'接口可能收费。继续运行？')) return;
  const headers=config.queue?{'Idempotency-Key':crypto.randomUUID()}:{};
  if (isDemo) await submit('demo?concurrency='+concurrency,{headers});
  else await submit('run?judge='+judge,{headers:{...headers,'Content-Type':'application/json'},
    body:JSON.stringify({...uploaded,concurrency})});
};
$('retry').onclick=()=>{
  if (selected && confirm('仅补跑失败或未完成项，真实接口可能收费。已补跑过的批次将直接打开后续任务。继续？'))
    submit(selected+'/retry');
};
$('cancel').onclick = async () => {
  if (!active) return;
  try { await request(active,{method:'DELETE'}); } catch(e) { error(e); }
};
function save(obj,label) {
  const a=document.createElement('a');
  a.href=URL.createObjectURL(new Blob([JSON.stringify(obj,null,2)],{type:'application/json'}));
  a.download='ragdiff-'+label+'-'+result.id.slice(0,8)+'.json';
  a.click();
  setTimeout(()=>URL.revokeObjectURL(a.href),1000);
}
$('save').onclick=()=>save(result,'batch');
$('records').onclick=()=>save(result.experiment,'records');
$('demo').onclick=()=>{isDemo=true;settings();};
$('live').onclick=()=>{isDemo=false;settings();};
$('workers').oninput=()=>{$('limit').textContent=$('workers').value;};
$('failOnly').onchange=table;
$('help').onclick=()=>document.querySelector('dialog').showModal();
$('close').onclick=()=>document.querySelector('dialog').close();
$('pick').onclick=()=>$('file').click();
$('file').onchange=async e=>{
  const file=e.target.files[0];
  e.target.value='';
  if (!file) return;
  $('error').hidden=true;
  uploaded=null;
  try {
    if (file.size>5242880) throw Error('题集文件超过 5 MiB');
    const json=JSON.parse(await file.text());
    if (!Array.isArray(json?.cases) || !json.cases.length) throw Error('题集缺少 cases，请下载模板。');
    uploaded=json;
  } catch(ex){ error(ex); }
  settings();
};
(async()=>{
  [config,template]=await Promise.all([request('config'),fetch('/examples/suite.json').then(r=>r.json())]);
  const source=new URLSearchParams(location.search);
  if(source.has('dataset')) {
    try {
      const id=source.get('dataset'),version=source.get('version');
      if(!/^[a-f0-9-]{36}$/.test(id)||!/^\d+$/.test(version)) throw Error('数据集链接无效');
      const options=new URLSearchParams();
      for(const k of ['difficulty','baseline','candidate','k']) if(source.has(k)) options.set(k,source.get(k));
      const response=await fetch('/api/datasets/'+id+'/versions/'+version+'/suite?'+options);
      const body=await response.json();
      if(!response.ok) throw Error(body.error||'读入版本失败');
      uploaded=body;
      isDemo=false;
    } catch(e){ error(e); }
  }
  settings();
  if ((await (await fetch('/api/history/config')).json()).enabled) $('persistence').textContent='已连接 MySQL · 完成的批次自动存入实验历史，含问题、回答与上下文。';
  const token=location.hash.substring(1);
  if (config.queue) {
    $('queue').hidden=false;
    $('settingsTitle').textContent='新批次设置';
    $('start').textContent='加入队列';
    await refreshQueue();
    setInterval(refreshQueue,2000);
  }
  if (/^[a-f0-9-]{36}$/.test(token)) watch(token);
  else busy(false);
})().catch(error);
