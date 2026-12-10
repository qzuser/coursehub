/* CourseHub Web SPA — 零依赖原生 JS */
const API = '';
let current = 'dashboard';
let selectedAccount = localStorage.getItem('ch-account')||'';
let ACCOUNTS = [];   // [{slug,name,...}]
const PLATS = [['zhs','智慧树'],['icve','智慧职教'],['chaoxing','学习通']];
const platLabel = k => (PLATS.find(p=>p[0]===k)||[k,k])[1];
const platOptions = (sel='') => `<option value="" ${sel===''?'selected':''}>全部平台</option>`+PLATS.map(([v,n])=>`<option value="${v}" ${v===sel?'selected':''}>${n}</option>`).join('');
async function loadAccounts(){ const d=await api('/api/accounts'); ACCOUNTS=d.items||[]; return ACCOUNTS; }
const accountOptions = (withAll=false) => (withAll?`<option value="">全部账号</option>`:'')+ACCOUNTS.map(a=>`<option value="${esc(a.slug)}" ${a.slug===selectedAccount?'selected':''}>${esc(a.name)}</option>`).join('');
function setAccount(v){
  selectedAccount=v; localStorage.setItem('ch-account',v);
  // 同步到所有页面级选择，保证进入课程/作业等页默认跟随全局账号
  for(const k of ['courses','homework','schedules']) window['pageAccount_'+k]=v;
  refresh();
}
const PAGES = [
  ['dashboard','总览','⌂','一切从这里开始，掌握全局'],
  ['platforms','平台登录','◉','所有账号的三平台登录状态与入口'],
  ['courses','课程','▤','三平台课程与章节进度'],
  ['homework','作业','✓','扫描、勾选、提交作业'],
  ['tasks','队列池','⇄','任务队列与并发控制'],
  ['proxies','代理池','⇢','代理节点与健康检查'],
  ['schedules','计划任务','◷','定时与周期任务'],
  ['settings','设置','⚙','刷课参数与平台配置'],
  ['activity','任务动态','◈','所有账号的刷课与作业动态'],
  ['logs','日志','≡','运行记录'],
];

/** 页面级账号选择：默认跟随全局账号（''=全部账号），可在页面内临时覆盖 */
function accountPicker(page, onchange){
  const has=Object.prototype.hasOwnProperty.call(window,'pageAccount_'+page);
  const cur=has?window['pageAccount_'+page]:(selectedAccount||'');
  return `<div class="card" style="margin-bottom:16px;border-left:3px solid var(--hi)">
    <div class="row wrap" style="gap:10px">
      <b>选择账号</b>
      <select id="ap_${page}" style="min-width:240px;padding:8px 12px;font-size:15px" onchange="window['pageAccount_${page}']=this.value;${onchange}()">
        <option value="" ${cur===''?'selected':''}>全部账号</option>
        ${ACCOUNTS.map(a=>`<option value="${esc(a.slug)}" ${a.slug===cur?'selected':''}>${esc(a.name)}</option>`).join('')}
      </select>
      <span class="small muted">默认全部账号；选具体账号只看该账号</span>
    </div></div>`;
}
function pageAcc(page){
  if(Object.prototype.hasOwnProperty.call(window,'pageAccount_'+page)) return window['pageAccount_'+page];
  return selectedAccount||'';
}
/** 状态保留：把每页筛选值存 localStorage，切页面回来恢复 */
function saveFilter(name, value){ try{ localStorage.setItem('ch-filter-'+name, value); }catch(e){} }
function getFilter(name, def){ try{ const v=localStorage.getItem('ch-filter-'+name); return v===null?def:v; }catch(e){return def} }

const $ = id => document.getElementById(id);
const esc = s => String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
// Encode a value for embedding in an inline JS handler argument inside a
// double-quoted HTML attribute. JSON.stringify emits a double-quoted JS literal;
// HTML-encode the quote so it survives attribute parsing (the HTML parser decodes
// &quot; back to the JS string delimiter). Escape < > & as JS unicode escapes so
// no raw markup or entity can break out of the handler.
const js = v => JSON.stringify(String(v??'')).replace(/</g,'\\u003c').replace(/>/g,'\\u003e').replace(/&/g,'\\u0026').replace(/"/g,'&quot;');
async function api(path, opts){
  try{
    const r = await fetch(API+path, opts);
    const body = await r.text();
    let data;
    try{ data = body ? JSON.parse(body) : {}; }
    catch(e){ throw new Error('响应不是 JSON（HTTP '+r.status+'）'); }
    if(!r.ok) throw new Error(data.error || data.message || ('HTTP '+r.status));
    return data;
  }catch(e){ toast('请求失败：'+e.message); return {error:e.message}; }
}
function toast(msg){ const t=$('toast'); t.textContent=msg; t.classList.add('show'); clearTimeout(t._t); t._t=setTimeout(()=>t.classList.remove('show'),2400); }
function post(path,data){ return api(path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data||{})}); }

function renderNav(){
  $('nav').innerHTML = PAGES.map(([k,t,ic])=>`<button class="${k===current?'active':''}" onclick="go('${k}')"><span class="ic">${ic}</span><span>${t}</span></button>`).join('');
  const p = PAGES.find(x=>x[0]===current);
  $('title').textContent = p[1]; $('subtitle').textContent = p[3];
}
function go(k){ current=k; renderNav(); refresh(); }

function refresh(){ renderNav(); loadAccounts().then(()=>renderTop()); const fn={dashboard:pageDashboard,platforms:pagePlatforms,courses:pageCourses,homework:pageHomework,tasks:pageTasks,proxies:pageProxies,schedules:pageSchedules,settings:pageSettings,activity:pageActivity,logs:pageLogs}[current]; fn&&fn(); api('/api/health').then(h=>{
  const el=$('health'); const ok=h&&h.ok; el.className='pill '+(ok?'ok':'err'); el.innerHTML=`<span class="dot"></span>${ok?'服务在线':'离线'}`;
}); }
function renderTop(){ const bar=document.querySelector('.top-actions'); if(!bar) return;
  let sel=bar.querySelector('#accSel');
  const opts=accountOptions(true);
  if(!sel){ sel=document.createElement('select'); sel.id='accSel'; sel.className='btn sm'; sel.onchange=e=>setAccount(e.target.value); bar.insertBefore(sel,bar.firstChild); }
  sel.innerHTML=opts; sel.value=selectedAccount;
}

