'use strict';
const $ = id => document.getElementById(id);
const esc = value => String(value).replaceAll('&','&amp;').replaceAll('<','&lt;')
  .replaceAll('>','&gt;').replaceAll('"','&quot;').replaceAll("'",'&#39;');
const percent = n => (n * 100).toFixed(1) + '%';
const fmt = (n, key) => n == null ? '—' : key === 'p95Ms' ? n + ' ms' : percent(n);
const change = (d, key) => (d > 0 ? '+' : '') + (key === 'p95Ms' ? d + ' ms' : (d * 100).toFixed(1) + ' pp');
const tone = (d, key) => d === 0 ? 'flat' : (['p95Ms','hallucinationRate'].includes(key) ? d < 0 : d > 0) ? 'up' : 'down';
const states = {up:'提升',flat:'持平',down:'退化',na:'不适用'};
const signals = {NUMBER_MISMATCH:'数字不一致',NO_HIT_AT_K:'前 K 条未命中',PARTIAL_HIT_AT_K:'前 K 条部分命中',
  INVALID_CITATION:'引用未命中标注或检索',NO_CITATION:'缺少引用',MISSING_ABSTENTION:'应拒未拒',UNEXPECTED_ABSTENTION:'有答案却拒答'};
const rowKey = () => $('metric').value === 'p95Ms' ? 'latencyMs' : $('metric').value;
const rules = {minRecall:'Recall 最低值', minAnswerF1:'回答 F1 最低值', maxAnswerDrop:'回答 F1 最大降幅', maxP95Ms:'P95 延迟上限'};
rules.ragErrors = 'RAG 接口错误数上限';
let data, report, labels, page = 0, demo = true, pending = false;
const size = 12;
const difficultyNames={EASY:'简单',MEDIUM:'中等',HARD:'困难'};

async function evaluate(raw, sample, keepJudge = false) {
  if (pending) return;
  pending = true;
  $('error').hidden = true;
  try {
    const response = await fetch('/api/evaluate', {
      method:'POST', headers:{'Content-Type':'application/json'}, body:raw
    });
    const payload = await response.json();
    if (!response.ok) throw Error(payload.error || '请求失败');
    if (keepJudge && report?.judge) retainJudgments(report,payload);
    data = JSON.parse(raw);
    report = payload;
    demo = sample;
    render();
  } catch (e) {
    showError(e.message);
  } finally {
    pending = false;
  }
}

