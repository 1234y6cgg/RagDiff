'use strict';
const $ = id => document.getElementById(id);
const esc = value => String(value).replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
  .replaceAll('"','&quot;').replaceAll("'",'&#39;');
const labels = {answerF1:'回答 F1',recall:'召回率',precision:'检索精确率',mrr:'MRR',ndcg:'nDCG',
  exactMatch:'精确匹配',citationRecall:'引用召回率',citationPrecision:'引用精确率',abstention:'无答案拒答率',
  faithfulness:'忠实度',relevance:'相关性',hallucinationRate:'疑似幻觉率',p95Ms:'P95 延迟'};
const modes = {LAB:'RAG 实验室',EXAMPLE:'模拟实验',DEMO:'批量演示',OFFLINE:'离线评分',LIVE:'接口评测',JUDGE:'批量裁判',REVIEW:'裁判评分'};
const fmt = (key,x) => x == null ? '—' : key==='p95Ms'?Math.round(x)+' ms':(100*x).toFixed(1)+'%';
const delta = (key,x) => (x>0?'+':'')+(key==='p95Ms'?Math.round(x)+' ms':(x*100).toFixed(1)+' pp');
const when = t => new Date(t).toLocaleString('sv-SE',{hour12:false}).slice(5);
const tone = d => ({DOWN:'down',UP:'up',FLAT:'flat',NA:'flat'})[d];
const lower = key => ['p95Ms','hallucinationRate'].includes(key);
const rowLink = id => '/?history='+encodeURIComponent(id);
const api = async (path,method='GET',body) => {
  const res = await fetch('/api/history'+path,{method,cache:'no-store',headers:{'Content-Type':'application/json'},
    body:body ? JSON.stringify(body) : undefined});
  const value = await res.json();
  if(!res.ok) throw Error(value.error || '操作失败');
  return value;
};
let page=1, items=[], selected=[], anchor, points=[], revision=0, graphRequest=0, compareRequest=0;
const problem = err => {
  if($('modal').open) $('message').textContent=err.message;
  else { $('error').textContent=err.message; $('error').hidden=false; }
};
function modal(title,content) {
  $('title').textContent=title;
  $('content').innerHTML=content;
  $('message').textContent='';
  if (!$('modal').open) $('modal').showModal();
}
function score(entry,key) { return fmt(key,entry.scores[key]?.candidate); }
function renderTable() {
  $('history').innerHTML=items.map(e=> {
    const checked=selected.some(s=>s.id===e.id);
    const status=['通过','','未达标','裁判异常','接口异常'][e.code];
    return '<tr data-id="'+e.id+'" class="'+(anchor?.id===e.id?'selected':'')+'"><td><input aria-label="选择 '+esc(e.title)+
      '" type="checkbox" '+(checked?'checked':'')+'></td><td><button class="plain name" title="查看这组趋势">'+esc(e.title)+
      '</button><div class="sub">'+modes[e.mode]+' · '+when(e.savedMs)+'</div></td><td>'+esc(e.candidate)+
      '<div class="sub">K = '+e.k+'</div></td><td>'+e.paired+' / '+e.total+'</td><td>'+score(e,'recall')+'</td><td>'+
      score(e,'answerF1')+'</td><td>'+score(e,'p95Ms')+'</td><td><b class="pill '+(e.code?'down':'up')+'">'+status+
      '</b></td><td>'+(e.paired?'<a class="link" href="'+rowLink(e.id)+'">详情</a>':'')+
      (e.mode==='LAB'?'<a class="link" href="/lab.html?history='+encodeURIComponent(e.id)+'">复用参数</a>':'')+
      '<a class="link" href="/insights.html?id='+encodeURIComponent(e.id)+'">诊断</a><button class="plain manage">管理</button></td></tr>';
  }).join('');
  $('picked').textContent=selected.length ? '对比顺序　'+selected.map(e=>e.title+' ('+e.id.slice(0,5)+')').join(' → ') :
    '按勾选顺序计算后一次相对前一次的变化';
  $('compare').disabled=selected.length!==2;
  $('reset').hidden=!selected.length;
}
async function refresh() {
  const current=++revision;
  $('error').hidden=true;
  const params=new URLSearchParams({q:$('search').value.trim(),status:$('status').value,mode:$('mode').value,
    archived:$('archive').value,page,size:10});
  const value=await api('?'+params);
  if(current!==revision)return;
  if(!value.items.length && page>1){page--;return refresh();}
  items=value.items;
  anchor=items.find(e=>e.id===anchor?.id) || items[0];
  $('count').textContent=value.total;
  $('empty').hidden=items.length>0;
  $('empty').textContent=($('search').value||$('mode').value||$('status').value||$('archive').value==='true') ?
    '没有符合筛选条件的实验。':'暂无实验。可生成六次模拟实验，或运行自己的批次。';
  const pages=Math.ceil(value.total/10);
  $('pager').innerHTML=pages<=1?'':'<button id="prev">上一页</button> '+page+' / '+pages+' <button id="next">下一页</button>';
  if(pages>1) {
    $('prev').disabled=page===1;
    $('next').disabled=page===pages;
    $('prev').onclick=()=>{page--;refresh().catch(problem);};
    $('next').onclick=()=>{page++;refresh().catch(problem);};
  }
  renderTable();
  await focusTrend();
}
async function focusTrend() {
  const ticket=++graphRequest;
  const keys=Object.keys(labels).filter(k=>anchor?.scores[k]);
  $('trend').hidden=!keys.length || anchor.archived;
  if($('trend').hidden){points=[];return;}
  const old=$('metric').value;
  $('metric').replaceChildren(...keys.map(k=>new Option(labels[k],k)));
  if(keys.includes(old)) $('metric').value=old;
  const key=$('metric').value;
  const list=await api('/'+anchor.id+'/trend?metric='+key+'&limit='+$('limit').value);
  if(ticket!==graphRequest)return;
  points=list;
  $('scope').textContent=modes[anchor.mode]+' · K = '+anchor.k+' · '+points.length+' 次';
  $('caption').textContent='分组依据　'+anchor.title+'　/　题集 '+anchor.suite.slice(0,8)+'　/　仅展示同口径、未归档的完整实验。横轴按保存顺序排列。';
  $('key').textContent='最新候选 · '+labels[key]+(lower(key)?' ↓':' ↑');
  $('current').textContent=fmt(key,points.at(-1)?.candidateScore);
  $('focusName').textContent=points.at(-1)?.title || '没有有效数据';
  $('range').textContent=points.length?'每次计分 '+points[0].count+' 题　·　'+points.length+' 次实验':'异常实验不参与趋势';
  $('delta').textContent=points.length===1?'等待下一次实验':'';
  if(points.length>1) {
    const diff=points.at(-1).candidateScore-points[0].candidateScore;
    const cls=Math.abs(diff)<1e-12?'flat':(lower(key)?diff<0:diff>0)?'up':'down';
    $('delta').innerHTML='<b class="pill '+cls+'">'+delta(key,diff)+'</b> 较首条';
  }
  draw();
}
function draw() {
  if($('trend').hidden)return;
  $('pointLabel').textContent='';
  if(!points.length){$('graph').textContent='暂无可比实验';return;}
  const key=$('metric').value, w=Math.max(260,$('graph').clientWidth), h=195;
  const vals=points.flatMap(p=>[p.baselineScore,p.candidateScore]);
  const step=key==='p95Ms'?50:0.05;
  const floor=Math.max(0,Math.floor(Math.min(...vals)/step-0.5)*step);
  const ceil=Math.max(floor+step,Math.min(key==='p95Ms'?Infinity:1,Math.ceil(Math.max(...vals)/step+0.5)*step));
  const x=i=>points.length===1?w/2:72+(w-111)*i/(points.length-1);
  const y=v=>154-135*(v-floor)/(ceil-floor);
  const base=points.map((p,i)=>x(i)+','+y(p.baselineScore)).join(' ');
  const cand=points.map((p,i)=>x(i)+','+y(p.candidateScore)).join(' ');
  let svg='<svg viewBox="0 0 '+w+' '+h+'" aria-label="按实验顺序排列的基线和候选得分">'+
    '<defs><linearGradient id="area" x2="0" y2="1"><stop stop-color="#14ad81" stop-opacity=".18"/><stop offset="1" stop-color="#14ad81" stop-opacity=".01"/></linearGradient></defs>';
  for(let i=0;i<=4;i++){
    const v=floor+i*(ceil-floor)/4;
    svg+='<path stroke="#e4ebe8" d="M64 '+y(v)+'H'+(w-20)+'"/><text x="54" y="'+(y(v)+4)+'" text-anchor="end">'+fmt(key,v)+'</text>';
  }
  svg+='<polygon fill="url(#area)" points="'+x(0)+',154 '+cand+' '+x(points.length-1)+',154"/>'+
    '<polyline fill="none" stroke="#98aebd" stroke-width="2" stroke-dasharray="5 4" points="'+base+'"/>'+
    '<polyline fill="none" stroke="#008461" stroke-width="2.8" points="'+cand+'"/>';
  const each=Math.max(1,Math.ceil(points.length*54/(w-100)));
  points.forEach((p,i)=>{
    for(const side of ['baselineScore','candidateScore']) {
      svg+='<circle data-point="'+i+'" cx="'+x(i)+'" cy="'+y(p[side])+'" r="'+(points.length>35?3:5)+
        '" fill="'+(side==='baselineScore'?'#98aebd':'#008461')+'" stroke="white" stroke-width="1.6"><title>'+
        esc(p.title+' · '+fmt(key,p[side]))+'</title></circle>';
    }
    if(i%each===0 || i===points.length-1 && i%each>=each*.7)svg+='<text x="'+x(i)+'" y="181" text-anchor="middle">#'+(i+1)+'</text>';
  });
  $('graph').innerHTML=svg+'</svg>';
  pointLabel(points.length-1);
}
function pointLabel(index) {
  const p=points[index],key=$('metric').value;
  $('pointLabel').textContent='#'+(Number(index)+1)+'　'+p.title+'　'+fmt(key,p.baselineScore)+' → '+fmt(key,p.candidateScore);
}
$('graph').onmouseover=e=>{if(e.target.dataset.point!=null)pointLabel(e.target.dataset.point);};
$('graph').onclick=e=>{if(e.target.dataset.point!=null)location.href=rowLink(points[e.target.dataset.point].id);};
window.addEventListener('resize',draw);