/* ---------- 总览 ---------- */
let DASH_LI={};
/** 进度总览卡片：对齐桌面版 TaskProgressCard，展示任务/课程/视频进度。 */
let PROG_TIMER=null;
async function renderProgressCard(){
  const el=$('progCard'); if(!el) return;
  const d=await api('/api/tasks'); const items=d.items||[];
  const running=items.find(t=>t.running)||items.find(t=>t.status==='running')||items[0];
  if(!running){ el.innerHTML='<div class="card"><h3>进度总览</h3><div class="empty">开始刷课或做作业后，这里会实时显示当前视频、课程与任务进度。</div></div>'; return; }
  const kind=running.kind||running.type||'';
  const kindName=kind==='brush'?'刷课':kind==='homework'?'做作业':'任务';
  const bar=(label,pct,tone)=>`<div style="margin:8px 0"><div class="small muted">${esc(label)} ${Math.round(pct||0)}%</div><div class="bar" style="height:8px"><i style="width:${Math.max(0,Math.min(100,pct||0))}%;${tone?('background:'+tone):''}"></i></div></div>`;
  const videos=(running.totalCount>0)?`<div class="small muted">章节进度：${running.doneCount||0}/${running.totalCount||0}</div>`:'';
  // 同时显示所有活跃线程的视频进度：过滤已完成(pct>=100)与停滞(15s无更新)的
  const now=Date.now();
  const activeVideos=(running.videos||[]).filter(v=>(v.pct||0)<100 && (now-(v.ts||0))<20000);
  const vlist=activeVideos.length?
    `<div style="margin-top:10px;padding-top:10px;border-top:1px solid var(--stroke)">
      <div class="small muted" style="margin-bottom:6px">并发视频进度（${activeVideos.length} 路进行中）</div>
      ${activeVideos.slice().sort((a,b)=>b.pct-a.pct).map(v=>`
        <div style="margin:8px 0">
          <div class="small muted" style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${esc(v.name)}　${Math.round(v.pct||0)}% · ${v.played||0}s/${v.duration||0}s</div>
          <div class="bar" style="height:7px"><i style="width:${Math.max(0,Math.min(100,v.pct||0))}%"></i></div>
        </div>`).join('')}</div>`:
    ((running.status==='running'&&running.videoDuration>0)?`<div style="margin-top:10px;padding-top:10px;border-top:1px solid var(--stroke)">
      <div class="small muted">当前视频：${esc(running.videoName||'')}</div>
      ${bar('视频进度', running.videoPct, 'var(--hi)')}
      <div class="small muted">已刷 ${running.videoPlayed||0}s / 总时长 ${running.videoDuration||0}s</div></div>`:'');
  el.innerHTML=`<div class="card"><div class="row spread"><h3 style="margin:0">进度总览</h3>
    <span class="tag ${running.status==='running'?'hi':running.status==='done'?'ok':running.status==='failed'?'err':''}">${esc(kindName)} · ${esc(running.status)}</span></div>
    <div class="small muted" style="margin-top:6px">${esc(running.taskName||running.name||'')}　${esc(running.detail||'')}</div>
    ${bar('总进度', running.overallPct!=null?running.overallPct:running.progress)}
    ${bar('当前课程', running.coursePct, 'var(--ok)')}
    <div class="small muted">第 ${running.courseIndex||0}/${running.courseTotal||0} 门课</div>
    ${videos}${vlist}
    <div class="small muted" style="margin-top:6px">${esc(running.message||'')}</div></div>`;
}
async function pageDashboard(){
  await loadAccounts(); // 先加载账号，否则下拉只剩"全部账号"
  $('content').innerHTML=`<div class="dash-acc-wrap"><b>当前账号</b>
    <select id="dashAcc" class="global-acc" onchange="setAccount(this.value)">${accountOptions(true)}</select></div>
    <div class="grid g4" id="metrics"></div><div id="progCard" style="margin:16px 0"></div><div class="section" id="dash2"></div>`;
  const da=$('dashAcc'); if(da) da.value=selectedAccount;
  renderProgressCard();
  if(PROG_TIMER) clearInterval(PROG_TIMER);
  PROG_TIMER=setInterval(()=>{ if(current==='dashboard') renderProgressCard(); },2000);
  const [tq,px,ac,sc]=await Promise.all([api('/api/tasks'),api('/api/proxies'),api('/api/accounts'),api('/api/schedules')]);
  const accounts=ac.items||[];
  // 已登录账号数：任一平台 VALID 即算
  const loggedCount=accounts.filter(a=>a.zhs||a.icve||a.chaoxing).length;
  $('metrics').innerHTML=[
    ['已登录账号', loggedCount+'/'+accounts.length, '共 '+accounts.length+' 个档案'],
    ['队列任务', tq.stats?.running??0, '运行中 / 共 '+(tq.stats?.total??0)],
    ['可用代理', px.stats?.alive??0, '共 '+(px.stats?.total??0)+' 个节点'],
    ['计划任务', sc.items?.length??0, '定时规则'],
  ].map(([l,v,f])=>`<div class="card metric"><div class="label">${l}</div><div class="val">${esc(v)}</div><div class="foot">${esc(f)}</div></div>`).join('');
  $('dash2').innerHTML=`<div class="card"><h3>快速开始</h3><div class="desc">常用操作一步到位</div>
    <div class="row wrap" style="gap:8px"><button class="btn primary" onclick="go('platforms')">平台登录</button><button class="btn" onclick="go('courses')">课程</button><button class="btn" onclick="go('homework')">作业</button><button class="btn" onclick="go('tasks')">队列</button><button class="btn" onclick="go('schedules')">计划任务</button><button class="btn" onclick="go('settings')">设置</button></div></div>`;
}