function showError(message) {
  $('error').textContent = message;
  $('error').hidden = false;
}
function render() {
  $('saveHistory').hidden=!historyEnabled || !!report.judge || !!savedView;
  $('saveHistory').disabled=false;
  $('saveHistory').textContent='保存到历史';
  const {k, baseline, candidate, metrics, checks, passed} = report;
  labels = {recall:'Recall@'+k, precision:'Precision@'+k, mrr:'MRR@'+k, ndcg:'nDCG@'+k,
    answerF1:'回答 F1', exactMatch:'精确匹配', citationRecall:'引用召回率',
    citationPrecision:'引用精确率', abstention:'无答案拒答率', p95Ms:'P95 延迟',
    faithfulness:'回答忠实度', relevance:'回答相关性', hallucinationRate:'疑似幻觉率'};
  renderJudge();
  $('title').textContent = data.name;
  $('source').textContent = demo ? '模拟数据' : '本地数据';
  $('k').value = k;
  $('difficulty').hidden=!data.cases.some(c=>c.difficulty);
  $('difficulty').replaceChildren(new Option('全部难度',''),...Object.entries(difficultyNames).map(([k,v])=>new Option(v,k)));
  const categories = [...new Set(data.cases.map(s => s.category))];
  $('meta').textContent = data.cases.length + ' 条样本　/　' + categories.length + ' 个分类　/　' + baseline + '  →  ' + candidate;
  const gateStatus = !checks.length ? 'unset' : passed ? 'passed' : 'failed';
  const gateIcon = !checks.length ? 'M7 12h10' : passed ? 'M7 12l3.5 3.5L17 9' : 'M8 8l8 8M8 16l8-8';
  $('summary').innerHTML = ['recall','answerF1','p95Ms'].map(key => {
    const m = metrics[key];
    return '<article class="box"><div class="sub">' + labels[key] + '</div><div class="value">' +
      fmt(m?.candidate,key) + (m ? '<b class="pill '+ tone(m.delta,key) +'">'+change(m.delta,key)+'</b>' : '') +
      '</div><div class="sub">基线　' + fmt(m?.baseline,key) + '</div></article>';
  }).join('') + '<button class="gate '+gateStatus+'" id="gate"><span class="gateTitle">质量门禁'+
    '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 19L19 5M6 5h13v13"/></svg></span><strong>'+
    '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="10"/><path d="'+gateIcon+'"/></svg>' +
    (checks.length ? (passed ? '全部通过' : '未通过') : '未设置') + '</strong><span>' +
    (checks.length ? checks.filter(c => c.passed).length + ' / ' + checks.length + ' 项检查通过' : '查看可用规则') + '</span></button>';
  $('gate').onclick = showGate;
  $('legend').innerHTML = '<i></i>'+esc(baseline)+'<i></i>'+esc(candidate);
  const keys = Object.keys(labels).filter(key => metrics[key]);
  const visible = ['recall','mrr','ndcg','answerF1','citationRecall','abstention'].filter(key => metrics[key]);
  $('bars').innerHTML = visible.map(key => {
    const m = metrics[key];
    return '<div class="bar"><span>'+labels[key]+'</span><div><i style="width:'+percent(m.baseline)+'"></i><i style="width:'+
      percent(m.candidate)+'"></i></div><span>'+percent(m.baseline)+'</span><b>'+percent(m.candidate)+'</b></div>';
  }).join('');
  $('metric').replaceChildren(...keys.map(key => new Option(key === 'p95Ms' ? '单题延迟' : labels[key],key)));
  $('metric').value = metrics.faithfulness ? 'faithfulness' : metrics.answerF1 ? 'answerF1' : 'abstention';
  $('category').replaceChildren(new Option('全部分类',''), ...categories.map(c => new Option(c,c)));
  const tags = new Set(report.rows.flatMap(r => r.candidateSignals));
  $('signal').replaceChildren(new Option('全部复核提示',''), ...[...tags].map(tag => new Option(signals[tag],tag)));
  $('state').value = $('query').value = '';
  document.querySelector('main').hidden = false;
  renderChanges();
}
function outcome(row) {
  const key = rowKey();
  return row.baseline[key] == null ? 'na' : tone(row.candidate[key] - row.baseline[key],$('metric').value);
}
function renderLevels() {
  const panel=$('byLevel'), key=rowKey();
  panel.hidden=$('difficulty').hidden;
  if(panel.hidden) return;
  const rows=Object.entries(difficultyNames).map(([level,title])=>{
    const all=report.rows.filter((row,i)=>data.cases[i].difficulty===level);
    if(!all.length) return '';
    const valid=all.filter(r=>r.baseline[key]!=null&&r.candidate[key]!=null);
    const mean=side=>valid.length?valid.reduce((sum,r)=>sum+r[side][key],0)/valid.length:null;
    const a=mean('baseline'), b=mean('candidate');
    const format=n=>n==null?'—':key==='latencyMs'?n.toFixed(1)+' ms':percent(n);
    const delta=!valid.length?'—':key==='latencyMs'?(b-a).toFixed(1)+' ms':change(b-a,key);
    return '<tr><td><button class="link" data-level="'+level+'">'+title+' ↘</button></td><td>'+valid.length+' / '+all.length+
      '</td><td>'+format(a)+'</td><td>'+format(b)+'</td><td>'+delta+'</td></tr>';
  });
  panel.innerHTML='<div class="line heading"><h2>分难度表现</h2><span class="sub">'+
    (key==='latencyMs'?'平均延迟':esc(labels[key]))+' · 仅统计已标难度的有效配对</span></div>'+
    '<div class="scroll"><table><thead><tr><th>难度</th><th>有效 / 总数</th><th>基线</th><th>候选</th><th>变化</th></tr></thead><tbody>'+
    rows.join('')+'</tbody></table></div>';
  panel.querySelectorAll('[data-level]').forEach(el=>el.onclick=()=>{
    $('state').value=$('query').value=$('signal').value=$('category').value='';
    $('difficulty').value=el.dataset.level;
    page=0;
    renderRows();
    document.querySelector('.cases').scrollIntoView({behavior:'smooth'});
  });
}
function renderChanges() {
  renderLevels();
  const groups = ['up','flat','down'];
  const rows = report.rows.filter(r => outcome(r) !== 'na');
  const count = g => rows.filter(r => outcome(r) === g).length;
  $('totals').innerHTML = groups.map(g => '<button class="'+g+'" data-state="'+g+
    '" title="筛选'+states[g]+'样本"'+(count(g)?'':' disabled')+'><b>'+count(g)+'</b>'+states[g]+'</button>').join('');
  $('strip').innerHTML = groups.map(g => '<i class="'+g+'" style="width:'+percent(rows.length ? count(g)/rows.length : 0)+'"></i>').join('');
  $('matrix').scrollTop = 0;
  $('matrix').innerHTML = report.rows.map((r,i) => {
    const g = outcome(r);
    const arrow = g==='up' ? 'M5 18L18 5M6 5h12v12' : g==='down' ? 'M5 5l13 13M6 18h12V6' : '';
    return '<button class="'+g+'" data-index="'+i+'" title="'+esc(r.id+' · '+states[g]+' · '+data.cases[i].question)+'" aria-label="'+
      esc(r.id+' '+states[g])+'">'+String(i+1).padStart(2,'0')+
      (arrow?'<svg aria-hidden="true" viewBox="0 0 24 24"><path d="'+arrow+'"/></svg>':'')+'</button>';
  }).join('');
  $('hint').textContent = '点数量筛选样本，点编号查看详情' + (rows.length < report.rows.length ? ' · 虚线表示不适用' : '');
  page = 0;
  renderRows();
}
const filters = ['category','difficulty','state','signal','query'];
function renderRows() {
  $('resetFilters').hidden = !filters.some(id => $(id).value);
  for (const button of $('totals').children) {
    button.setAttribute('aria-pressed',String(states[button.dataset.state] === $('state').value));
  }
  const key = $('metric').value, q = $('query').value.toLowerCase().trim();
  const order = ['down','up','flat','na'];
  const items = report.rows.map((row,i) => ({row,i,s:data.cases[i],g:outcome(row)}))
    .filter(({s,g,row}) => (!$('state').value || states[g] === $('state').value) &&
      (!$('signal').value || row.candidateSignals.includes($('signal').value)) &&
      (!$('difficulty').value || s.difficulty===$('difficulty').value) &&
      (!$('category').value || s.category === $('category').value) && (s.id+' '+s.question).toLowerCase().includes(q))
    .sort((a,b) => order.indexOf(a.g)-order.indexOf(b.g));
  $('count').textContent = items.length;
  $('head').innerHTML = '<tr><th>ID</th><th>问题</th><th>分类</th><th>基线</th><th>候选</th><th>'+
    (key === 'p95Ms' ? '延迟' : labels[key])+' 变化</th><th></th></tr>';
  $('rows').innerHTML = items.slice(page*size,(page+1)*size).map(({row,i,s,g}) =>
    '<tr data-index="'+i+'"><td>'+esc(s.id)+'</td><td><button class="plain">'+esc(s.question)+'</button></td><td>'+
    esc(s.category)+(s.difficulty?' · '+difficultyNames[s.difficulty]:'')+'</td><td>'+fmt(row.baseline[rowKey()],key)+'</td><td>'+fmt(row.candidate[rowKey()],key)+'</td><td><b class="pill '+g+'">'+
    (g==='na' ? '不适用' : change(row.candidate[rowKey()]-row.baseline[rowKey()],key))+'</b></td><td>›</td></tr>').join('') ||
    '<tr><td colspan="7">没有匹配的样本</td></tr>';
  $('pager').innerHTML = items.length <= size ? '' : '<button id="prev">上一页</button> '+(page+1)+' / '+Math.ceil(items.length/size)+
    ' <button id="next">下一页</button>';
  if ($('prev')) {
    $('prev').disabled = !page;
    $('next').disabled = (page+1)*size >= items.length;
    $('prev').onclick = () => { page--; renderRows(); };
    $('next').onclick = () => { page++; renderRows(); };
  }
}
function modal(title, content) {
  $('dialogTitle').textContent = title;
  $('details').innerHTML = content;
  document.querySelector('dialog').showModal();
  document.querySelector('dialog').scrollTop = 0;
}
function showGate() {
  const html = report.checks.map(c => {
    const key = c.rule === 'maxP95Ms' ? 'p95Ms' : '';
    const value = x => ['judgeErrors','ragErrors'].includes(c.rule) ? String(x) : fmt(x,key);
    return '<p><b class="pill '+(c.passed?'up':'down')+'">'+(c.actual==null?'缺少评分':c.passed?'通过':'未通过')+'</b>　'+rules[c.rule]+'　'+
      value(c.threshold)+'　·　实测 '+value(c.actual)+'</p>';
  }).join('');
  modal('质量门槛',html || '<p>可在输入文件的 gate 字段设置以下规则。</p>'+Object.entries(rules).map(([k,v])=>'<p>'+k+'　'+v+'</p>').join(''));
}
function showSample(i) {
  const s = data.cases[i], row = report.rows[i];
  const run = side => {
    const r = s[side];
    const docs = (list, cite) => list.map((doc,index) => {
      const hit = s.relevant.includes(doc) && (!cite || r.retrieved.includes(doc));
      return '<span class="doc '+(hit?'up':'flat')+'">'+(cite?'':index+1+' · ')+esc(doc)+'</span>';
    }).join('') || '无';
    return '<div><b>'+esc(data[side])+'</b> · '+r.latencyMs+' ms<p>'+(r.abstained?'[拒答] ':'')+esc(r.answer)+'</p>'+
      '<small>检索排名</small><div>'+docs(r.retrieved,false)+'</div><small>引用</small><div>'+docs(r.citations,true)+'</div>'+
      '<small>复核提示</small>'+(row[side+'Signals'].map(tag => '<span class="doc down">'+signals[tag]+'</span>').join('') || '无')+
      judgeDetails(row.judgment?.[side],r.contexts)+'</div>';
  };
  modal(s.id+'　'+s.question,'<p>参考答案　'+(s.references.map(esc).join(' / ') || '应拒答')+'</p><p>相关文档　'+
    (s.relevant.map(esc).join('、') || '无')+'</p><div class="runs">'+run('baseline')+run('candidate')+'</div>'+
    '<p class="sub">绿色表示命中标注。检索只统计前 '+report.k+' 条，引用核对完整检索列表。</p>'+
    scoreTable(Object.keys(row.baseline).map(key => [key==='latencyMs'?'p95Ms':key,{baseline:row.baseline[key],candidate:row.candidate[key],
      delta:row.candidate[key]-row.baseline[key]}]),false));
}
function scoreTable(entries, summary) {
  return '<div class="scroll"><table><thead><tr><th>指标</th><th>基线</th><th>候选</th><th>变化</th>'+
    (summary?'<th>样本数</th><th>95% 区间 (pp)</th>':'')+'</tr></thead><tbody>'+entries.map(([key,m]) =>
    '<tr><td>'+(!summary && key==='p95Ms'?'延迟':labels[key])+'</td><td>'+fmt(m.baseline,key)+'</td><td>'+fmt(m.candidate,key)+
    '</td><td class="'+tone(m.delta,key)+'">'+change(m.delta,key)+'</td>'+(summary?'<td>'+m.count+'</td><td>'+
    (m.ci95 ? (m.ci95.low*100).toFixed(1)+' ~ '+(m.ci95.high*100).toFixed(1) : '—')+'</td>':'')+'</tr>').join('')+'</tbody></table></div>';
}
$('allMetrics').onclick = () => modal('全部指标',scoreTable(Object.entries(report.metrics),true)+
  '<p>变化量为候选减基线，pp 表示百分点。按问题配对重采样 2,000 次。区间跨过零时，变化方向存在不确定性。小样本仅供探索。</p>');
