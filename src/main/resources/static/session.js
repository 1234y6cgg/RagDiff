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
    const context=document.getElementById('projectContext');
    try{
      const {team,project,profile}=await ready;
      context.textContent=team&&project?project.workspace+' / '+project.name+' · '+roles[project.role]:'本机单人模式';
      context.title=context.textContent;
      if(profile)document.getElementById('profileLink').textContent=profile.username+' · 切换项目';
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
    }catch(e){context.textContent=e.message}
  });
  addEventListener('pageshow',e=>{if(e.persisted)location.reload()});
})();