/* ---------- 平台登录（所有账号卡片） ---------- */
let PLAT_STATUS=[];  // 验证结果缓存
let CX_NICKNAMES={}; // slug -> 学习通账号昵称
async function loadNicknames(){
  for(const a of ACCOUNTS){
    try{ const d=await api('/api/login/nickname?slug='+encodeURIComponent(a.slug)); CX_NICKNAMES[a.slug]=d.nickname||''; }catch(e){}
  }
}
async function pagePlatforms(){
  if(!document.getElementById('loginModal')){
    const d=document.createElement('div'); d.id='loginModal';
    d.style.cssText='display:none;position:fixed;inset:0;background:rgba(0,0,0,.5);z-index:100;place-items:center';
    d.innerHTML='<div class="card" style="width:440px"><h3 id="lmTitle">登录</h3><div id="lmBody"></div><div class="row" style="justify-content:flex-end;margin-top:12px"><button class="btn" onclick="closeLogin()">关闭</button></div></div>';
    document.body.appendChild(d);
  }
  $('content').innerHTML=`<div class="card" style="margin-bottom:16px"><div class="row wrap" style="gap:10px">
    <h3 style="margin:0">平台登录</h3><span class="spacer"></span>
    <button class="btn sm" id="verifyBtn" onclick="verifyAllAccounts()">验证所有账号状态</button>
    <button class="btn sm" onclick="newAccountPrompt()">+ 新建账号</button>
    </div>
    <div class="desc" style="margin-top:6px">每个账号独立保存三个平台的登录态。系统每 3 分钟自动扫描真实登录态；卡片显示有效/已失效/未登录，点平台「登录」进行扫码或导入。</div></div>
    <div id="platCards" class="grid g2"></div>`;
  await loadAccounts();
  await loadNicknames();
  renderPlatCards();
}
const STATE_LABEL={VALID:'有效',EXPIRED:'已失效',NONE:'未登录',ERROR:'错误'};
// 统一判定：verify 接口给 VALID/EXPIRED/NONE/ERROR 字符串；accounts 只给 bool（文件存在）。
// 关键是白名单判定——不能让 "NONE"（真值）或 true 混成一个空 class 的黑色徽标。
function normState(v){
  if(v==='VALID'||v==='EXPIRED'||v==='NONE'||v==='ERROR') return v;
  if(v===true||v===1||v==='1'||v==='true') return 'FILE';
  return 'NONE';
}
function stateBadge(v, verified){
  const st=normState(v);
  // 真实三态字符串（VALID/EXPIRED/NONE/ERROR）优先，无论是否点过验证
  if(st==='VALID') return '<span class="tag ok">有效</span>';
  if(st==='EXPIRED') return '<span class="tag err">已失效</span>';
  if(st==='ERROR') return '<span class="tag err">错误</span>';
  if(st==='NONE') return '<span class="tag warn">未登录</span>';
  // 仅文件态 bool（旧数据）：已登录绿、否则黄
  if(st==='FILE') return '<span class="tag ok">已登录</span>';
  return '<span class="tag warn">未登录</span>';
}
async function renderPlatCards(){
  // 有验证缓存时按 slug 逐账号取三态；没验证过的账号回退到 /api/accounts 的文件态。
  const statusMap={};
  if(PLAT_STATUS.length) for(const r of PLAT_STATUS) statusMap[r.slug]=r;
  const cards=ACCOUNTS.map(a=>{
    const st=statusMap[a.slug];
    const verified=!!st;
    const source=verified?st:a;
    const row=(key,n)=>{
      const nick=(key==='chaoxing' && CX_NICKNAMES[a.slug])?` <span class="small muted">(${esc(CX_NICKNAMES[a.slug])})</span>`:'';
      return `<div class="row spread" style="padding:8px 0;border-bottom:1px solid var(--stroke)">
      <span>${n}${nick}</span><div class="row" style="gap:8px">${stateBadge(source[key],verified)}
      <button class="btn sm" onclick="openLogin(${js(key)},${js(n)},${js(a.slug)})">登录</button></div></div>`;
    };
    return `<div class="card"><div class="row spread">
      <div><h3 style="margin:0;display:inline">${esc(a.name)}</h3>
        <span class="small muted"> ${esc(a.slug)}</span></div>
      <div class="row" style="gap:6px">
        ${a.current?'<span class="tag hi">当前</span>':`<button class="btn sm" onclick="switchAccount(${js(a.slug)})">切换</button>`}
        <button class="btn sm" onclick="refreshAccount(${js(a.slug)})" title="刷新该账号三平台状态">刷新</button>
        <button class="btn sm danger" onclick="deleteAccount(${js(a.slug)})" title="删除账号">删</button>
      </div></div>
      ${row('zhs','智慧树')}${row('icve','智慧职教')}${row('chaoxing','学习通')}</div>`;
  }).join('');
  $('platCards').innerHTML=cards||'<div class="card"><div class="empty">暂无账号，请先到「管理账号」新建</div></div>';
}
function refreshAccount(slug){
  // 只探测该账号：后端按 account 过滤，避免把其他账号缓存一并覆盖。
  api('/api/accounts/verify?account='+encodeURIComponent(slug)).then(d=>{
    const items=d.items||[];
    PLAT_STATUS=PLAT_STATUS.filter(r=>r.slug!==slug).concat(items);
    loadAccounts().then(renderPlatCards);
    toast('已刷新 '+slug+' 的状态');
  });
}
async function switchAccount(slug){
  await post('/api/accounts/switch',{slug});
  selectedAccount=slug; localStorage.setItem('ch-account',slug);
  toast('已切换到 '+slug); refresh();
}
async function deleteAccount(slug){
  if(!confirm('删除账号 '+slug+'？它的登录态和配置会一起删除。')) return;
  await post('/api/accounts/delete',{slug});
  selectedAccount=''; localStorage.removeItem('ch-account');
  toast('已删除'); refresh();
}
async function newAccountPrompt(){
  const name=prompt('新档案名称');
  if(!name||!name.trim()) return;
  const d=await post('/api/accounts/create',{name:name.trim()});
  toast(d.slug?'已创建：'+d.slug:'创建失败'); refresh();
}
async function verifyAllAccounts(){
  const btn=$('verifyBtn'); if(btn){btn.disabled=true;btn.textContent='验证中…';}
  const d=await api('/api/accounts/verify');
  PLAT_STATUS=d.items||[];
  if(btn){btn.disabled=false;btn.textContent='验证所有账号状态';}
  await loadAccounts();
  if(current==='platforms') renderPlatCards();
  toast('验证完成');
}
function closeLogin(){ const m=$('loginModal'); if(m) m.style.display='none'; if(window._qrTimer){clearInterval(window._qrTimer);window._qrTimer=null;} }
function openLogin(plat,name,slugArg){
  const m=$('loginModal'); m.style.display='grid';
  $('lmTitle').textContent='登录 '+name;
  const slug=slugArg||selectedAccount||'default';
  let body='';
  if(plat==='zhs'||plat==='icve'){
    if(plat==='icve') body=`<p class="small muted">智慧职教需从浏览器 F12 控制台执行 <code>localStorage.getItem('token')</code> 取得 token，粘贴到下方。</p>
      <textarea id="icveTok" placeholder="粘贴 sso token"></textarea>
      <button class="btn primary" style="margin-top:10px" onclick="doIcveToken()">保存 token</button>`;
    else body=`<p class="small muted">用智慧树 APP 扫一扫下方二维码</p><div style="text-align:center"><img id="lmQr" style="width:220px;height:220px"></div><p id="lmMsg" class="small muted">正在生成二维码…</p>`;
  } else {
    // 学习通：两种登录 tab
    body=`<div class="row" style="gap:8px;margin-bottom:10px"><button class="btn sm primary" id="tabQr" onclick="cxTab('qr')">二维码</button><button class="btn sm" id="tabPwd" onclick="cxTab('pwd')">账号密码</button></div>
      <div id="cxQrBox"><p class="small muted">用学习通 APP 扫一扫下方二维码</p><div style="text-align:center"><img id="lmQr" style="width:220px;height:220px"></div><p id="lmMsg" class="small muted">正在生成二维码…</p></div>
      <div id="cxPwdBox" style="display:none"><input id="cxUser" placeholder="账号" style="width:100%;margin-bottom:8px"><input id="cxPass" type="password" placeholder="密码" style="width:100%;margin-bottom:8px"><button class="btn primary" onclick="doCxPwd()">登录</button></div>`;
  }
  $('lmBody').innerHTML=body;
  window._loginPlat=plat; window._loginSlug=slug;
  // 智慧树与学习通进入登录框即自动获取二维码，无需手动点击
  if(plat==='zhs') startQr('zhs');
  else if(plat==='chaoxing') startQr('chaoxing');
}
function cxTab(t){
  $('cxQrBox').style.display=t==='qr'?'':'none'; $('cxPwdBox').style.display=t==='pwd'?'':'none';
  $('tabQr').className='btn sm '+(t==='qr'?'primary':''); $('tabPwd').className='btn sm '+(t==='pwd'?'primary':'');
  // 切回二维码且还没出码时自动获取
  if(t==='qr'){ const img=$('lmQr'); if(img && !img.src) startQr('chaoxing'); }
}
async function startQr(plat){
  const d=await post('/api/qrlogin/start',{slug:window._loginSlug,platform:plat});
  if(!d.id){ toast('二维码生成失败'); return; }
  if(d.qr) $('lmQr').src='data:image/png;base64,'+d.qr;
  if(window._qrTimer) clearInterval(window._qrTimer);
  window._qrTimer=setInterval(async()=>{
    const st=await api('/api/login/poll?platform='+plat+'&id='+d.id);
    $('lmMsg').textContent=st.message||st.state;
    if(st.qr && !$('lmQr').src) $('lmQr').src='data:image/png;base64,'+st.qr;
    if(st.state==='success'){ clearInterval(window._qrTimer); toast('登录成功'+(st.nickname?'：'+st.nickname:'')); PLAT_STATUS=[]; loadNicknames(); setTimeout(()=>{closeLogin();refresh();},800); }
    else if(st.state==='failed'||st.state==='expired'){ clearInterval(window._qrTimer); toast(st.message); }
  },1200);
}
function startCxQr(){ startQr('chaoxing'); }
async function doCxPwd(){
  const d=await post('/api/login/password',{slug:window._loginSlug,username:$('cxUser').value,password:$('cxPass').value});
  toast(d.message||''); if(d.ok){ if(d.nickname) toast('登录成功：'+d.nickname); loadNicknames(); closeLogin(); refresh(); }
}
async function doIcveToken(){
  const d=await post('/api/login/icve/token',{slug:window._loginSlug,token:$('icveTok').value});
  toast(d.ok?'已保存':'失败：'+d.message); if(d.ok){ closeLogin(); refresh(); }
}

