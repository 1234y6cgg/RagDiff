'use strict';
const judgeKeys = ['faithfulness','relevance','hallucinationRate'];
const judgeTags = {
  HALLUCINATION_RISK:'疑似幻觉', CONTRADICTED:'与原文矛盾', UNSUPPORTED:'证据不足',
  LOW_RELEVANCE:'低相关性', JUDGE_ERROR:'裁判失败'
};
const judgeRules = {
  minFaithfulness:'忠实度最低值', minRelevance:'相关性最低值',
  maxHallucinationRate:'疑似幻觉率上限', judgeErrors:'裁判错误数上限'
};
Object.assign(signals,judgeTags);
Object.assign(rules,judgeRules);
let config = {enabled:false,message:'正在读取本地配置'};
fetch('/api/judge/config').then(r => r.json()).then(value => {
  config = value;
  if (report && !pending) renderJudge();
}).catch(() => { config.message = '无法读取本地配置'; });

// Only a change of K may reuse prior judgments. Importing a file always starts a new evaluation.
function retainJudgments(old, fresh) {
  fresh.judge = old.judge;
  for (const key of judgeKeys) if (old.metrics[key]) fresh.metrics[key] = old.metrics[key];
  fresh.rows.forEach((row,i) => {
    const previous = old.rows[i];
    if (row.id !== previous.id) throw Error('记录不一致，请重新导入');
    row.judgment = previous.judgment;
    for (const side of ['baseline','candidate']) {
      for (const key of judgeKeys) if (key in previous[side]) row[side][key] = previous[side][key];
      row[side+'Signals'].push(...previous[side+'Signals'].filter(tag => tag in judgeTags));
    }
  });
  fresh.checks = fresh.checks.filter(c => !(c.rule in judgeRules))
    .concat(old.checks.filter(c => c.rule in judgeRules));
  fresh.passed = fresh.checks.every(c => c.passed);
}

function renderJudge() {
  const j = report.judge;
  renderAnalysis(j);
  $('judgeMode').textContent = j ? j.mode === 'DEMO' ? '人工样例 · 未调用模型' : j.model :
    config.enabled ? config.model+' · 待运行' : '尚未配置';
  $('judgeDemo').textContent = j?.mode === 'DEMO' ? '返回基础示例' : '查看裁判示例';
  $('judgeStats').replaceChildren();
  if (!j) {
    $('judgeNote').textContent = '评估回答忠实度、相关性和疑似幻觉。导入文件不会自动调用模型。';
    return;
  }
  const errors = j.analysis ? j.analysis.models.reduce((n,m)=>n+m.baseline.errors+m.candidate.errors,0)
    : j.baseline.errors+j.candidate.errors;
  $('judgeNote').textContent = (j.analysis?.models.length>1?'主裁判 '+j.model+' · ':'')+'有效回答　基线 '+j.baseline.scored+' / 候选 '+j.candidate.scored+
    '　·　配对 '+j.paired+' 题　·　拒答跳过 '+(j.baseline.abstained+j.candidate.abstained)+' 次　·　各裁判合计错误 '+errors+' 次';
  $('judgeStats').innerHTML = judgeKeys.map(key => {
    const a = j.baseline[key], b = j.candidate[key];
    const extra = key === 'hallucinationRate' ? '　'+j.candidate.flagged+' / '+j.candidate.scored+' 条' : '';
    return '<button data-judge="'+key+'"><span>'+labels[key]+(key==='hallucinationRate'?' ↓':' ↑')+
      '</span><strong>'+fmt(b,key)+'</strong><span class="sub">基线 '+fmt(a,key)+extra+'</span></button>';
  }).join('');
}
$('judgeStats').onclick = e => {
  const key = e.target.closest('[data-judge]')?.dataset.judge;
  if (!key) return;
  if (report.metrics[key]) $('metric').value = key;
  $('state').value = $('difficulty').value = $('category').value = $('query').value = '';
  $('signal').value = key === 'hallucinationRate' && report.judge.candidate.flagged ? 'HALLUCINATION_RISK' : '';
  renderChanges();
  document.querySelector('.cases').scrollIntoView({behavior:'smooth'});
};

