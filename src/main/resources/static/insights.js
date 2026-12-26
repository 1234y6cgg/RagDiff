'use strict';
const $=id=>document.getElementById(id);
const esc=s=>String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const tag=(s,style='flat')=>`<span class="pill ${style}">${esc(s)}</span>`;
const key=new URLSearchParams(location.search).get('id')||'demo';
const url='/api/insights/'+encodeURIComponent(key);
const stage={REWRITE:'问题改写',EMBED:'向量编码',RETRIEVE:'粗召回',RERANK:'重排',CONTEXT:'上下文组装',GENERATE:'回答生成',POSTPROCESS:'后处理'};
let data,r,group,chosen,side='candidate',attemptIndex=-1;
async function api(path,options){
  const response=await fetch(path,options);
  const body=await response.json().catch(()=>null);
  if(!response.ok||!body)throw new Error(body?.error||'请求失败 · HTTP '+response.status);
  return body;
}
function overview(){
  $('title').textContent=r.name+'　·　配对 '+r.paired+' / '+r.total+' 题';
  $('mode').textContent=r.mode==='DEMO'?'演示 · 模拟阶段':r.mode;
  const cards=[
    ['总样本',r.total,'flat','M5 3h14v18H5zM8 8h8M8 12h8M8 16h5'],
    ['待复核样本',r.bad,'down','M12 3L2 21h20ZM12 9v5m0 2v2'],
    ['问题簇',r.clusters.length,'up','M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z'],
    ['候选阶段覆盖',r.traced+' / '+r.total,'up','M2 13h5l3-8 4 14 3-6h5']
  ];
  $('summary').innerHTML=cards.map(([label,value,color,icon])=>`<article class="box"><span class="icon ${color}"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="${icon}"/></svg></span><div><div class="sub">${label}</div><strong>${value}</strong></div></article>`).join('');
  $('groups').innerHTML=r.clusters.map(c=>`<button data-group="${c.id}" title="${esc(c.keywords.join(' · '))}"><span class="line"><b>${c.id}　${esc(c.title)}</b><span>${c.members.length} 题</span></span><div class="meter"><div style="width:${100*c.members.length/r.bad}%"></div></div></button>`).join('')||'<div class="sub">未发现符合规则的问题</div>';
  $('all').checked=!r.bad;
  $('download').disabled=$('report').disabled=false;
  $('content').hidden=false;
  list();
}
function list(){
  const q=$('search').value.trim().toLowerCase();
  const hits=r.items.filter(x=>(group?group.members.includes(x.id):$('all').checked||x.findings.length)&&
    [x.id,x.question,x.candidate.call?.capture?.traceId,x.baseline.call?.capture?.traceId].some(s=>s?.toLowerCase().includes(q)));
  if(!hits.includes(chosen)){chosen=hits[0];attemptIndex=-1}
  $('count').textContent=hits.length;
  document.querySelectorAll('[data-group]').forEach(el=>el.setAttribute('aria-pressed',el.dataset.group===group?.id));
  $('samples').innerHTML=hits.map((x,i)=>`<button data-sample="${i}" aria-pressed="${chosen===x}"><span class="line"><b>${esc(x.id)}</b>${tag(x.findings[0]?.title||'无信号',x.findings.length?'down':'up')}</span>${esc(x.question)}</button>`).join('')||'<div class="sub">没有符合条件的样本</div>';
  $('samples').onclick=e=>{
    const button=e.target.closest('[data-sample]');
    if(button){chosen=hits[button.dataset.sample];attemptIndex=-1;list()}
  };
  detail();
}
function detail(){
  const x=chosen;
  if(!x){$('detail').innerHTML='<div class="empty">调整筛选条件查看其他样本</div>';return}
  const cluster=r.clusters.find(c=>c.members.includes(x.id));
  $('detail').innerHTML=`<div class="line">${tag(x.id,'up')}<span class="sub">${esc(x.category)}</span>${cluster?tag(cluster.id+' · '+cluster.title,'down'):''}</div>
    <h2>${esc(x.question)}</h2>
    ${x.findings.length?'<div class="findings">'+x.findings.map(f=>'<div><b>'+esc(f.title)+'</b>'+esc(f.evidence)+'</div>').join('')+'</div>':'<div class="sub">当前规则未触发复核信号</div>'}
    <div class="line heading"><h3>Trace · 调用链路</h3><div class="toggle"><button data-side="baseline" aria-pressed="${side==='baseline'}">基线</button><button data-side="candidate" aria-pressed="${side==='candidate'}">候选</button></div></div>
    <div id="timeline"></div>
    ${cluster?'<div class="recommend"><b>优化建议　</b>'+esc(cluster.action)+'</div>':''}`;
  timeline(x,x[side]);
}
function tags(ids){
  return '<span class="tags">'+(ids.map(doc=>tag(doc,chosen.relevant.includes(doc)?'up':'flat')).join('')||'—')+'</span>';
}
function path(label,text){return `<div class="path"><span class="sub">${label}</span><div>${text}</div></div>`}
function timeline(x,s){
  const call=s.call,cap=call?.capture,attempts=cap?.attempts||[];
  const pos=attemptIndex<0?attempts.length-1:attemptIndex;
  const attempt=attempts[pos],spans=attempt?.spans||[];
  const scale=Math.max(1,...spans.map(p=>p.startMs+p.durationMs));
  const ticks=[0,1,2,3,4].map(n=>'<span>'+ +(n*scale/4).toFixed(1)+'</span>').join('');
  const hot=x.findings.map(f=>f.cause);
  const rows=spans.map(p=>{
    const focus=p.status==='ERROR'||side==='candidate'&&(hot.includes(p.stage)||p.stage==='RETRIEVE'&&hot.includes('RETRIEVAL'));
    const cls=focus?'hot':p.stage==='GENERATE'?'long':'';
    return `<div class="stage" title="${esc(p.id)} · ${p.startMs} ms · ${p.status}"><span class="${p.parentId?'indent':''}">${p.parentId?'↳ ':''}${stage[p.stage]}${p.status==='ERROR'?' ⚠':''}</span><div class="track"><i class="${cls}" style="left:${Math.min(99,100*p.startMs/scale)}%;width:${100*p.durationMs/scale}%"></i></div><b>${p.durationMs} ms</b></div>`;
  }).join('');
  const options=attempts.map((a,i)=>`<option value="${i}" ${pos===i?'selected':''}>第 ${i+1} 次 · ${a.durationMs} ms · ${esc(a.error||'OK')}</option>`).join('');
  const meta=call?`客户端 ${call.elapsedMs} ms · ${call.attempts===0&&!call.error?'复用原记录':call.attempts+' 次请求'}`:'无客户端 Trace';
  const scores=[['recall','Recall'],['answerF1','F1'],['faithfulness','忠实度']].filter(([k])=>s.scores[k]!=null)
    .map(([k,label])=>label+' '+(s.scores[k]*100).toFixed(1)+'%').join('　');
  const reviews=s.reviews.map(v=>path('裁判 · '+esc(v.model),esc(v.error||v.status)+(v.timing?' · '+v.timing.durationMs+' ms':'')+
    (v.tokens?.reused?' · 已复用':v.tokens?.input!=null?' · '+(v.tokens.input+v.tokens.output)+' tokens':''))).join('');
  $('timeline').innerHTML=`<div class="trace"><div class="line sub"><code>${esc(cap?.traceId||'无 Trace ID')}</code><span>${meta}</span></div>
    ${call?.error?tag(call.error,'down'):''}
    ${attempts.length>1?'<select aria-label="切换请求尝试" id="attempt">'+options+'</select>':''}
    ${spans.length?'<div class="ruler"><span>阶段 / ms</span><div class="ticks">'+ticks+'</div><span></span></div>'+rows:
      '<p class="sub">'+(attempt?.warning?'Trace 校验未通过，已忽略阶段数据。':'没有上游阶段记录，无法还原内部耗时。')+'</p>'}
    </div>
    <div class="rule"><div class="line heading"><h3>文档流转与回答</h3><span class="sub">${scores}</span></div>
    ${path('相关文档',tags(x.relevant))}
    ${spans.filter(p=>p.documents!=null).map(p=>path(stage[p.stage],tags(p.documents))).join('')}
    ${path('最终检索',tags(s.retrieved))}
    ${path('引用',tags(s.citations))}
    ${path('参考答案',esc(x.references.join(' / ')||'应拒答'))}
    ${path(side==='candidate'?'候选回答':'基线回答',esc(s.answer??'无回答记录'))}
    ${reviews}</div>`;
  if($('attempt'))$('attempt').onchange=e=>{attemptIndex=+e.target.value;timeline(x,s)};
}
function choose(id){
  group=r.clusters.find(c=>c.id===id);
  $('search').value='';
  $('all').checked=false;
  chosen=null;list();
}
$('groups').onclick=e=>{const c=e.target.closest('[data-group]');if(c)choose(c.dataset.group===group?.id?null:c.dataset.group)};
$('detail').onclick=e=>{if(e.target.dataset.side){side=e.target.dataset.side;attemptIndex=-1;detail()}};
$('all').onchange=()=>{group=null;list()};
$('reset').onclick=()=>choose(null);
$('search').oninput=list;

