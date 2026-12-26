'use strict';
const $=id=>document.getElementById(id);
const session=window.RagSession;
const escapeText=s=>String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const roleOptions=role=>Object.entries(session.roles).map(([key,title])=>'<option value="'+key+'" '+(key===role?'selected':'')+'>'+title+'</option>').join('');
function error(e){$('error').hidden=false;$('error').textContent=e.message}
async function request(path,method='GET',body){
  const r=await fetch('/api/auth/'+path,{method,headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
  const result=await r.json().catch(()=>null);
  if(!r.ok)throw Error(result?.error||'请求失败 · '+r.status);
  return result;
}
function select(id){session.set('project',id);location.replace('/account.html')}
function end(){session.clear();location.replace('/account.html')}
function field(id,title,type='text',required=true){
  return '<label>'+title+'<input id="'+id+'" type="'+type+'" '+(type==='password'?'autocomplete="new-password" maxlength="128" minlength="12"':'maxlength="80"')+(required?' required':'')+'></label>';
}
function modal(title,fields,action){
  $('modalTitle').textContent=title;$('fields').innerHTML=fields;$('invalid').textContent='';
  $('edit').onsubmit=async e=>{
    e.preventDefault();$('submit').disabled=true;
    try{await action()}catch(ex){$('invalid').textContent=ex.message}finally{$('submit').disabled=false}
  };
  $('modal').showModal();
}
$('cancel').onclick=()=>$('modal').close();
function revealPassword(visible) {
  $('password').type = visible ? 'text' : 'password';
  $('reveal').setAttribute('aria-pressed',String(visible));
}
$('reveal').onclick=()=>revealPassword($('password').type==='password');
$('sign').onsubmit=async e=>{
  e.preventDefault();revealPassword(false);const btn=e.target.querySelector('[type=submit]');btn.disabled=true;
  try{
    const value=await request('login','POST',{username:$('username').value.trim(),password:$('password').value});
    session.clear();session.set('token',value.token);location.replace('/account.html');
  }catch(ex){error(ex);$('password').value=''}finally{btn.disabled=false}
};
$('logout').onclick=async()=>{
  try{await request('logout','POST');end()}catch(e){error(e)}
};
$('change').onclick=()=>modal('修改密码',field('currentPassword','当前密码','password')+field('newPassword','新密码（至少 12 个字符）','password'),async()=>{
  await request('password','PUT',{current:$('currentPassword').value,replacement:$('newPassword').value});end();
});
$('addSpace').onclick=()=>modal('新建工作空间',field('spaceName','工作空间名称'),async()=>{
  select((await request('workspaces','POST',{name:$('spaceName').value})).projectId);
});
$('addMember').onclick=()=>modal('添加项目成员',field('account','用户名')+
  field('initial','新账号初始密码（已有账号请留空）','password',false)+
  '<label>项目角色<select id="role">'+roleOptions('VIEWER')+'</select></label>',async()=>{
  await request('members','PUT',{username:$('account').value,initialPassword:$('initial').value||null,role:$('role').value});
  location.reload();
});
async function render({team,profile,project}){
  if(!team){$('local').hidden=false;return}
  if(!profile){$('login').hidden=false;return}
  $('team').hidden=$('logout').hidden=false;
  $('identity').textContent=profile.username+'　·　'+(profile.siteAdmin?'站点管理员':'团队成员')+'　·　可访问 '+profile.projects.length+' 个项目';
  $('addSpace').hidden=!profile.siteAdmin;
  let ws;
  for(const p of profile.projects){
    if(ws!==p.workspaceId){
      const label=document.createElement('h3');label.textContent=p.workspace;$('spaces').append(label);ws=p.workspaceId;
    }
    const button=document.createElement('button');button.setAttribute('aria-pressed',p.id===project.id);
    button.innerHTML='<span>'+escapeText(p.name)+'</span><small>'+session.roles[p.role]+'</small>';
    button.onclick=()=>select(p.id);$('spaces').append(button);
  }
  if(!project){$('shortcuts').hidden=true;$('project').textContent='暂无项目，请联系管理员添加权限';return}
  $('back').hidden=false;$('addProject').hidden=!project.owner;
  $('addProject').onclick=()=>modal('新建项目',field('projectName','项目名称'),async()=>{
    select((await request('workspaces/'+project.workspaceId+'/projects','POST',{name:$('projectName').value})).projectId);
  });
  $('current').textContent=project.workspace+'　/　'+session.roles[project.role]+'　·　项目 ID '+project.id;
  $('project').textContent=project.name;
  if(project.role!=='ADMIN')return;
  $('management').hidden=false;
  for(const member of await request('members')){
    const line=document.createElement('div');line.className='member';
    line.innerHTML='<b>'+escapeText(member.username)+'</b>';
    if(member.owner||member.username===profile.username){
      line.innerHTML+='<span class="chip">'+(member.owner?'工作空间所有者':'当前账号')+'</span>';
    }else{
      line.innerHTML+='<select aria-label="项目角色">'+roleOptions(member.role)+'</select><button class="plain down">移除</button>';
      line.querySelector('select').onchange=async e=>{
        try{await request('members','PUT',{username:member.username,role:e.target.value});location.reload()}
        catch(ex){e.target.value=member.role;error(ex)}
      };
      line.querySelector('button').onclick=async()=>{
        if(!confirm('确认移除 '+member.username+' 对当前项目的访问权限？'))return;
        try{await request('members/'+member.userId,'DELETE');location.reload()}catch(ex){error(ex)}
      };
    }
    $('members').append(line);
  }
}
session.ready.then(render).catch(error);