$('help').onclick = () => modal('指标说明',`
  <p>分数按问题平均。pp 表示百分点。延迟和疑似幻觉率越低越好，其他指标越高越好。</p>
  <h3>大模型裁判</h3>
  <p>忠实度是有原文支持的断言比例。相关性单独按 0 至 4 分评定后除以 4。回答中只要有一条断言被反驳或缺乏依据，就标记为疑似幻觉，需要人工复核。拒答与错误不计分。</p>
  <p>裁判卡片和门槛使用各版本所有有效回答。变化矩阵和置信区间仅比较两边都有评分的问题。</p>
  <h3>检索 · 有答案样本</h3>
  <p>Recall@K 衡量找回了多少相关文档。Precision@K 为命中数除以 K。MRR@K 看首个命中位置的倒数。nDCG@K 奖励把相关文档排在前面。</p>
  <h3>回答与引用 · 有答案样本</h3>
  <p>F1 统计汉字和单词重合，取多个参考答案中的最高分。精确匹配要求规范化后相同。两者都无法判断事实是否正确。</p>
  <p>有效引用必须既被检索到又属于标注的相关文档。召回率按相关文档数计算，精确率按引用数计算。没有引用时两项记零。它们无法判断文档是否支持具体说法。</p>
  <p>复核筛选针对候选版本。数字提示比较阿拉伯数字串，不处理单位换算或中文数字。提示不改变评分。</p>
  <h3>拒答与延迟</h3>
  <p>拒答率只统计应当拒答的问题，依赖输入的 abstained 标记。P95 为所有样本耗时升序排列后第 ⌈0.95 × N⌉ 项。逐题视图显示单次耗时。</p>`);
