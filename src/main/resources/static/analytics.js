'use strict';
const CostView = (() => {
  const safe = s => String(s).replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
  const money = n => n==null?'—':n>0 && n<0.000001?'&lt; $0.000001':'$'+n.toLocaleString('en-US',{minimumFractionDigits:4,maximumFractionDigits:6});
  const pct = n => n==null?'—':(n*100).toFixed(1)+'%';
  const number = n => n.toLocaleString('en-US');
  function lines(analysis) {
    return analysis.models.map(({name,usage})=>({name,...usage,priced:usage.costUsd==null?0:usage.measured}));
  }
  function totals(rows) {
    const sum=k=>rows.reduce((n,r)=>n+(r[k]??0),0);
    const calls=sum('calls'), measured=sum('measured'), priced=sum('priced'), reused=sum('reused');
    const cost=priced||!calls?sum('costUsd'):null;
    return {calls,measured,priced,reused,cost,input:sum('inputTokens'),output:sum('outputTokens')};
  }
  function overview(rows) {
    const t=totals(rows);
    const card=(label,value,detail)=>'<div><span>'+label+'</span><strong>'+value+'</strong><span>'+detail+'</span></div>';
    return '<div class="spend">'+
      card('已知费用估算 · USD',money(t.cost),t.priced+' / '+t.calls+' 次可计费')+
      card('已知 Token 总量',number(t.input+t.output),'输入 '+number(t.input)+'　输出 '+number(t.output))+
      card('裁判调用',number(t.calls),'另有 '+t.reused+' 次复用')+
      card('用量覆盖率',pct(t.calls?t.measured/t.calls:null),t.measured+' 次返回完整用量')+'</div>'+
      (t.priced<t.calls?'<p class="notice">有 '+(t.calls-t.measured)+' 次调用缺少用量，另有 '+(t.measured-t.priced)+' 次缺少单价。以上仅为已知部分。</p>':'');
  }
  function table(headers,rows) {
    return '<div class="scroll"><table><thead><tr>'+headers.map(h=>'<th>'+h+'</th>').join('')+'</tr></thead><tbody>'+
      rows.map(row=>'<tr>'+row.map((c,i)=>'<td data-label="'+safe(headers[i])+'">'+c+'</td>').join('')+'</tr>').join('')+'</tbody></table></div>';
  }
  function breakdown(rows) {
    const t=totals(rows);
    return table(['裁判模型','调用','输入 Token','输出 Token','可计费 / 调用','估算费用','费用占比'],
      rows.map(r=>{
        const share=t.cost && r.costUsd!=null?r.costUsd/t.cost:null;
        const rate=r.rate?.inputPerMillion!=null?'<div class="sub">每百万 $'+r.rate.inputPerMillion+' / $'+r.rate.outputPerMillion+'</div>':'';
        return ['<b>'+safe(r.name)+'</b>'+rate,number(r.calls),number(r.inputTokens),number(r.outputTokens),
          r.priced+' / '+r.calls,money(r.costUsd),'<div class="share"><i><i style="width:'+((share||0)*100)+'%"></i></i>'+pct(share)+'</div>'];
      }));
  }
  function agreement(a) {
    if (!a.comparisons.length) return '';
    return '<div class="line heading"><h2>评分一致性</h2><span class="chip">'+a.disputed+' / '+a.comparable+' 条回答有分歧</span></div>'+
      table(['裁判组合','共同评分','忠实度平均绝对差','相关性平均绝对差','幻觉判断一致率','Cohen’s κ'],a.comparisons.map(c=>[
        safe(c.left)+' × '+safe(c.right),c.count,pct(c.faithfulnessMae),pct(c.relevanceMae),pct(c.hallucinationAgreement),
        c.kappa==null?'—':c.kappa.toFixed(3)]))+
      '<p class="sub">按同一回答配对，排除拒答和失败。评分差越小越接近。κ 校正随机一致，缺少共同样本或无变化且完全一致时显示 —。</p>';
  }
  return {safe,money,number,pct,lines,totals,overview,table,breakdown,agreement};
})();