function renderAnalysis(j) {
  const panel=$('analysis'), a=j?.analysis;
  panel.hidden=!a;
  panel.replaceChildren();
  if (!a) return;
  const rows=CostView.lines(a);
  const badges=[];
  report.rows.forEach((row,i)=>{
    for (const side of ['baseline','candidate']) {
      const r=row.judgment[side];
      const valid=[r,...(r.others||[])].filter(x=>x.verdict);
      if (valid.some(x=>judgeKeys.some(k=>x[k]!==valid[0][k])))
        badges.push('<button data-review="'+i+'">'+esc(row.id)+' · '+(side==='baseline'?'基线':'候选')+' ↗</button>');
    }
  });
  const compare=a.comparisons.length?'<section class="box">'+CostView.agreement(a)+
    (badges.length?'<div class="disputes">'+badges.join('')+'</div>':'')+'</section>':'';
  const scores=CostView.table(['裁判','有效 / 错误','忠实度','相关性','疑似幻觉率'],a.models.map((m,i)=>{
    const metric=k=>fmt(m.baseline[k],k)+' → '+fmt(m.candidate[k],k);
    return [esc(m.name)+(i?'':' · 主裁判'),(m.baseline.scored+m.candidate.scored)+' / '+(m.baseline.errors+m.candidate.errors),
      ...judgeKeys.map(metric)];
  }));
  const caption=j.mode==='DEMO'?'模拟用量与单价 · 未实际调用':'本次评审 · 按美元估算';
  panel.innerHTML=compare+'<section class="box"><div class="line heading"><h2>裁判评分</h2><span class="sub">基线 → 候选 · 质量门槛使用主裁判</span></div>'+scores+
    '</section><section class="box"><div class="line heading"><h2>Token 与费用</h2><a class="link" href="/costs.html'+(j.mode==='DEMO'?'#demo':'')+'">'+caption+' ↗</a></div>'+
    CostView.overview(rows)+CostView.breakdown(rows)+'</section>';
  panel.querySelectorAll('[data-review]').forEach(button=>button.onclick=()=>showSample(Number(button.dataset.review)));
}

function judgeDetails(result,contexts) {
  if (!result?.others?.length) return verdictDetails(result,contexts);
  const models=report.judge.analysis.models;
  return [result,...result.others].map((r,i)=>'<details '+(i===0?'open':'')+'><summary>'+
    esc(models[i].name)+' · '+(r.verdict?'忠实度 '+percent(r.faithfulness)+' / 相关性 '+percent(r.relevance):r.error?'评审异常':'已拒答')+
    '</summary>'+verdictDetails(r,null)+'</details>').join('')+verdictDetails(null,contexts);
}

function verdictDetails(result,contexts) {
  const sources = contexts ? '<details><summary>生成时的证据原文</summary>'+
    (Object.entries(contexts).map(([id,text]) => '<p><b>'+esc(id)+'</b><br>'+esc(text)+'</p>').join('') || '无')+'</details>' : '';
  if (!result) return sources;
  if (!result.verdict) return '<p>'+esc(result.error || '已拒答，跳过裁判')+'</p>'+sources;
  const names = {SUPPORTED:'原文支持',CONTRADICTED:'与原文矛盾',UNSUPPORTED:'证据不足'};
  return '<h3>忠实度 '+percent(result.faithfulness)+'　相关性 '+result.verdict.relevance+'/4</h3><p>'+
    esc(result.verdict.reason)+'</p>'+result.verdict.claims.map(c =>
      '<section class="claim"><span class="pill '+(c.label==='SUPPORTED'?'up':'down')+'">'+names[c.label]+
      '</span> <b>'+esc(c.text)+'</b>'+(c.quote?'<blockquote>'+esc(c.documentId)+' · '+esc(c.quote)+'</blockquote>':'')+
      '<p>'+esc(c.reason)+'</p></section>').join('')+sources;
}

