'use strict';
const $=id=>document.getElementById(id);
const esc=v=>String(v??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
const levels={EASY:'简单',MEDIUM:'中等',HARD:'困难'};
const states={PENDING:'待审核',APPROVED:'已通过',REJECTED:'已驳回'};
const origins={MANUAL:'手动',LOCAL:'本地规则',MODEL:'生成模型'};
const opts=(map,all)=>(all?'<option value="">'+all+'</option>':'')+
  Object.entries(map).map(([k,v])=>'<option value="'+esc(k)+'">'+esc(v)+'</option>').join('');
const button=(id,label,cls='primary')=>'<button class="'+cls+'" id="'+id+'">'+label+'</button>';
const field=(id,label,value='',type='text')=>'<label>'+label+'<input id="'+id+'" type="'+type+'" value="'+esc(value)+'"></label>';
const area=(id,label,value='',rows=3)=>'<label>'+label+'<textarea id="'+id+'" rows="'+rows+'">'+esc(value)+'</textarea></label>';
const date=ms=>new Date(ms).toLocaleString('zh-CN',{hour12:false});
const docs=()=>draft.sources.map(s=>'<option value="'+esc(s.id)+'">'+esc(s.id+' · '+s.name)+'</option>').join('');
let draft,library,versions=[],view='items',busy=false,timer;
$('state').innerHTML=opts(states,'全部状态');
$('level').innerHTML=opts(levels,'全部难度');
async function request(path='',method='GET',body) {
  const init={method,cache:'no-store'};
  if (body instanceof FormData) init.body=body;
  else if(body!==undefined) {init.headers={'Content-Type':'application/json'};init.body=JSON.stringify(body);}
  const r=await fetch('/api/datasets'+path,init);
  const value=await r.json().catch(()=>({}));
  if (!r.ok) throw Error(value.error || (r.status===413?'文件超过 5 MiB':'请求失败，请检查输入或刷新页面'));
  return value;
}
async function action(work) {
  if (busy) return;
  busy=true;
  $('error').hidden=$('issue').hidden=true;
  const modal=$('dialog').open;
  if(modal) $('body').inert=true;
  $('close').disabled=true;
  $('close').textContent='…';
  document.querySelector('main').inert=true;
  try {await work();}
  catch(e) {
    const target=$('dialog').open?$('issue'):$('error');
    target.hidden=false;
    target.textContent=e.message;
    target.scrollIntoView({block:'nearest'});
  } finally {
    busy=false;
    $('body').inert=false;
    $('close').disabled=false;
    $('close').textContent='×';
    document.querySelector('main').inert=false;
  }
}
function toast(text) {
  clearTimeout(timer);
  $('toast').textContent=text;
  $('toast').hidden=false;
  timer=setTimeout(()=>$('toast').hidden=true,3200);
}
function modal(title,html,wide=false) {
  $('caption').textContent=title;
  $('body').innerHTML=html;
  $('issue').hidden=true;
  $('dialog').classList.toggle('wide',wide);
  if(!$('dialog').open) $('dialog').showModal();
  $('dialog').scrollTop=0;
}
$('close').onclick=()=>$('dialog').close();
$('dialog').oncancel=e=>{if(busy)e.preventDefault();};
function reset() { $('state').value=$('level').value=$('search').value=''; }
async function load(id,tab='items',initial=false) {
  library=await request();
  $('db').textContent=library.persistent?'MySQL · 已连接':'内存模式 · 重启后清空';
  const selected=library.items.find(d=>d.id===id);
  if (selected && initial) $('archived').checked=selected.archived;
  const current=selected || library.items.find(d=>d.archived===$('archived').checked);
  draft=current?await request('/'+current.id):null;
  versions=draft?await request('/'+draft.id+'/versions'):[];
  history.replaceState(null,'',draft?'#'+draft.id:location.pathname);
  $('empty').hidden=!!draft;
  $('workspace').hidden=!draft;
  showLibrary();
  if (!draft) return;
  $('title').textContent=draft.name;
  $('stamp').textContent=(draft.archived?'已归档':draft.latest?'最新发布 v'+draft.latest:'尚未发布')+'　·　更新于 '+date(draft.updatedMs);
  for(const key of ['upload','generate','manual','publish']) $(key).hidden=draft.archived;
  $('manual').disabled=$('generate').disabled=!draft.sources.length;
  $('openLab').hidden=draft.archived||!draft.sources.length;
  $('openLab').href='/lab.html?dataset='+encodeURIComponent(draft.id)+'&version=draft';
  const count=state=>draft.items.filter(i=>i.label.state===state).length;
  $('publish').disabled=!count('APPROVED');
  $('stats').innerHTML=[['题目总数',draft.items.length],...Object.keys(states).map(k=>[states[k],count(k)])]
    .map(([label,n])=>'<div><span class="sub">'+label+'</span><b>'+n+'</b></div>').join('');
  const dist=Object.entries(levels).map(([k,v])=>[k,v,draft.items.filter(i=>i.label.difficulty===k).length]);
  $('levels').innerHTML=dist.map(([k,v,n])=>'<b class="'+k+'">'+v+' '+n+'</b>').join('');
  $('bar').innerHTML=dist.map(([k,v,n])=>'<i class="'+k+'" style="width:'+n*100/(draft.items.length||1)+'%"></i>').join('');
  show(tab);
}
function showLibrary() {
  const items=library.items.filter(d=>d.archived===$('archived').checked&&d.name.toLowerCase().includes($('find').value.trim().toLowerCase()));
  $('library').innerHTML=items.map(d=>'<button data-id="'+d.id+'" aria-current="'+(d.id===draft?.id)+'">'+esc(d.name)+
    '<span>'+d.documents+' 份文档 · '+d.total+' 题 · '+(d.latest?'v'+d.latest:'草稿')+'</span></button>').join('')||'<p class="sub">没有匹配的数据集</p>';
}
$('library').onclick=e=>{
  const id=e.target.closest('button')?.dataset.id;
  if(id) action(()=>{reset();return load(id);});
};
$('find').oninput=showLibrary;
$('archived').onchange=()=>action(()=>{reset();return load();});
$('refresh').onclick=()=>action(()=>load(draft?.id,view));
function show(tab) {
  view=tab;
  document.querySelectorAll('[data-view]').forEach(el=>el.setAttribute('aria-pressed',el.dataset.view===tab));
  $('filters').hidden=tab!=='items';
  const rows=$('rows');
  if(tab==='items') {
    const items=draft.items.filter(({id,label:a})=>(!$('state').value||a.state===$('state').value)&&
      (!$('level').value||a.difficulty===$('level').value)&&
      [id,a.question,a.category,a.sourceId,...a.answers].join(' ').toLowerCase().includes($('search').value.trim().toLowerCase()));
    rows.innerHTML=items.map(({id,label:a,origin})=>'<div class="entry"><div><b>'+esc(a.question)+'</b>'+
      '<div class="sub">'+esc(a.sourceId)+'　·　'+esc(a.category)+'　·　'+origins[origin]+
      (!a.answers.length?'　·　应拒答':'')+'</div></div><span class="pill '+a.difficulty+'">'+levels[a.difficulty]+
      '</span><span class="pill '+({APPROVED:'up',REJECTED:'down',PENDING:'PENDING'})[a.state]+'">'+states[a.state]+
      '</span><button class="link" data-item="'+id+'">'+(draft.archived?'查看':a.state==='PENDING'?'审核 →':'编辑')+'</button></div>').join('');
    if(!items.length) rows.innerHTML='<p class="zero">'+(draft.items.length?'没有符合条件的题目':draft.sources.length?'点击「生成问答」或手动出题。':'先导入文档，再生成问答。')+'</p>';
  } else if(tab==='docs') {
    rows.innerHTML=draft.sources.map((d,i)=>'<div class="entry detail"><div><b>'+esc(d.name)+'</b><div class="sub">'+esc(d.id)+' · '+d.text.length+' 字符</div></div>'+
      '<div class="actions"><button data-doc="'+i+'">查看原文</button>'+(draft.archived?'':'<button data-gen="'+i+'">生成问答</button>')+'</div></div>').join('')||
      '<p class="zero">尚未导入文档</p>';
  } else {
    rows.innerHTML=versions.map(v=>'<div class="entry detail"><div><b>v'+v.number+'　'+esc(v.note||'已发布')+'</b><div class="sub">'+date(v.savedMs)+' · '+v.count+' 题</div></div>'+
      '<div class="actions"><a class="link" href="/lab.html?dataset='+encodeURIComponent(draft.id)+'&amp;version='+v.number+'">实验室 ↗</a><button data-version="'+v.number+'">查看与对比</button><button class="primary" data-use="'+v.number+'">导出或评测</button></div></div>').join('')||
      '<p class="zero">审核通过题目后即可发布版本。</p>';
  }
}
document.querySelectorAll('[data-view]').forEach(b=>b.onclick=()=>show(b.dataset.view));
for(const id of ['state','level','search']) $(id).oninput=()=>show('items');
$('rows').onclick=e=>{
  const d=e.target.closest('button')?.dataset;
  if(!d) return;
  if(d.item) edit(draft.items.find(i=>i.id===d.item));
  if(d.doc) source(draft.sources[d.doc]);
  if(d.gen) generate(draft.sources[d.gen].id);
  if(d.version) action(()=>inspect(Number(d.version)));
  if(d.use) use(d.use);
};
async function mutate(path,method,body,tab='items',message='已保存') {
  const updated=await request('/'+draft.id+path+(path.includes('?')?'&':'?')+'revision='+draft.revision,method,body);
  $('dialog').close();
  $('archived').checked=updated.archived;
  if(tab==='items'&&path==='/generate') reset();
  toast(typeof message==='function'?message(updated):message);
  await load(updated.id,tab);
}
async function create(path,body) {
  const d=await request(path,'POST',body);
  $('dialog').close();
  $('find').value='';
  $('archived').checked=false;
  reset();
  await load(d.id);
}
$('sample').onclick=()=>action(()=>create('/demo'));
$('create').onclick=()=>{
  modal('新建数据集',field('name','数据集名称')+'<div class="actions">'+button('submit','创建')+'</div>');
  $('submit').onclick=()=>action(()=>create('',{name:$('name').value}));
};
$('manage').onclick=()=>{
  modal('管理数据集',field('name','数据集名称',draft.name)+'<div class="actions">'+
    button('archive',draft.archived?'恢复数据集':'归档数据集','danger')+button('submit','保存名称')+'</div>');
  for(const id of ['archive','submit']) $(id).onclick=()=>action(()=>mutate('','PUT',{name:$('name').value,archived:id==='archive'?!draft.archived:draft.archived},view));
};
$('upload').onclick=()=>{
  modal('导入文档','<p class="sub">请选择不超过 5 MiB 的 TXT、MD、DOCX 或文本型 PDF。也可以直接粘贴正文。每份最多 6 万字符。</p>'+
    '<input id="file" aria-label="选择文件" type="file" accept=".txt,.md,.markdown,.docx,.pdf">'+
    field('code','文档 ID · 应与被测 RAG 的检索 ID 一致')+field('name','文档标题')+
    area('text','粘贴正文（未选文件时）','',6)+'<div class="actions">'+button('submit','导入')+'</div>');
  $('file').onchange=()=>{
    const f=$('file').files[0];
    $('text').disabled=!!f;
    if(f) {
      const name=f.name.replace(/\.[^.]+$/,'');
      if(!$('name').value) $('name').value=name;
      if(!$('code').value) $('code').value=name;
    }
  };
  $('submit').onclick=()=>action(()=>{
    const file=$('file').files[0],code=$('code').value,name=$('name').value;
    if(!file) return mutate('/documents','POST',{id:code,name,text:$('text').value},'docs');
    if(file.size>5242880) throw Error('文件超过 5 MiB');
    const form=new FormData();
    form.append('file',file);form.append('code',code);form.append('name',name);
    return mutate('/documents','POST',form,'docs');
  });
};
function source(doc) {
  modal(doc.name,'<p>'+esc(doc.id)+'</p><pre>'+esc(doc.text)+'</pre>'+(draft.archived?'':'<div class="actions">'+button('remove','移除文档','danger')+'</div>'));
  if(!draft.archived) $('remove').onclick=()=>{if(confirm('从草稿移除这份文档？')) action(()=>mutate('/documents?code='+encodeURIComponent(doc.id),'DELETE',undefined,'docs'));};
}
$('generate').onclick=()=>generate();
function generate(id) {
  modal('生成候选问答','<label>来源文档<select id="doc">'+docs()+'</select></label>'+
    '<label>出题方式<select id="mode"><option value="LOCAL">本地规则 · 不联网</option>'+
    '<option value="MODEL" '+(library.generator?'':'disabled')+'>模型出题 · '+esc(library.generator||'未配置')+'</option></select></label>'+
    '<div class="pair">'+field('quantity','最多生成题数（1–20）',8,'number')+
    '<label>目标难度<select id="grade">'+opts(levels,'混合难度')+'</select></label></div>'+
    '<p class="sub">本地规则适合「字段：值」和含数字的说明。简单题查找事实，中等题关注条件，困难题组合两条信息。实际题数取决于内容，重复题自动跳过。所有新题均待审核。</p>'+
    '<div class="actions">'+button('submit','开始生成')+'</div>');
  if(id) $('doc').value=id;
  $('submit').onclick=()=>action(()=>{
    const mode=$('mode').value;
    if(mode==='MODEL'&&!confirm('将把整份所选文档发送到 '+library.generator+'。可能产生费用，且不计入裁判费用看板。确认发送？')) return;
    const before=draft.items.length;
    return mutate('/generate','POST',{mode,sourceId:$('doc').value,count:Number($('quantity').value),difficulty:$('grade').value||null},'items',
      d=>'新增 '+(d.items.length-before)+' 道待审核题');
  });
}
$('manual').onclick=()=>edit(null);
function edit(item) {
  const a=item?.label||{answers:[''],category:'通用',difficulty:'EASY',sourceId:draft.sources[0].id};
  modal(item?'题目审核 · '+item.id:'手动出题','<div class="pair"><div><label>来源文档<select id="doc">'+docs()+'</select></label>'+
    '<div id="sourceText"></div><p class="sub">高亮部分为当前证据。可直接复制原文至证据栏。</p></div><div>'+
    area('question','问题',a.question,2)+'<div class="pair">'+field('category','分类',a.category)+
    '<label>难度<select id="grade">'+opts(levels)+'</select></label></div>'+
    '<label><input type="checkbox" id="abstain"> 应拒答 · 此题没有依据充分的答案</label>'+
    area('answers','参考答案 · 每行一种等价表述',a.answers.join('\n'),2)+
    area('quote','证据原文 · 需与来源连续匹配',a.quote,3)+area('note','审核备注',a.note,2)+'</div></div>'+
    (draft.archived?'':'<div class="actions">'+(item?button('remove','移除','danger'):'')+button('reject','驳回','')+
      button('save','保存为待审','')+button('approve','保存并通过')+'</div>'),true);
  $('doc').value=a.sourceId;
  $('grade').value=a.difficulty;
  $('abstain').checked=!a.answers.length;
  $('abstain').onchange=()=>$('answers').disabled=$('abstain').checked;
  $('abstain').onchange();
  const preview=()=>{
    const text=draft.sources.find(d=>d.id===$('doc').value).text,quote=$('quote').value.trim(),at=text.indexOf(quote);
    $('sourceText').innerHTML=!quote||at<0?esc(text):esc(text.slice(0,at))+'<mark>'+esc(quote)+'</mark>'+esc(text.slice(at+quote.length));
    const mark=$('sourceText').querySelector('mark');
    if(mark) $('sourceText').scrollTop=mark.offsetTop-$('sourceText').offsetTop-60;
  };
  $('doc').onchange=$('quote').oninput=preview;
  preview();
  if(draft.archived) {
    $('body').querySelectorAll('input,textarea,select').forEach(el=>el.disabled=true);
    return;
  }
  if(item) $('remove').onclick=()=>{if(confirm('从草稿移除这道题？已发布版本不会改变。')) action(()=>mutate('/items/'+item.id,'DELETE'));};
  for(const [key,state] of Object.entries({approve:'APPROVED',save:'PENDING',reject:'REJECTED'})) $(key).onclick=()=>action(()=>{
    const answers=$('abstain').checked?[]:$('answers').value.split('\n').map(s=>s.trim()).filter(Boolean);
    if(!answers.length&&!$('abstain').checked) throw Error('请填写参考答案或标为应拒答');
    return mutate('/items'+(item?'/'+item.id:''),item?'PUT':'POST',{sourceId:$('doc').value,question:$('question').value,
      category:$('category').value,answers,difficulty:$('grade').value,quote:$('quote').value,note:$('note').value,state});
  });
}
$('publish').onclick=()=>{
  const n=draft.items.filter(i=>i.label.state==='APPROVED').length;
  modal('发布 v'+(draft.latest+1),'<p>本次只发布已通过的 '+n+' 道题。另有 '+(draft.items.length-n)+' 道待审核或已驳回的题目保留在草稿。</p>'+
    area('note','版本说明')+'<div class="actions">'+button('submit','确认发布')+'</div>');
  $('submit').onclick=()=>action(()=>mutate('/versions','POST',{note:$('note').value},'versions','版本已发布'));
};
async function inspect(number) {
  const base='/'+draft.id+'/versions/';
  const v=await request(base+number);
  const previous=number>1?(await request(base+(number-1))).items:[];
  const old=new Map(previous.map(i=>[i.id,i]));
  const rows=v.items.map(i=>{
    const a=i.label,prior=old.get(i.id)?.label;
    old.delete(i.id);
    const change=!prior?'新增':JSON.stringify(prior)===JSON.stringify(a)?'未变':'修改';
    return '<div class="entry"><small>'+change+' · '+levels[a.difficulty]+' · '+esc(a.sourceId)+'</small><p><b>'+esc(a.question)+'</b></p>'+
      '<p>'+esc(a.answers.join(' / ')||'应拒答')+'</p><div class="sub">'+esc(a.quote)+'\n'+esc(a.note)+'</div>'+
      (change==='修改'?'<details><summary>上版标注</summary><pre>'+esc(JSON.stringify(prior,null,2))+'</pre></details>':'')+'</div>';
  });
  for (const i of old.values()) rows.push('<div class="entry"><small>移除</small> '+esc(i.label.question)+'</div>');
  modal('v'+number+(number>1?' 与 v'+(number-1)+' 对比':' · 初始版本'),'<p>'+esc(v.name)+' · '+v.items.length+' 题</p>'+
    (draft.archived?'':button('restore','用此版本恢复草稿',''))+rows.join(''));
  if(!draft.archived) $('restore').onclick=()=>{if(confirm('将用此版本的文档和已通过题目替换当前草稿，未发布内容会丢失。确定恢复？'))
    action(()=>{reset();return mutate('/versions/'+number+'/restore','POST');});};
}
function use(number) {
  modal('使用 v'+number,'<div class="pair">'+field('base','基线名称','Baseline')+field('candidate','候选名称','Candidate')+'</div>'+
    '<div class="pair">'+field('kValue','Top K','3','number')+'<label>题目难度<select id="grade">'+opts(levels,'全部难度')+'</select></label></div>'+
    '<p class="sub">仅包含已通过的问答与相关文档 ID。不会导出来源正文或审核备注。打开批量评测后仍需确认运行。</p>'+
    '<div class="actions">'+button('download','下载 JSON','')+button('run','带入批量评测 →')+'</div>');
  for(const key of ['download','run']) $(key).onclick=()=>action(async()=>{
    const params=new URLSearchParams({baseline:$('base').value,candidate:$('candidate').value,k:$('kValue').value});
    if($('grade').value) params.set('difficulty',$('grade').value);
    const suite=await request('/'+draft.id+'/versions/'+number+'/suite?'+params);
    if(key==='run') {
      params.set('dataset',draft.id);params.set('version',number);
      location.href='/batch.html?'+params;
    } else {
      const link=document.createElement('a');
      link.href=URL.createObjectURL(new Blob([JSON.stringify(suite,null,2)],{type:'application/json'}));
      link.download='suite-'+draft.id.slice(0,8)+'-v'+number+($('grade').value||'')+'.json';
      link.click();setTimeout(()=>URL.revokeObjectURL(link.href),1000);
    }
  });
}
action(()=>load(location.hash.slice(1),'items',true));
