'use strict';
(()=>{
  const nativeFetch=window.fetch.bind(window);
  const onAccount=location.pathname==='/account.html';
  const read=key=>sessionStorage.getItem('rd.'+key);
  function set(key,value){sessionStorage.setItem('rd.'+key,value)}
  function clear(){for(const key of ['token','project'])sessionStorage.removeItem('rd.'+key)}
  const roles={ADMIN:'管理员',EDITOR:'编辑者',VIEWER:'只读'};
  function login(){
    clear();
    if(!onAccount)location.replace('/account.html');
  }
  async function start(){
    const status=await nativeFetch('/api/auth/status',{cache:'no-store'});
    if(!status.ok)throw Error('服务状态不可用');
    const {team}=await status.json();
    if(!team)return {team};
    if(!read('token')){login();return {team}}
    const res=await nativeFetch('/api/auth/me',{headers:{Authorization:'Bearer '+read('token')}});
    if(res.status===401){login();return {team}}
    if(!res.ok)throw Error('无法读取用户信息');
    const profile=await res.json();
    const project=profile.projects.find(p=>String(p.id)===read('project'))||profile.projects[0];
    if(project)set('project',project.id);
    else if(!onAccount)location.replace('/account.html');
    return {team,profile,project};
  }
  const ready=start();
  window.RagSession={ready,roles,set,clear,read};
  window.fetch=async(resource,opts={})=>{
    const url=new URL(resource instanceof Request?resource.url:resource,location.href);
    if(url.origin!==location.origin||!url.pathname.startsWith('/api/'))return nativeFetch(resource,opts);
    const session=await ready;
    if(!session.team)return nativeFetch(resource,opts);
    const headers=new Headers(opts.headers||(resource instanceof Request?resource.headers:{}));
    if(read('token'))headers.set('Authorization','Bearer '+read('token'));
    if(read('project'))headers.set('X-Project-Id',read('project'));
    const res=await nativeFetch(resource,{...opts,headers,redirect:'error'});
    if(res.status===401&&!onAccount)login();
    return res;
  };
  document.addEventListener('DOMContentLoaded',async()=>{
    if(onAccount)return;
    const bar=document.createElement('div');
    bar.className='rdSession';
    document.querySelector('header').after(bar);
    const wrap=document.createElement('div');wrap.className='wrap';bar.append(wrap);
    try{
      const {team,project,profile}=await ready;
      const name=document.createElement('span');
      name.textContent=team&&project?project.workspace+'  /  '+project.name+'　·　'+roles[project.role]:'本机单人模式';
      wrap.append(name);
      const docs=document.createElement('a');docs.href='/swagger-ui/index.html';docs.textContent='API 文档 ↗';wrap.append(docs);
      const account=document.createElement('a');account.href='/account.html';
      account.textContent=profile?profile.username+' · 切换项目':'团队模式';wrap.append(account);
      if(team)document.addEventListener('click',async event=>{
        const link=event.target.closest('a[download]');
        if(!link||!link.getAttribute('href')?.startsWith('/api/'))return;
        event.preventDefault();
        const response=await fetch(link.href);
        if(!response.ok){alert('无法下载，请确认项目权限');return}
        const tmp=document.createElement('a');
        tmp.href=URL.createObjectURL(await response.blob());tmp.download=link.download;tmp.click();
        setTimeout(()=>URL.revokeObjectURL(tmp.href),2000);
      });
    }catch(e){wrap.textContent=e.message}
  });
  addEventListener('pageshow',e=>{if(e.persisted)location.reload()});
})();