function edit(entry) {
  modal('管理实验','<p class="sub">'+esc(entry.baseline)+' → '+esc(entry.candidate)+'　·　'+entry.id+'</p>'+
    '<label>显示名称<input id="rename" maxlength="180"></label><label>备注<textarea id="note" rows="4" maxlength="1000"></textarea></label>'+
    '<div class="line" id="editActions"><button class="primary" id="save">保存修改</button><button id="toggle">'+(entry.archived?'恢复实验':'归档实验')+
    '</button><a download="ragdiff-'+entry.id+'.json" href="/api/history/'+entry.id+'/result">下载完整快照 ↓</a></div>');
  $('rename').value=entry.title;
  $('note').value=entry.note;
  const update=async body=>{
    const changed=await api('/'+entry.id,'PATCH',body);
    selected=selected.map(e=>e.id===entry.id?changed:e);
    $('modal').close();
    await refresh();
  };
  $('save').onclick=()=>update({title:$('rename').value,note:$('note').value}).catch(problem);
  $('toggle').onclick=()=>update({archived:!entry.archived}).catch(problem);
}
async function compare(key) {
  const ticket=++compareRequest;
  const [a,b]=selected;
  const value=await api('/compare?'+new URLSearchParams({from:a.id,to:b.id,metric:key}));
  if(ticket!==compareRequest)return;
  const header='<div class="line"><b>'+esc(a.title)+' → '+esc(b.title)+'</b><button id="swap">交换顺序</button></div>'+
    '<p class="sub">按候选版本对比。变化为后一次减前一次，pp 表示百分点。延迟和疑似幻觉率越低越好。</p>';
  const diffs=value.metrics;
  const totals=diffs.length?'<div class="scroll"><table><thead><tr><th>指标</th><th>前一次</th><th>后一次</th><th>变化</th></tr></thead><tbody>'+
    diffs.map(m=>'<tr><td>'+labels[m.metric]+'</td><td>'+fmt(m.metric,m.before)+'</td><td>'+fmt(m.metric,m.after)+
    '</td><td class="'+tone(m.direction)+'">'+(m.warning || delta(m.metric,m.delta))+'</td></tr>').join('')+'</tbody></table></div>':'<p>这两个实验没有共同的计分指标。</p>';
  const comparable=diffs.filter(m=>!m.warning);
  const regressions=value.rows.filter(r=>r.direction==='DOWN').length;
  const detail=comparable.length?'<div class="line heading"><h2>逐题变化 · '+regressions+' 条退化</h2><select aria-label="逐题指标" id="detailKey"></select></div>'+
    '<div class="scroll"><table><thead><tr><th>ID</th><th>问题</th><th>前一次</th><th>后一次</th><th>变化</th></tr></thead><tbody>'+
    value.rows.map((r,i)=>'<tr><td>'+esc(r.id)+'</td><td><button class="question plain" data-row="'+i+'">'+esc(r.question)+' ↗</button></td><td>'+fmt(key,r.before)+'</td><td>'+fmt(key,r.after)+
      '</td><td class="'+tone(r.direction)+'">'+delta(key,r.delta)+'</td></tr>').join('')+'</tbody></table></div>':'';
  modal('实验对比',header+totals+detail);
  $('swap').onclick=()=>{selected.reverse();renderTable();compare(key).catch(problem);};
  if(comparable.length){
    if(!comparable.some(m=>m.metric===key))return compare(comparable[0].metric);
    $('detailKey').replaceChildren(...comparable.map(m=>new Option(m.metric==='p95Ms'?'单题延迟':labels[m.metric],m.metric)));
    $('detailKey').value=key;
    $('detailKey').onchange=()=>compare($('detailKey').value).catch(problem);
    let snapshots;
    for (const button of $('content').querySelectorAll('.question')) button.onclick=async()=>{
      const row=button.closest('tr');
      if(row.nextElementSibling?.classList.contains('expanded')) {row.nextElementSibling.remove();return;}
      button.disabled=true;
      try {
        snapshots ??= Promise.all([a,b].map(e=>api('/'+e.id+'/result')));
        const id=value.rows[button.dataset.row].id;
        const html=(await snapshots).map((snapshot,i)=>{
          const run=snapshot.experiment.cases.find(s=>s.id===id).candidate;
          return '<b>'+(i?'后一次':'前一次')+'</b>　'+(run.abstained?'[拒答] ':'')+esc(run.answer)+
            '<br><span class="sub">检索　'+esc(run.retrieved.join(' → ') || '无')+'　·　引用　'+esc(run.citations.join('、') || '无')+'</span>';
        }).join('<br><br>');
        row.insertAdjacentHTML('afterend','<tr class="expanded"><td colspan="5" class="answer">'+html+'</td></tr>');
      } catch(e) { snapshots=null;problem(e); }
      finally { button.disabled=false; }
    };
  }
}
$('history').onclick=e=>{
  const entry=items.find(item=>item.id===e.target.closest('tr')?.dataset.id);
  if(!entry)return;
  if(e.target.matches('.manage'))return edit(entry);
  if(e.target.matches('input')) {
    if(e.target.checked)selected=[...selected.slice(-1),entry];
    else selected=selected.filter(item=>item.id!==entry.id);
    renderTable();
  } else if(!e.target.closest('a')) {
    anchor=entry;renderTable();focusTrend().catch(problem);
  }
};
$('compare').onclick=()=>compare($('metric').value || 'answerF1').catch(problem);
$('reset').onclick=()=>{selected=[];renderTable();};
$('close').onclick=()=>$('modal').close();
$('modal').onclose=()=>{compareRequest++;};
$('metric').onchange=$('limit').onchange=()=>focusTrend().catch(problem);
$('examples').onclick=async()=>{
  if(!confirm('将使用内置问答在 MySQL 中新增 6 次模拟实验，不调用模型。继续吗？'))return;
  $('examples').disabled=true;
  try {
    await api('/examples','POST');
    $('archive').value='false';
    $('mode').value='EXAMPLE';
    $('status').value=$('search').value='';
    page=1;anchor=null;selected=[];
    await refresh();
  } catch(e){problem(e);}finally{$('examples').disabled=false;}
};
for (const [key,name] of Object.entries(modes)) $('mode').add(new Option(name,key));
let timer;
for(const id of ['search','status','archive','mode']) $(id).oninput=()=>{
  clearTimeout(timer);page=1;anchor=null;
  timer=setTimeout(()=>refresh().catch(problem),id==='search'?240:0);
};
(async()=>{
  const cfg=await api('/config');
  $('db').textContent=cfg.enabled?'MySQL 已启用':'未配置 MySQL';
  if(!cfg.enabled) {
    $('db').classList.add('offline');
    $('storageHelp').hidden=false;
    $('examples').hidden=true;
    document.querySelector('.cases').hidden=true;
    return;
  }
  $('examples').disabled=false;
  await refresh();
})().catch(problem);