/* ---------- 课程 ---------- */
async function pageCourses(){
  $('content').innerHTML=accountPicker('courses','renderCourseBody')+'<div id="cBody"></div>';
  renderCourseBody();
}
function renderCourseBody(){
  const plat=getFilter('cPlat','all'), deep=getFilter('cDeep','1'), undone=getFilter('cUndone','0');
  $('cBody').innerHTML=`<div class="card"><div class="toolbar">
    <select id="cPlat" onchange="saveFilter('cPlat',this.value)"><option value="all">全部课程</option>${PLATS.map(([v,n])=>`<option value="${v}" ${v===plat?'selected':''}>${n}</option>`).join('')}</select>
    <label class="small muted"><input type="checkbox" id="cDeep" ${deep==='1'?'checked':''} onchange="saveFilter('cDeep',this.checked?'1':'0')"> 含章节进度</label>
    <label class="small muted"><input type="checkbox" id="cUndone" ${undone==='1'?'checked':''} onchange="saveFilter('cUndone',this.checked?'1':'0');renderCoursesLocal()"> 只看未完成</label>
    <button class="btn primary" id="cRescanBtn" onclick="loadCourses(false)" title="重新扫描并保存到服务端">重新扫描</button>
    <button class="btn primary" id="cLoadBtn" onclick="loadCourses(true)">读缓存</button>
    <span class="spacer"></span><span class="small muted" id="cCount"></span>
  </div><div class="desc small muted" style="margin-bottom:8px">扫描结果保存在服务端，刷新不丢；筛选仅在本地进行，不改动缓存。</div>
  <div id="cList"><div class="empty">正在读取已保存的课程…</div></div>
  <div class="row" style="margin-top:10px"><button class="btn primary" onclick="queueBrushSelected()">刷课选中项</button><span class="small muted" id="cSelCount"></span></div></div>`;
  // 进入页面先读服务端缓存（秒回），不触发重新扫描
  loadCourses(true);
}
let COURSE_ROWS=[];
async function loadCourses(cached){
  const btn=cached?$('cLoadBtn'):$('cRescanBtn');
  if(btn){btn.disabled=true;}
  if(!cached) $('cList').innerHTML='<div class="empty">扫描中…（可能较慢，结果将保存到服务端）</div>';
  const plat=$('cPlat')?$('cPlat').value:getFilter('cPlat','all');
  const deep=$('cDeep')?$('cDeep').checked?1:0:(getFilter('cDeep','1')==='1'?1:0);
  const acc=pageAcc('courses');
  let url=`/api/courses?platform=${plat}&deep=${deep}`+(cached?'&cached=1':'');
  if(acc) url+=`&account=${encodeURIComponent(acc)}`;
  const d=await api(url);
  if(btn){btn.disabled=false;}
  if(d.error){ $('cList').innerHTML=`<div class="empty">加载失败：${esc(d.message||d.error)}</div>`; return; }
  COURSE_ROWS=d.courses||[];
  renderCoursesLocal();
}
function courseRowHtml(r){
  return `<tr><td><input type="checkbox" class="cchk" value="${esc((r.account||'')+'|'+r.platform+'|'+r.key)}" data-name="${esc(r.name)}" data-acc="${esc(r.account||'')}" onchange="updateSelCount()"></td>
    <td>${esc(r.name)}</td><td><span class="tag">${esc(r.platform_name||platLabel(r.platform))}</span></td>
    <td><div class="row"><div class="bar" style="flex:1"><i style="width:${Math.round(r.pct||0)}%"></i></div><span class="small muted">${r.done}/${r.total}</span></div></td>
    <td><span class="tag ${r.status&&r.status.includes('已完成')?'ok':''}">${esc(r.status)}</span></td></tr>`;
}
function renderCoursesLocal(){
  const undone=$('cUndone').checked;
  const plat=$('cPlat').value;
  let rows=COURSE_ROWS.filter(r=>plat==='all'||r.platform===plat);
  // 只看未完成：只保留有任务(total>0)且未刷完(done<total)的；无视频任务(total=0)不显示
  if(undone) rows=rows.filter(r=>r.total>0 && r.done<r.total);
  $('cCount').textContent=`共 ${rows.length} / ${COURSE_ROWS.length} 门`;
  if(!rows.length){ $('cList').innerHTML='<div class="empty">没有课程（可点「重新扫描」）</div>'; $('cSelCount').textContent=''; return; }
  const multiAcc=rows.some(r=>r.account);
  const table=(list)=>`<table><thead><tr><th style="width:32px"><input type="checkbox" onchange="this.closest('table').querySelectorAll('.cchk').forEach(c=>c.checked=this.checked);updateSelCount()"></th><th>课程</th><th>平台</th><th style="width:180px">进度</th><th>状态</th></tr></thead><tbody>${list.map(courseRowHtml).join('')}</tbody></table>`;
  if(!multiAcc){ $('cList').innerHTML=table(rows); updateSelCount(); return; }
  const groups={}; rows.forEach(r=>{ (groups[r.account||'']=groups[r.account||'']||[]).push(r); });
  $('cList').innerHTML=Object.entries(groups).map(([acc,items],i)=>{
    const label=items[0].accountName||acc||'当前账号';
    return `<div style="margin-bottom:14px;border:1px solid var(--stroke);border-radius:10px;overflow:hidden">
      <div class="row spread" style="padding:12px;cursor:pointer;background:var(--surface)" onclick="toggleAccGroup('accgrp${i}')"><b>${esc(label)} (${items.length} 门)</b><span class="small muted">▼ 点击展开</span></div>
      <div id="accgrp${i}" style="display:none;padding:8px">${table(items)}</div></div>`;
  }).join('');
  updateSelCount();
}
function toggleAccGroup(id){ const e=document.getElementById(id); if(e) e.style.display=e.style.display==='none'?'':'none'; }
function updateSelCount(){
  const n=document.querySelectorAll('.cchk:checked').length;
  const el=$('cSelCount'); if(el) el.textContent=n?`已选 ${n} 门`:'';
}
async function queueBrushSelected(){
  const picked=[...document.querySelectorAll('.cchk:checked')];
  if(!picked.length){ toast('请先勾选课程'); return; }
  // 按账号+平台分组提交，每组一个任务
  const groups={};
  picked.forEach(c=>{ const [acc,plat,key]=c.value.split('|'); const g=groups[acc||'_']=groups[acc||'_']||{}; (g[plat||'all']=g[plat||'all']||[]).push({key,name:c.dataset.name}); });
  let taskId='';
  for(const [acc,plats] of Object.entries(groups)) for(const [plat,items] of Object.entries(plats)){
    const d=await post('/api/tasks/submit',{action:'brush',name:`刷课 ${plat} ${items.length} 门`,platform:plat,keys:items.map(i=>i.key),account:acc==='_'?'':acc});
    if(d.task_id) taskId=d.task_id;
  }
  toast(taskId?'已加入队列：'+taskId:'提交失败'); go('tasks');
}