$('close').onclick = () => document.querySelector('dialog').close();
$('matrix').onclick = $('rows').onclick = e => {
  const item = e.target.closest('[data-index]');
  if (item) showSample(Number(item.dataset.index));
};
$('metric').onchange = renderChanges;
function filterCases(state) {
  for (const id of filters) $(id).value = '';
  $('state').value = state;
  page = 0;
  renderRows();
}
$('totals').onclick = event => {
  const button = event.target.closest('[data-state]');
  if (!button) return;
  const state = states[button.dataset.state];
  filterCases($('state').value===state ? '' : state);
  $('state').focus({preventScroll:true});
  document.querySelector('.cases').scrollIntoView({block:'start'});
};
$('resetFilters').onclick = () => { filterCases(''); $('query').focus(); };
for (const id of filters) $(id).oninput = () => { page = 0; renderRows(); };
$('cutoff').onsubmit = e => {
  e.preventDefault();
  evaluate(JSON.stringify({...data,k:Number($('k').value)}),demo,true);
};
$('export').onclick = () => {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([JSON.stringify(report,null,2)],{type:'application/json'}));
  link.download = 'ragdiff-report.json';
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href),1000);
};
$('import').onclick = () => $('file').click();
$('file').onchange = async e => {
  const file = e.target.files[0];
  e.target.value = '';
  if (!file) return;
  if (file.size > 5*1024*1024) return showError('文件超过 5 MiB');
  try { await evaluate(await file.text(),false); } catch (ex) { showError(ex.message); }
};
const query = new URLSearchParams(location.search);
const savedView = query.get('history') || query.get('batch');
let historyEnabled = false;
fetch('/api/history/config').then(r=>r.json()).then(info=>{
  historyEnabled=info.enabled;
  if(report) $('saveHistory').hidden=!info.enabled || !!report.judge || !!savedView;
}).catch(()=>{});
$('saveHistory').onclick = async () => {
  const source = data;
  $('saveHistory').disabled=true;
  try {
    const res = await fetch('/api/evaluate?save=true&example='+demo,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(source)});
    if (!res.ok) throw Error('历史保存失败，请检查 MySQL 连接');
    if(data===source) $('saveHistory').textContent='已保存 ✓';
  } catch(e) { showError(e.message); $('saveHistory').disabled=false; }
};
async function showBatch(id,historical) {
  if (!/^[a-f0-9-]{36}$/.test(id)) throw Error('批次 ID 格式不正确');
  const response = await fetch((historical?'/api/history/':'/api/batches/')+id+'/result');
  if (!response.ok) throw Error('无可用批次，请返回批量评测页面重新运行。');
  const value = await response.json();
  if (!value.report) throw Error('本次没有完整配对，请在批量评测页面查看错误。');
  report = value.report;
  data = value.experiment;
  demo = ['DEMO','EXAMPLE'].includes(value.mode);
  render();
  $('source').textContent = demo ? '批量演示' : '批量评测';
  const back=$('backToBatch');
  back.hidden=false;
  back.href='/batch.html#'+id;
  back.textContent='← 返回批次　已配对 '+value.paired+' / '+value.total+' 题，当前仅显示完整配对';
  for (const key of ['cutoff','judgeDemo','judgeRun','import']) $(key).hidden=true;
  document.querySelector('footer span').textContent='本页展示批次快照。请返回批次下载全部请求记录。';
  if (historical) {
    $('source').textContent=demo?'历史模拟实验':'历史实验';
    back.href='/history.html';
    back.textContent='← 返回实验历史　已配对 '+value.paired+' / '+value.total+' 题';
    document.querySelector('footer span').textContent='只读快照 · 重新查看不会调用 RAG 或裁判服务';
  }
}
document.addEventListener('DOMContentLoaded', () => {

  if (savedView) showBatch(savedView,!!query.get('history')).catch(e => showError(e.message));
  else if (location.hash === '#judge') loadJudgeDemo();
  else fetch('/examples/demo.json').then(r => r.text()).then(raw => evaluate(raw,true)).catch(e => showError(e.message));
});
