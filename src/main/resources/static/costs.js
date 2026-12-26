'use strict';
const $ = id => document.getElementById(id);
const {safe,money,number,lines,table,overview,breakdown,agreement}=CostView;
let demo=location.hash==='#demo', current;
async function loadCosts() {
  $('download').disabled=$('toggle').disabled=$('days').disabled=true;
  $('error').hidden=true;
  $('dashboard').replaceChildren();
  $('days').hidden=demo;
  $('toggle').textContent=demo?'查看历史费用':'查看模拟数据';
  $('scope').textContent=demo?'模拟演示 · 三个虚构模型，单价与用量均为示例，未产生费用。':'汇总已入库的裁判评测和未完成任务的已保存用量，包含已归档实验。';
  try {
    const response=await fetch(demo?'/api/judge/demo':'/api/history/costs?days='+$('days').value,{cache:'no-store'});
    const data=await response.json();
    if (!demo && response.status===503) {
      $('days').hidden=true;
      $('dashboard').innerHTML='<section class="box storageHelp"><h2>历史费用需要连接 MySQL</h2><p>可先用三组模拟数据查看模型用量、单价和裁判分歧，不会调用外部接口。</p><button id="sample" class="primary">查看模拟费用</button></section>';
      $('sample').onclick=()=>$('toggle').click();
      return;
    }
    if (!response.ok) throw Error(data.error||'读取失败');
    const analysis=demo?data.report.judge.analysis:null;
    const rows=demo?lines(analysis):data.models;
    if (!rows.length) {
      $('dashboard').innerHTML='<section class="box blank"><h2>该时段还没有裁判费用记录</h2><p>运行一次在线裁判评测后，可在这里查看用量和分项费用。</p><button id="sample">查看三模型模拟示例</button></section>';
      $('sample').onclick=()=>$('toggle').click();
      return;
    }
    current=demo?{simulation:true,models:rows,analysis}:data;
    $('download').disabled=false;
    const heading=demo?'模拟模型明细':'模型费用明细';
    const details=demo?agreement(analysis)+'<a class="link" href="/#judge">查看分歧回答和逐条证据 →</a>':
      '<div class="line heading"><h2>近期评测</h2><span class="sub">最近 50 批 · 点击已完成的实验查看报告</span></div>'+
      table(['实验','保存时间','调用','复用','输入 Token','输出 Token','可计费 / 调用','估算费用'],data.recent.map(r=>[
        r.phase==='DONE'?'<a class="link" href="/?history='+encodeURIComponent(r.id)+'">'+safe(r.name)+'</a>':
          safe(r.name)+' <small>'+({CANCELLED:'已取消',FAILED:'异常'}[r.phase]||'尚未完成')+'</small>',new Date(r.savedMs).toLocaleString('zh-CN'),
        r.calls,r.reused,number(r.inputTokens),number(r.outputTokens),r.priced+' / '+r.calls,money(r.costUsd)]));
    $('dashboard').innerHTML=overview(rows)+'<section class="box"><div class="line heading"><h2>'+heading+
      '</h2><span class="sub">按已知费用计算占比</span></div>'+breakdown(rows)+'</section><section class="box">'+details+'</section>';
  } catch(e) { $('error').hidden=false; $('error').textContent=e.message; }
  finally { $('toggle').disabled=$('days').disabled=false; }
}
$('download').onclick=()=>{
  const link=document.createElement('a');
  link.href=URL.createObjectURL(new Blob([JSON.stringify(current,null,2)],{type:'application/json'}));
  link.download=demo?'ragdiff-costs-demo.json':'ragdiff-costs-'+$('days').value+'d.json';
  link.click();
  setTimeout(()=>URL.revokeObjectURL(link.href),1000);
};
$('toggle').onclick=()=>{ demo=!demo; history.replaceState(null,'',demo?'#demo':'/costs.html'); loadCosts(); };
$('days').onchange=loadCosts;
loadCosts();