/* ---------- 作业 ---------- */
let HW_ROWS=[];
let HW_SELECTED=new Set(); // 选中的作业 key（重绘后仍保留勾选状态）
async function pageHomework(){
  $('content').innerHTML=accountPicker('homework','renderHomeworkBody')+'<div id="hBody"></div>';
  renderHomeworkBody();
}
function renderHomeworkBody(){
  let plat=getFilter('hPlat',''); if(plat==='all') plat='';
  const undone=getFilter('hUndone','1'), course=getFilter('hCourse','');
  $('hBody').innerHTML=`<div class="card"><div class="toolbar">
    <select id="hPlat" onchange="saveFilter('hPlat',this.value);renderHomework()">${platOptions(plat)}</select>
    <select id="hCourse" onchange="saveFilter('hCourse',this.value);renderHomework()"><option value="">全部课程</option></select>
    <label class="small muted"><input type="checkbox" id="hUndone" ${undone==='1'?'checked':''} onchange="saveFilter('hUndone',this.checked?'1':'0');renderHomework()"> 只看未完成</label>
    <button class="btn primary" id="hScanBtn" onclick="loadHomework(false)" title="重新扫描并保存到服务端">重新扫描</button>
    <button class="btn primary" id="hCacheBtn" onclick="loadHomework(true)">读缓存</button>
    <span class="spacer"></span><span class="small muted" id="hCount"></span>
  </div><div class="desc small muted" style="margin-bottom:8px">扫描结果保存在服务端，刷新不丢；筛选仅在本地进行，不改动缓存。</div>
  <div id="hList"><div class="empty">正在读取已保存的作业…</div></div>
  <div class="row" style="margin-top:10px"><button class="btn primary" onclick="doHomework()">做选中的作业</button><span class="small muted" id="hSelCount"></span></div></div>`;
  loadHomework(true); // 进页面先读缓存，秒回
}
async function loadHomework(cached){
  const btn=cached?$('hCacheBtn'):$('hScanBtn');
  if(btn){btn.disabled=true;}
  if(!cached) $('hList').innerHTML='<div class="empty">扫描中…（可能较慢，结果将保存到服务端）</div>';
  const acc=pageAcc('homework');
  let url='/api/homework?platform=all'+(cached?'&cached=1':'');
  if(acc) url+=`&account=${encodeURIComponent(acc)}`;
  const d=await api(url);
  if(btn){btn.disabled=false;}
  HW_ROWS=d.items||[];
  const courses=[...new Set(HW_ROWS.map(r=>r.course))];
  const hc=$('hCourse'); const prev=hc.value||getFilter('hCourse','');
  hc.innerHTML='<option value="">全部课程</option>'+courses.map(c=>`<option value="${esc(c)}">${esc(c)}</option>`).join('');
  if(courses.includes(prev)) hc.value=prev; saveFilter('hCourse',hc.value);
  renderHomework();
}
function renderHomework(){
  const plat=$('hPlat').value, course=$('hCourse').value;
  let rows=HW_ROWS.filter(r=>(!plat||plat==='all'||r.platform===plat) && (!course || r.course===course));
  if($('hUndone').checked) rows=rows.filter(r=>!(r.state&&(r.state.includes('已完成')||r.state.includes('已提交'))));
  $('hCount').textContent=`共 ${rows.length} 项 / ${HW_ROWS.length} 项`;
  const sel=$('hSelCount'); if(sel){ sel.textContent=HW_SELECTED.size?`已选 ${HW_SELECTED.size} 项`:''; }
  if(!rows.length){ $('hList').innerHTML='<div class="empty">没有作业</div>'; return; }
  const multiAcc=rows.some(r=>r.account);
  const byAcc={}; rows.forEach(r=>{ (byAcc[r.account||'']=byAcc[r.account||'']||[]).push(r); });
  $('hList').innerHTML=Object.entries(byAcc).map(([acc,accRows],ai)=>{
    const accLabel=accRows[0].accountName||acc||'当前账号';
    const cg={}; accRows.forEach(r=>{ (cg[r.course]=cg[r.course]||[]).push(r); });
    const inner=Object.entries(cg).map(([courseName,items])=>{
      const cls='hck-'+String(acc).replace(/[^\w]/g,'_')+'-'+String(courseName).replace(/[^\w]/g,'_');
      const allChecked=items.length>0 && items.every(r=>HW_SELECTED.has(r.key));
      return `<div style="margin-bottom:18px"><div class="row spread" style="padding:8px 0;border-bottom:2px solid var(--stroke)"><b>${esc(courseName)}</b><span class="small muted">${items.length} 项作业</span></div>
      <table><thead><tr><th style="width:32px"><input type="checkbox" class="grp-${esc(cls)}" ${allChecked?'checked':''} onchange="toggleHwGroup('${esc(cls)}',this.checked)"></th><th>作业</th><th>平台</th><th>状态</th></tr></thead><tbody>
      ${items.map(r=>`<tr class="hw-row" style="cursor:pointer" onclick="toggleHw(this)"><td><input type="checkbox" class="hck ${esc(cls)}" value="${esc(r.key)}" data-acc="${esc(r.account||'')}" ${HW_SELECTED.has(r.key)?'checked':''} onclick="event.stopPropagation()" onchange="setHw(this.value,this.checked)"></td><td>${esc(r.name)}</td><td><span class="tag">${esc(r.platform_name||platLabel(r.platform))}</span></td><td><span class="tag ${r.state&&r.state.includes('未')?'warn':'ok'}">${esc(r.state)}</span></td></tr>`).join('')}
      </tbody></table></div>`;
    }).join('');
    return multiAcc?`<div style="margin-bottom:18px;border:1px solid var(--stroke);border-radius:10px;overflow:hidden"><div class="row spread" style="padding:12px;cursor:pointer;background:var(--surface)" onclick="toggleAccGroup('hwacc${ai}')"><b>${esc(accLabel)} (${accRows.length} 项)</b><span class="small muted">▼ 点击展开</span></div><div id="hwacc${ai}" style="display:none;padding:8px">${inner}</div></div>`:inner;
  }).join('');
}
function setHw(key, checked){ if(checked) HW_SELECTED.add(key); else HW_SELECTED.delete(key); renderHomework(); }
function toggleHw(tr){ const c=tr.querySelector('.hck'); if(c) setHw(c.value,!HW_SELECTED.has(c.value)); }
function toggleHwGroup(cls, checked){
  document.querySelectorAll('.'+cls+'.hck').forEach(c=>{ if(checked) HW_SELECTED.add(c.value); else HW_SELECTED.delete(c.value); });
  renderHomework();
}
async function doHomework(){
  const keys=[...HW_SELECTED];
  if(!keys.length){ toast('请先勾选作业'); return; }
  // 按账号分组提交
  const byAcc={}; keys.forEach(k=>{ const el=[...document.querySelectorAll('.hck')].find(c=>c.value===k); const a=el?.dataset.acc||pageAcc('homework'); (byAcc[a]=byAcc[a]||[]).push(k); });
  let n=0;
  for(const [acc,ks] of Object.entries(byAcc)){
    const d=await post('/api/tasks/submit',{action:'doHomework',name:'做作业 '+ks.length+' 项',keys:ks,account:acc});
    if(d.task_id) n++;
  }
  if(n) HW_SELECTED.clear();
  toast(n?'已加入队列':'提交失败'); go('tasks');
}

