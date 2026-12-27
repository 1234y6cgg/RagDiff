'use strict';
const $=id=>document.getElementById(id);
const esc=v=>String(v??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
const sides=['baseline','candidate'];
const params=new URLSearchParams(location.search);
let config,example=0,readOnly=false;
async function api(path,body){
  const response=await fetch('/api/'+path,body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{});
  const data=await response.json().catch(()=>null);
  if(!response.ok||!data)throw Error(data?.error||'请求失败，请检查服务状态');
  return data;
}
async function perform(label,work){
  $('controls').disabled=true;
  $('issue').hidden=true;
  $('activity').textContent=label;
  try{await work()}
  catch(e){$('issue').textContent=e.message;$('issue').hidden=false}
  finally{$('controls').disabled=readOnly||!config;$('activity').textContent=''}
}
function setup(side,values){
  const card=$('strategy').content.firstElementChild.cloneNode(true);
  card.id=side;
  card.querySelector('h2').innerHTML=side==='baseline'?'<b>A</b>基线方案':'<b>B</b>候选方案';
  for(const opt of card.querySelectorAll('option')){
    if(['SEMANTIC','DENSE','DENSE_HYBRID'].includes(opt.value)&&!config.embedding||opt.value==='CHAT'&&!config.generator){
      opt.disabled=true;
      opt.textContent+=' · 未配置';
    }
  }
  for(const field of card.querySelectorAll('[data-field]')){
    const value=values[field.dataset.field];
    if(field.type==='checkbox')field.checked=value;
    else field.value=value;
  }
  $('strategies').append(card);
}
function strategy(side){
  const fields=[...$(side).querySelectorAll('[data-field]')];
  return Object.fromEntries(fields.map(f=>[f.dataset.field,f.type==='checkbox'?f.checked:f.type==='number'?f.valueAsNumber:f.value]));
}
function reset(){
  $('results').hidden=$('previewBox').hidden=$('issue').hidden=true;
  const draft=!$('version').value;
  if(readOnly){
    $('notice').textContent='当前项目为只读，可以查看历史快照。试问和运行评测需要编辑权限。';
    return;
  }
  $('run').disabled=draft;
  const strategies=sides.map(strategy);
  const models=[];
  if(strategies.some(s=>s.search.startsWith('DENSE')||s.split==='SEMANTIC'))models.push('向量模型 '+config.embedding);
  if(strategies.some(s=>s.answer==='CHAT'))models.push('生成模型 '+config.generator);
  $('notice').textContent=(draft?'草稿仅供试问。审核并发布后可批量评测。 ':'')+
    (models.length?'运行会将所需文本发送给'+models.join('、')+'，可能产生费用。':'本地计算 · 无需调用模型。')+
    (config.persistent?' 配对结果自动保存。':' 未连接 MySQL，可下载实验快照。');
}
async function versions(number){
  const id=$('source').value;
  const demo=id==='demo';
  $('version').replaceChildren();
  $('run').disabled=true;
  $('next').hidden=!demo;
  $('question').value=demo?config.examples[example]:'';
  $('previewBox').hidden=$('results').hidden=true;
  const items=demo?[{number:1,count:config.examples.length}]:await api('datasets/'+encodeURIComponent(id)+'/versions');
  for(const item of items)$('version').add(new Option('v'+item.number+' · '+item.count+' 题',item.number));
  if(!demo)$('version').add(new Option('当前草稿',''));
  if(number!==null){
    $('version').value=number==='draft'?'':number;
    if($('version').selectedIndex<0)throw Error('找不到指定版本');
  }
  reset();
}
function request(){
  for(const input of $('controls').querySelectorAll('input[type=number]'))
    if(!Number.isInteger(input.valueAsNumber)||input.valueAsNumber<Number(input.min)||input.valueAsNumber>Number(input.max))throw Error('请检查 Top K（1 到 10）、分块字数（48 到 1200）和重叠字数（0 到 599）。');
  const form={datasetId:$('source').value,version:Number($('version').value)||null,k:$('topK').valueAsNumber,
    baseline:strategy('baseline'),candidate:strategy('candidate')};
  for(const key of sides)if(form[key].overlap*2>=form[key].size)throw Error('重叠字数必须小于分块大小的一半。');
  return form;
}
function answer(run){
  return '<div class="reply">'+(run.abstained?'证据不足，已拒答':esc(run.answer))+'</div><div class="sub">'+
    (run.citations.length?'引用 '+esc(run.citations.join(' · ')):'无引用')+'　'+run.latencyMs+' ms</div>';
}
function renderQuery(data){
  $('answers').innerHTML=sides.map((side,i)=>{
    const {setup,hits,outcome}=data[side];
    const heading='<h2><b>'+('AB'[i])+'</b>'+setup.strategy.search+' · '+setup.chunks+' 个片段</h2>';
    if(!outcome.run)return '<section class="box">'+heading+'<p class="down">模型调用失败 · '+esc(outcome.error)+'</p></section>';
    return '<section class="box">'+heading+answer(outcome.run)+hits.map(({chunk,bm25,cosine,score},n)=>
      '<details '+(!n?'open':'')+'><summary><span>'+score.toFixed(3)+'</span>'+(n+1)+'　'+esc(chunk.name)+'</summary>'+
      '<div class="track"><div style="width:'+Math.min(100,100*score/hits[0].score)+'%"></div></div>'+
      '<div class="sub">'+esc(chunk.id)+' · 从第 '+(chunk.offset+1)+' 字起 · BM25 '+bm25.toFixed(2)+' · 余弦 '+cosine.toFixed(3)+'</div>'+
      '<blockquote>'+esc(chunk.text)+'</blockquote></details>').join('')+'</section>';
  }).join('');
  $('previewBox').hidden=false;
}
async function preview(){
  const question=$('question').value.trim();
  if(!question)throw Error('请输入一个问题');
  $('previewBox').hidden=true;
  renderQuery(await api('lab/preview',{...request(),question}));
}
function download(label,data,name){
  const btn=document.createElement('button');
  btn.className='plain';
  btn.textContent=label;
  btn.onclick=()=>{
    const link=document.createElement('a');
    link.href=URL.createObjectURL(new Blob([JSON.stringify(data,null,2)],{type:'application/json'}));
    link.download=name+'.json';
    link.click();
    setTimeout(()=>URL.revokeObjectURL(link.href),1000);
  };
  $('files').append(btn);
}
function renderBatch(result){
  $('files').replaceChildren();
  download('完整快照 ↓',result,'lab-'+result.id);
  if(result.experiment)download('配对样本 ↓',result.experiment,'pairs-'+result.id);
  if(config.persistent){
    const link=document.createElement('a');
    link.href='/insights.html?id='+encodeURIComponent(result.id);
    link.textContent='链路诊断 ↗';
    $('files').append(link);
  }
  const evidence=result.lab.evidence;
  const metrics={...result.report?.metrics};
  if(evidence.total)metrics.evidence={baseline:evidence.baseline/evidence.total,candidate:evidence.candidate/evidence.total};
  const labels={recall:'文档召回',evidence:'原文覆盖',mrr:'MRR',answerF1:'回答 F1',citationRecall:'引用召回',abstention:'正确拒答',p95Ms:'P95 延迟'};
  const facts=Object.entries(labels).filter(([k])=>metrics[k]).map(([k,name])=>{
    const format=n=>k==='p95Ms'?n+' ms':(100*n).toFixed(1)+'%';
    return '<div class="sub">'+name+'<strong><span>'+format(metrics[k].baseline)+' → </span>'+format(metrics[k].candidate)+'</strong></div>';
  }).join('');
  const errors=result.calls.filter(c=>c.error).map(c=>'<p class="down">'+esc(c.id)+' · '+esc(c.side)+' · '+esc(c.error)+'</p>').join('');
  $('report').innerHTML='<b>'+esc(result.name)+'</b>　成功配对 '+result.paired+' / '+result.total+' 题 · A → B'+
    '<div class="facts">'+facts+'</div>'+errors+'<div class="meta">原文覆盖按 '+evidence.total+' 道配对成功的可回答题计算，要求标注的连续原文完整进入上下文。</div>';
  $('cases').replaceChildren();
  for(const [i,row] of (result.experiment?.cases||[]).entries()){
    const item=document.createElement('details');
    item.innerHTML='<summary>'+(i+1)+'　'+esc(row.question)+'</summary>';
    item.ontoggle=()=>{
      if(!item.open||item.children.length>1)return;
      item.insertAdjacentHTML('beforeend','<p class="sub">参考答案　'+(esc(row.references.join(' / '))||'应拒答')+'</p><div class="pair">'+
        sides.map((s,n)=>'<div><b>'+('AB'[n])+'</b>'+answer(row[s])+row[s].retrieved.map(id=>'<p>'+esc(id)+' · '+esc(row[s].contexts[id])+'</p>').join('')+'</div>').join('')+'</div>');
    };
    $('cases').append(item);
  }
  $('results').hidden=false;
}
$('source').onchange=()=>perform('加载版本…',()=>versions(null));
$('version').onchange=reset;
$('strategies').oninput=$('topK').oninput=reset;
$('question').oninput=()=>{$('previewBox').hidden=true};
$('preview').onclick=()=>perform('正在检索并生成回答…',preview);
$('question').onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing)$('preview').click()};
$('next').onclick=()=>{
  example=(example+1)%config.examples.length;
  $('question').value=config.examples[example];
  $('question').oninput();
};
$('run').onclick=()=>perform('正在对比同一版本的全部已审核问题…',async()=>{
  $('results').hidden=true;
  renderBatch(await api('lab/run',request()));
  $('results').scrollIntoView({block:'start'});
});
perform('准备实验…',async()=>{
  const [info,library]=await Promise.all([api('lab/config'),api('datasets')]);
  readOnly=(await RagSession.ready).project?.role==='VIEWER';
  const id=params.get('history');
  const saved=id?await api('history/'+encodeURIComponent(id)+'/result'):null;
  if(saved&&!saved.lab)throw Error('该历史记录不含实验室参数。');
  config=info;
  setup('baseline',saved?.lab.baseline.strategy??{split:'FIXED',size:64,overlap:0,search:'BM25',rerank:false,answer:'EXTRACT'});
  setup('candidate',saved?.lab.candidate.strategy??{split:'RECURSIVE',size:96,overlap:12,search:'HYBRID',rerank:true,answer:'EXTRACT'});
  const selected=saved?.lab.datasetId||params.get('dataset')||'demo';
  for(const dataset of library.items)if(!dataset.archived||dataset.id===selected)$('source').add(new Option(dataset.name,dataset.id));
  $('source').value=selected;
  if(!$('source').value)throw Error('数据集不存在或已归档，请重新选择。');
  await versions(saved?.lab.version??params.get('version'));
  if(saved){
    $('topK').value=saved.experiment?.k??saved.lab.k;
    renderBatch(saved);
    if(sides.some(s=>{
      const setup=saved.lab[s];
      return setup.embedding&&setup.embedding!==config.embedding||setup.generator&&setup.generator!==config.generator;
    })){
      $('issue').textContent='原实验使用的模型已变更或不可用。结果为历史快照，重新运行前请检查模型配置。';
      $('issue').hidden=false;
    }
  }else if($('source').value==='demo'&&!readOnly)await preview();
});