function brief(){
  return `共 ${r.total} 题，成功配对 ${r.paired} 题。候选阶段覆盖 ${r.traced} 题。${r.bad} 题需复核，共 ${r.clusters.length} 个问题簇。`+
    (r.clusters.length?'优先排查「'+r.clusters[0].title+'」，涉及 '+r.clusters[0].members.length+' 题。':'');
}
function renderReport(){
  const a=data.analysis;
  $('brief').innerHTML='<b>'+esc(r.name)+'</b><div>'+esc(brief())+'</div>';
  const usage=a?.tokens?.input==null?'用量未返回':a.tokens.input+' 输入 / '+a.tokens.output+' 输出 tokens';
  $('ai').innerHTML=a?`<h3>模型分析</h3><div class="sub">${esc(a.model)} · ${new Date(a.generatedMs).toLocaleString('zh-CN')} · ${usage}</div><p>${esc(a.narrative.summary)}</p>`:'';
  $('plans').innerHTML=r.clusters.map(c=>{
    const action=a?.narrative.actions.find(v=>v.clusterId===c.id);
    return `<div class="action"><button class="link" data-focus="${c.id}">${c.id} · ${esc(c.title)} ↗</button>${c.members.length} 题　<span class="sub">${esc(c.keywords.join(' · '))}</span>
      <div>本地建议　${esc(c.action)}</div>
      ${action?'<div class="recommend"><b>模型建议　</b>'+esc(action.change)+'<br><b>验证方式　</b>'+esc(action.validation)+'</div>':''}</div>`;
  }).join('')||'未发现符合规则的异常。';
  $('generate').disabled=!data.model||busy;
  $('generate').textContent=busy?'正在生成…':a?'重新生成模型报告':'生成模型报告';
  $('notice').textContent=data.model?'将向 '+data.model+' 发送汇总指标、问题类型和数量，可能产生费用。建议需人工核实。':
    '当前仅使用本地诊断。配置 RAGDIFF_ANALYST_URL 和 RAGDIFF_ANALYST_MODEL 后可生成模型报告。';
}
let busy=false;
$('report').onclick=()=>{renderReport();$('modal').showModal()};
$('close').onclick=()=>$('modal').close();
$('plans').onclick=e=>{
  if(e.target.dataset.focus){$('modal').close();choose(e.target.dataset.focus)}
};
$('generate').onclick=async()=>{
  if(busy||!data.model||!confirm('确定发送汇总数据并调用分析模型？可能产生费用，成功后替换本次实验的旧报告。'))return;
  busy=true;$('failure').textContent='';renderReport();
  try{
    data.analysis=await api(url+'/report',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
  }catch(e){$('failure').textContent=e.message}
  finally{busy=false;renderReport()}
};
function save(text,suffix){
  const a=document.createElement('a');
  a.href=URL.createObjectURL(new Blob([text],{type:'text/plain;charset=utf-8'}));
  a.download='ragdiff-insights-'+r.id.slice(0,8)+suffix;a.click();setTimeout(()=>URL.revokeObjectURL(a.href),2000);
}
$('download').onclick=()=>save(JSON.stringify(data,null,2),'.json');
$('exportText').onclick=()=>{
  const a=data.analysis;
  const lines=[r.name,r.id,brief(),r.mode==='DEMO'?'本机演示，阶段耗时为模拟数据。':'', '诊断仅作为人工复核线索。'];
  for(const [metric,m] of Object.entries(r.metrics))lines.push(metric+'　'+m.baseline.toFixed(4)+' → '+m.candidate.toFixed(4)+'　n='+m.count);
  if(a)lines.push('','模型分析 · '+a.model,a.narrative.summary);
  for(const c of r.clusters){
    lines.push('',c.id+' · '+c.title+'　'+c.members.join(' / '),'本地建议　'+c.action);
    const action=a?.narrative.actions.find(v=>v.clusterId===c.id);
    if(action)lines.push('模型建议　'+action.change,'验证方式　'+action.validation);
  }
  save(lines.join('\n'),'.txt');
};
api(url).then(view=>{data=view;r=data.report;overview()}).catch(e=>{
  $('mode').textContent='不可用';$('title').textContent='请从已完成的批次或实验历史进入。';
  $('error').hidden=false;$('error').textContent=e.message;
});