/* ---------- 队列池 ---------- */
async function pageTasks(){
  $('content').innerHTML=`<div class="card"><div class="toolbar"><h3>任务队列</h3><span class="spacer"></span><span class="small muted" id="tStats"></span><button class="btn sm" onclick="refresh()">↻</button></div><div id="tList"></div></div>`;
  const d=await api('/api/tasks'); const rows=d.items||[]; const s=d.stats||{};
  $('tStats').textContent=`并发 ${d.concurrency} · 运行 ${s.running} · 排队 ${s.queued} · 完成 ${s.done} · 失败 ${s.failed}`;
  if(!rows.length){ $('tList').innerHTML='<div class="empty">暂无任务，去课程或作业页提交</div>'; return; }
  $('tList').innerHTML=`<table><thead><tr><th>任务</th><th>类型</th><th>账号</th><th>进度</th><th>状态</th><th></th></tr></thead><tbody>
  ${rows.map(t=>`<tr><td>${esc(t.name)}</td><td><span class="tag">${esc(t.type)}</span></td><td class="muted">${esc(t.account||'当前')}</td>
   <td><div class="row"><div class="bar" style="flex:1"><i style="width:${t.progress||0}%"></i></div><span class="small muted">${t.progress||0}%</span></div></td>
   <td><span class="tag ${t.status==='done'?'ok':t.status==='failed'?'err':t.status==='running'?'hi':''}">${esc(t.status)}</span><div class="small muted">${esc(t.message||'')}</div></td>
   <td>${['queued','running'].includes(t.status)?`<button class="btn sm danger" onclick="cancelTask('${t.id}')">取消</button>`:''}</td></tr>`).join('')}</tbody></table>`;
}
async function cancelTask(id){ await post('/api/tasks/cancel',{id}); toast('已取消'); refresh(); }

/* ---------- 代理池 ---------- */
async function pageProxies(){
  $('content').innerHTML=`<div class="grid g2">
   <div class="card"><h3>添加代理</h3><div class="desc">支持多行批量粘贴（host:port）</div>
    <textarea id="pxText" placeholder="127.0.0.1:8080&#10;1.2.3.4:3128"></textarea>
    <div class="row wrap" style="margin-top:10px;gap:8px"><button class="btn primary" onclick="addProxies()">添加</button><button class="btn" onclick="checkProxies()">健康检查</button></div>
    <div class="row" style="margin-top:14px;gap:8px"><span class="small muted">策略</span><select id="pxStrategy" onchange="setStrategy()"><option>round-robin</option><option>random</option><option>least-used</option></select></div>
   </div>
   <div class="card"><h3>节点列表</h3><div class="desc" id="pxStats"></div><div id="pxList" style="max-height:360px;overflow:auto"></div></div></div>`;
  const d=await api('/api/proxies'); $('pxStats').textContent=`共 ${d.stats?.total??0} 个，可用 ${d.stats?.alive??0} 个`;
  if(d.stats) $('pxStrategy').value=d.stats.strategy;
  renderProxies(d.items||[]);
}
function renderProxies(rows){
  if(!rows.length){ $('pxList').innerHTML='<div class="empty">还没有代理节点</div>'; return; }
  $('pxList').innerHTML=`<table><thead><tr><th>地址</th><th>状态</th><th>延迟</th><th>用量</th><th></th></tr></thead><tbody>
  ${rows.map(p=>`<tr><td>${esc(p.address)}</td><td><span class="tag ${p.alive?'ok':'err'}">${p.alive?'可用':'失效'}</span></td><td class="muted">${p.latency_ms>=0?p.latency_ms+'ms':'—'}</td><td class="muted">${p.use_count}</td><td><button class="btn sm danger" onclick="removeProxy(${js(p.address)})">删</button></td></tr>`).join('')}</tbody></table>`;
}
async function addProxies(){ const text=$('pxText').value; const d=await post('/api/proxies/import',{text}); toast(`新增 ${d.added} 个`); refresh(); }
async function checkProxies(){ toast('检查中…'); const d=await post('/api/proxies/check',{timeout_ms:2000}); renderProxies(d.items||[]); toast('检查完成'); }
async function removeProxy(addr){ await post('/api/proxies/remove',{address:addr}); refresh(); }
async function setStrategy(){ await post('/api/proxies/strategy',{strategy:$('pxStrategy').value}); toast('策略已更新'); }