function judgeHelp() {
  modal('接入大模型裁判','<p>'+esc(config.enabled ? config.model+' · '+config.host : config.message)+'</p>'+
    '<p>在启动 Java 的终端设置以下环境变量，重启后生效。密钥只放在服务端。</p>'+
    '<pre>RAGDIFF_JUDGE_URL     完整 Chat Completions URL\nRAGDIFF_JUDGE_MODEL   模型名称\nRAGDIFF_JUDGE_API_KEY 服务密钥，本地免鉴权可省略</pre>'+
    '<p>多模型模式通过 RAGDIFF_JUDGES 配置 1–4 个裁判，格式见 examples/judges.json。首位负责质量门槛，其余独立复核。</p>'+
    '<p>每个非拒答记录增加 contexts，以检索 ID 为键，值为生成时实际使用的文本。每批最多 50 题。拒答不计分。</p>'+
    '<p>裁判按原文逐条核对回答，区分支持、矛盾和证据不足。模型结论需要人工复核。报告会包含回答片段和证据原文。</p>'+
    '<a class="link" download href="/examples/judge-demo.json">下载带证据的输入示例 ↓</a>');
}
$('judgeHelp').onclick = judgeHelp;

async function judgeRequest(isDemo) {
  if (pending) return;
  pending = true;
  const controls = ['judgeRun','judgeDemo','import','export','k'].map($).concat($('cutoff').querySelector('button'));
  controls.forEach(c => c.disabled = true);
  $('error').hidden = true;
  $('judgeNote').textContent = isDemo ? '正在载入人工样例…' : '正在逐条评审，请保持页面打开。完成后将显示本批结果。';
  try {
    const res = isDemo ? await fetch('/api/judge/demo') : await fetch('/api/judge',{
      method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)
    });
    const payload = await res.json();
    if (!res.ok) throw Error(payload.error || '裁判请求失败');
    if (isDemo) { data = payload.experiment; demo = true; }
    report = isDemo ? payload.report : payload;
    render();
    if (res.headers.get('X-History-Error')) showError('裁判已完成，但写入历史库失败。请导出报告。');
  } catch (e) {
    showError(e.message);
    if (report) renderJudge();
  } finally {
    controls.forEach(c => c.disabled = false);
    pending = false;
  }
}
function loadJudgeDemo() { return judgeRequest(true); }
$('judgeDemo').onclick = async () => {
  if (report.judge?.mode !== 'DEMO') return loadJudgeDemo();
  const raw = await (await fetch('/examples/demo.json')).text();
  await evaluate(raw,true);
};
$('judgeRun').onclick = () => {
  if (!config.enabled) return judgeHelp();
  const runs = data.cases.flatMap(s => [s.baseline,s.candidate]).filter(r => !r.abstained);
  if (runs.some(r => !r.contexts || (!Object.keys(r.contexts).length && r.retrieved.length))) {
    return modal('缺少生成证据','<p>请导入含 contexts 的记录，或先加载裁判示例。</p><a class="link" download href="/examples/judge-demo.json">下载带证据的输入示例 ↓</a>');
  }
  if (!runs.length || data.cases.length > 50) return showError('每批最多 50 题，且至少有一条未拒答记录');
  modal('确认发送评审数据','<p>模型　'+esc(config.model)+'<br>服务　'+esc(config.host)+'</p><p>将发送每条问题、回答和证据原文，最多 '+
    (runs.length*config.count)+' 次请求。外部服务可能收费。请先确认数据可发往该服务。</p><button class="primary" id="judgeConfirm">确认运行</button>');
  $('judgeConfirm').onclick = () => { $('close').click(); judgeRequest(false); };
};
