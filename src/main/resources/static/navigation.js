'use strict';
(() => {
  const pages = [
    ['/', '评估看板', 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z'],
    ['/datasets.html', '数据集', 'M4 6a8 3 0 1 0 16 0 8 3 0 1 0-16 0v12a8 3 0 0 0 16 0V6 M4 12a8 3 0 0 0 16 0'],
    ['/lab.html', 'RAG 实验室', 'M9 3h6M10 3v6L4 19q-1 2 2 2h12q3 0 2-2L14 9V3M8 14h8'],
    ['/batch.html', '批量评测', 'M3 5h12M3 12h8M3 19h8 M15 10l7 4.5-7 4.5z'],
    ['/history.html', '实验历史', 'M3 4v5h5 M3 9a9 9 0 1 1 0 6 M12 7v5l3 2'],
    ['/insights.html', '链路诊断', 'M3 4h6v5H3z M15 15h6v5h-6z M9 6.5h6q3 0 3 3v5 M15 17.5H9q-3 0-3-3V9'],
    ['/monitor.html', '质量监控', 'M2 12h5l3-8 4 16 3-8h5'],
    ['/costs.html', '评测费用', 'M3 6h17v14H3z M3 6l14-3v3 M21 11h-6v4h6z']
  ];
  const icon = path => '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="'+path+'"/></svg>';
  const path = location.pathname === '/index.html' ? '/' : location.pathname;
  const top = document.querySelector('.rdTop');
  const menu = document.createElement('nav');
  menu.className = 'rail';
  menu.id = 'navigation';
  menu.setAttribute('aria-label','主导航');
  // Only application constants are interpolated. Session data is set as text.
  menu.innerHTML = '<div class="railBrand"><a class="brand" href="/"><img src="/mark.svg" width="30" alt="">RagDiff</a>'+
    '<button class="plain railClose" aria-label="关闭导航">'+icon('M5 5l14 14M5 19L19 5')+'</button></div>'+
    pages.map(([href,name,d],i) =>
      (i===0 || i===5 ? '<div class="railLabel">'+(i===0?'评测':'分析')+'</div>' : '')+
      '<a href="'+href+'"'+(href===path?' aria-current="page"':'')+'>'+icon(d)+name+'</a>').join('')+
    '<div class="railBottom"><a href="/swagger-ui/index.html">'+icon('M8 5H5v14h3 M16 5h3v14h-3 M14 8l-4 8')+'API 文档 ↗</a>'+
    '<a href="/account.html">'+icon('M8 7a4 4 0 1 0 8 0 4 4 0 1 0-8 0 M4 21v-2q0-5 8-5t8 5v2')+
    '<span id="profileLink">团队与项目</span></a></div>';
  const trigger = document.createElement('button');
  trigger.className = 'plain railTrigger';
  trigger.setAttribute('aria-label','打开导航');
  trigger.setAttribute('aria-controls',menu.id);
  trigger.innerHTML = icon('M3 5h18M3 12h18M3 19h18');
  const title = document.createElement('strong');
  title.className = 'pageName';
  title.textContent = pages.find(([href])=>href===path)?.[1] || 'RagDiff';
  const context = document.createElement('span');
  context.id = 'projectContext';
  top.prepend(trigger,title,context);
  document.body.prepend(menu);
  const compact = matchMedia('(max-width: 1100px)');
  const content = document.querySelector('main');
  let wasInert = false;
  const demoDownload = top.querySelector('[download="ragdiff-demo.json"]');
  function setMenu(open, restore = true) {
    if (demoDownload) {
      if (compact.matches) menu.querySelector('.railBottom').prepend(demoDownload);
      else top.querySelector('.pageTools').insertBefore(demoDownload, document.getElementById('import'));
    }
    trigger.setAttribute('aria-expanded', String(open));
    menu.hidden = compact.matches && !open;
    const wasOpen = document.body.classList.contains('menuOpen');
    if (open && !wasOpen) wasInert = content.inert;
    if (open || wasOpen) content.inert = open || wasInert;
    top.inert = open;
    document.body.classList.toggle('menuOpen',open);
    if (open) menu.querySelector('[aria-current="page"]').focus();
    else if (restore) trigger.focus();
  }
  trigger.onclick = () => setMenu(true);
  menu.querySelector('.railClose').onclick = () => setMenu(false);
  document.addEventListener('keydown', e => {
    if (e.key==='Escape' && document.body.classList.contains('menuOpen')) setMenu(false);
  });
  document.addEventListener('click', e => {
    if (document.body.classList.contains('menuOpen') && !menu.contains(e.target) && !trigger.contains(e.target)) setMenu(false);
  });
  compact.addEventListener('change', () => setMenu(false,false));
  window.addEventListener('pageshow', () => setMenu(false,false));
  setMenu(false,false);
})();