/* ---------- 多账号 ---------- */
let qrSession=null, qrTimer=null;
/* ---------- 计划任务 ---------- */
async function pageSchedules(){
  $('content').innerHTML=`<div class="grid g2">
   <div class="card"><h3>新建计划</h3><div class="desc">daily 每天 HH:mm；weekly 如 MON@09:00；interval 每 N 分钟</div>
    <div class="section"><label class="small muted">名称</label><br><input id="sName" style="width:100%" placeholder="每天早九刷课"></div>
    <div class="row"><div style="flex:1"><label class="small muted">类型</label><br><select id="sType" onchange="schedTypeChange()"><option>daily</option><option>weekly</option><option>interval</option></select></div>
    <div style="flex:1"><label class="small muted">表达式</label><br><input id="sExpr" placeholder="0 9 * * *"></div></div>
    <div class="section"><label class="small muted">动作</label><br><select id="sAction" style="width:100%"><option value="brush">刷课</option><option value="doHomework">做作业</option></select></div>
    <div class="section"><label class="small muted">平台 / 账号 / 课程</label><br>
       <select id="sPlat" onchange="loadSchedCourses()" style="width:100%;margin-bottom:6px">${PLATS.map(([v,n])=>`<option value="${v}">${n}</option>`).join('')}</select>
       <select id="sAcc" style="width:100%;margin-bottom:6px">${accountOptions(true)}</select>
       <select id="sCourse" style="width:100%"><option value="">全部课程</option></select>
     </div>
    <button class="btn primary" onclick="createSchedule()">添加计划</button>
   </div>
   <div class="card"><h3>计划列表</h3><div class="desc">触发后自动投递到队列池</div><div id="sList"></div></div></div>`;
  const d=await api('/api/schedules'); const rows=d.items||[];
  if(!rows.length){ $('sList').innerHTML='<div class="empty">暂无计划任务</div>'; return; }
  $('sList').innerHTML=rows.map(s=>`<div class="row spread" style="padding:10px 0;border-bottom:1px solid var(--stroke)">
    <div><b>${esc(s.name)}</b><div class="small muted">${esc(s.type)} · ${esc(s.expr)} · ${esc(s.action)} · 已运行 ${s.run_count} 次</div></div>
    <div class="row"><span class="tag ${s.enabled?'ok':''}">${s.enabled?'启用':'停用'}</span>
    <button class="btn sm" onclick="toggleSchedule('${s.id}',${!s.enabled})">${s.enabled?'停用':'启用'}</button>
    <button class="btn sm danger" onclick="removeSchedule('${s.id}')">删</button></div></div>`).join('');
}
async function loadSchedCourses(){
  const sel=$('sCourse'); if(!sel) return; sel.innerHTML='<option value="">全部课程</option>';
  const acc=$('sAcc')?.value||'';
  let url='/api/courses?platform='+$('sPlat').value+'&deep=0';
  if(acc) url+='&account='+encodeURIComponent(acc);
  const d=await api(url);
  (d.courses||[]).forEach(c=>{ const o=document.createElement('option'); o.value=c.key; o.textContent=c.name; sel.appendChild(o); });
}
function schedTypeChange(){ const ph={daily:'09:00',weekly:'MON@09:00',interval:'60'}; $('sExpr').placeholder=ph[$('sType').value]; }
async function createSchedule(){ const sel=$('sCourse'), courseKey=sel?.value||'', courseName=(courseKey && sel.selectedOptions[0]?.text!=='全部课程')?(sel.selectedOptions[0]?.text||''):''; const d=await post('/api/schedules/create',{name:$('sName').value,type:$('sType').value,expr:$('sExpr').value,action:$('sAction').value,payload:{platform:$('sPlat').value,account:$('sAcc').value,courseKey,courseName}}); toast(d.id?'已添加':'失败'); refresh(); }
async function removeSchedule(id){ await post('/api/schedules/remove',{id}); refresh(); }
async function toggleSchedule(id,enabled){ await post('/api/schedules/toggle',{id,enabled}); refresh(); }

/* ---------- 设置 ---------- */
async function pageSettings(){
  $('content').innerHTML=`<div class="card" style="margin-bottom:16px"><div class="row wrap" style="gap:10px">
    <h3 style="margin:0">设置（全局）</h3><span class="spacer"></span>
    <button class="btn primary" onclick="saveConfig()">保存设置</button></div>
    <div class="desc" style="margin-top:6px">全局配置，对所有账号生效；刷课时自动匹配对应平台的线程数与倍速。🔒 项为平台锁定（防风控），不可修改；⚠ 项不建议修改，改动前会二次确认。</div></div>
    <div id="cfgBody"><div class="empty">加载配置中…</div></div>`;
  loadConfig();
}
const CFG_PLATFORMS={zhs:'智慧树',icve:'智慧职教',chaoxing:'学习通',global:'通用',homework:'作业',bank:'题库'};
// 锁定项：倍速由平台策略强制 1.0（防风控），不允许在界面修改
const CFG_LOCKED={
  'chaoxing_speed':'学习通倍速已锁定为 1.0（平台策略防风控），不能修改。',
  'icve_speed':'智慧职教倍速已锁定为 1.0（平台策略防风控），不能修改。'
};
// 不建议修改项：改前弹窗确认
const CFG_RISK={
  'zhs_jobs':'智慧树不建议修改线程数（易被限流），确定要改吗？'
};
function cfgLockedTip(key){ toast(CFG_LOCKED[key]); }
async function loadConfig(){
  const d=await api('/api/config');
  if(d.error){ $('cfgBody').innerHTML='<div class="empty">加载失败：'+esc(d.error)+'</div>'; return; }
  const items=d.items||[];
  const groups={};
  items.forEach(it=>{ (groups[it.platform||it.section]=groups[it.platform||it.section]||[]).push(it); });
  const order=['zhs','icve','chaoxing','global','homework','bank'];
  $('cfgBody').innerHTML=order.filter(k=>groups[k]).map(k=>`<div class="card" style="margin-bottom:12px"><h3>${esc(CFG_PLATFORMS[k]||k)}</h3>
    <div class="grid g2">${groups[k].map(it=>{
      const id='cfg_'+it.section+'_'+it.key;
      const locked=!!CFG_LOCKED[it.key];
      const mark=locked?` <span style="color:var(--err)">🔒已锁定</span>`:(CFG_RISK[it.key]?` <span style="color:var(--warn)">⚠不建议改</span>`:'');
      const dis=locked?'disabled style="pointer-events:none"':'';
      let input;
      if(it.type==='bool') input=`<select id="${id}" data-sec="${esc(it.section)}" data-key="${esc(it.key)}" data-type="bool" ${dis}><option value="true" ${String(it.value).toLowerCase()==='true'?'selected':''}>启用</option><option value="false" ${String(it.value).toLowerCase()!=='true'?'selected':''}>关闭</option></select>`;
      else if(it.type==='int'||it.type==='double') input=`<input id="${id}" type="number" step="${it.type==='double'?'0.1':'1'}" value="${esc(it.value)}" data-sec="${esc(it.section)}" data-key="${esc(it.key)}" data-type="${it.type}" data-orig="${esc(it.value)}" data-locked="${locked}" ${dis}>`;
      else input=`<input id="${id}" type="text" value="${esc(it.value)}" data-sec="${esc(it.section)}" data-key="${esc(it.key)}" data-type="str" data-orig="${esc(it.value)}" data-locked="${locked}" ${dis}>`;
      return `<label class="small" style="display:block;margin:8px 0;${locked?'cursor:not-allowed':''}" onclick="${locked?'cfgLockedTip(\''+it.key+'\')':''}">${esc(it.label)}${mark}<div class="muted" style="font-size:11px">${esc(it.key)}</div>${input}</label>`;
    }).join('')}</div></div>`).join('');
}
async function saveConfig(){
  const nodes=[...document.querySelectorAll('#cfgBody [data-sec]')].filter(n=>n.dataset.locked!=='true');
  // 不建议项改动时二次确认
  for(const n of nodes){
    const risk=CFG_RISK[n.dataset.key];
    if(risk && n.value.trim()!==String(n.dataset.orig||'').trim()){
      if(!confirm(risk+'\n当前：'+(n.dataset.orig||'')+' → 修改为：'+n.value)){ return; }
    }
  }
  const items=nodes.map(n=>({section:n.dataset.sec,key:n.dataset.key,value:n.value.trim()}));
  const d=await post('/api/config/save',{items});
  toast(d.ok?('已保存 '+d.count+' 项全局配置'):('失败：'+(d.message||'')));
  if(d.ok) loadConfig();
}

/* ---------- 任务动态 ---------- */
let ACT_ACC='', ACT_TAG='', ACT_PLAT='';
const TAG_META={'task-start':'任务开始','filter':'筛选','course-start':'课程开始','chapter':'章节','course-done':'课程完成','task-end':'任务结束','homework':'作业','login':'登录'};
async function pageActivity(){
  $('content').innerHTML=`<div class="card"><div class="toolbar"><h3 style="margin:0">任务动态</h3><span class="spacer"></span>
    <select id="actAcc" onchange="ACT_ACC=this.value;renderActivity()"><option value="">全部账号</option></select>
    <select id="actPlat" onchange="ACT_PLAT=this.value;renderActivity()"><option value="">全部平台</option>${PLATS.map(([v,n])=>`<option value="${v}">${n}</option>`).join('')}</select>
    <select id="actTag" onchange="ACT_TAG=this.value;renderActivity()"><option value="">全部类型</option></select>
    <button class="btn sm" onclick="pageActivity()">↻</button></div><div id="actList"></div></div>`;
  const [tags,accs]=await Promise.all([api('/api/logs/activity/tags'),api('/api/accounts')]);
  const tagSel=$('actTag'); if(tagSel) tagSel.innerHTML='<option value="">全部类型</option>'+(tags.tags||[]).map(t=>`<option value="${esc(t)}" ${t===ACT_TAG?'selected':''}>${esc(TAG_META[t]||t)}</option>`).join('');
  const accSel=$('actAcc'); if(accSel) accSel.innerHTML='<option value="">全部账号</option>'+(accs.items||[]).map(a=>`<option value="${esc(a.slug)}" ${a.slug===ACT_ACC?'selected':''}>${esc(a.name)}</option>`).join('');
  if($('actAcc')) $('actAcc').value=ACT_ACC;
  if($('actPlat')) $('actPlat').value=ACT_PLAT;
  if($('actTag')) $('actTag').value=ACT_TAG;
  renderActivity();
}
async function renderActivity(){
  let u='/api/logs/activity?limit=300';
  if(ACT_ACC) u+=`&account=${encodeURIComponent(ACT_ACC)}`;
  if(ACT_PLAT) u+=`&platform=${encodeURIComponent(ACT_PLAT)}`;
  if(ACT_TAG) u+=`&tag=${encodeURIComponent(ACT_TAG)}`;
  const d=await api(u); const rows=d.items||[];
  const el=$('actList'); if(!el) return;
  el.innerHTML=rows.length?rows.map(r=>`<div style="padding:8px 0;border-bottom:1px solid var(--stroke)">
    <div class="row spread"><span class="tag ${r.level==='ok'?'ok':r.level==='warn'||r.level==='err'?'err':''}">${esc(TAG_META[r.tag]||r.tag||r.level)}</span><span class="small muted">${esc(r.account||'')} ${esc(r.platform||'')} · ${new Date(r.time).toLocaleString()}</span></div>
    <div style="margin-top:4px">${esc(r.message)}</div></div>`).join(''):'<div class="empty">暂无动态，刷课/做作业后会记录</div>';
}

/* ---------- 日志 ---------- */
let LOG_VIEW=getFilter('logView','recent');
async function pageLogs(){
  $('content').innerHTML=`<div class="card" style="margin-bottom:12px"><div class="toolbar">
    <h3 style="margin:0">运行日志</h3><span class="spacer"></span>
    <select id="logView" onchange="saveFilter('logView',this.value);LOG_VIEW=this.value;pageLogs()">
      <option value="recent" ${LOG_VIEW==='recent'?'selected':''}>实时日志（最近500）</option>
      <option value="full" ${LOG_VIEW==='full'?'selected':''}>全量日志（所有账号）</option>
    </select>
    <select id="logAcc" onchange="pageLogs()" style="min-width:150px"><option value="">全部账号</option>${ACCOUNTS.map(a=>`<option value="${esc(a.slug)}">${esc(a.name)}</option>`).join('')}</select>
    <button class="btn sm" onclick="clearLogs()">清空</button><button class="btn sm" onclick="pageLogs()">↻</button>
  </div><div class="desc small muted" style="margin-top:6px">全量日志落盘保留，跨重启不丢，含每个账号的登录/刷课/作业/课程等全部动态。</div></div>
  <div class="card"><div class="logbox" id="logBox"></div></div>`;
  // 恢复账号筛选
  const logAcc=$('logAcc'); const accFilter=getFilter('logAcc',''); if(logAcc) logAcc.value=accFilter;
  if(logAcc) logAcc.onchange=()=>{ saveFilter('logAcc',logAcc.value); pageLogs(); };
  if(LOG_VIEW==='full'){
    const acc=encodeURIComponent(logAcc?logAcc.value:'');
    const d=await api('/api/logs/full?limit=2000'+(acc?'&account='+acc:''));
    const rows=(d.items||[]).slice().reverse();
    $('logBox').innerHTML=rows.length?rows.map(logLineHtml).join(''):'<div class="empty">暂无全量日志</div>';
  } else {
    const d=await api('/api/logs'); let rows=d.logs||[];
    const acc=logAcc?logAcc.value:''; if(acc) rows=rows.filter(l=>l.account===acc);
    $('logBox').innerHTML=rows.length?rows.map(logLineHtml).join(''):'<div class="empty">暂无日志</div>';
  }
}
function logLineHtml(l){
  const meta=[l.account?'账号:'+esc(l.account):'',l.platform?'平台:'+esc(l.platform):'',l.tag?'['+esc(l.tag)+']':''].filter(Boolean).join(' ');
  return `<div class="logline"><span class="t">${new Date(l.time).toLocaleTimeString()}</span><span class="lv lv-${esc(l.level)}">${esc(l.level.toUpperCase())}</span>${meta?`<span class="small muted">${meta}</span>`:''}<span>${esc(l.message)}</span></div>`;
}
async function clearLogs(){ await post('/api/logs/clear',{}); refresh(); }

/* ---------- 主题 ---------- */
function initTheme(){ const t=localStorage.getItem('ch-theme')||'dark'; document.documentElement.dataset.theme=t; }
$('themeBtn')&&$('themeBtn').addEventListener('click',()=>{ const t=document.documentElement.dataset.theme==='dark'?'light':'dark'; document.documentElement.dataset.theme=t; localStorage.setItem('ch-theme',t); });

initTheme(); refresh();
