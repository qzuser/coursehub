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
function setAccount(v){ selectedAccount=v; localStorage.setItem('ch-account',v); refresh(); }
const PAGES = [
  ['dashboard','总览','⌂','一切从这里开始，掌握全局'],
  ['platforms','平台登录','◉','所有账号的三平台登录状态与入口'],
  ['courses','课程','▤','三平台课程与章节进度'],
  ['homework','作业','✓','扫描、勾选、提交作业'],
  ['tasks','队列池','⇄','任务队列与并发控制'],
  ['proxies','代理池','⇢','代理节点与健康检查'],
  ['schedules','计划任务','◷','定时与周期任务'],
  ['logs','日志','≡','运行记录'],
];

/** 页面级账号选择：必须先选账号才查找 */
function accountPicker(page, onchange){
  const cur = window['pageAccount_'+page] || '';
  return `<div class="card" style="margin-bottom:16px;border-left:3px solid var(--hi)">
    <div class="row wrap" style="gap:10px">
      <b>选择账号</b>
      <select id="ap_${page}" style="min-width:200px" onchange="window['pageAccount_${page}']=this.value;${onchange}()">
        <option value="">— 请先选择账号 —</option>
        ${ACCOUNTS.map(a=>`<option value="${esc(a.slug)}" ${a.slug===cur?'selected':''}>${esc(a.name)}</option>`).join('')}
      </select>
      <span class="small muted">课程与作业按所选账号查找</span>
    </div></div>`;
}
function pageAcc(page){ return window['pageAccount_'+page] || ''; }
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

function refresh(){ renderNav(); loadAccounts().then(()=>renderTop()); const fn={dashboard:pageDashboard,platforms:pagePlatforms,courses:pageCourses,homework:pageHomework,tasks:pageTasks,proxies:pageProxies,schedules:pageSchedules,logs:pageLogs}[current]; fn&&fn(); api('/api/health').then(h=>{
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
async function pageDashboard(){
  $('content').innerHTML=`<div class="grid g4" id="metrics"></div><div class="section" id="dash2"></div>`;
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
    <div class="row wrap" style="gap:8px"><button class="btn primary" onclick="go('platforms')">平台登录</button><button class="btn" onclick="go('courses')">课程</button><button class="btn" onclick="go('homework')">作业</button><button class="btn" onclick="go('tasks')">队列</button><button class="btn" onclick="go('schedules')">计划任务</button></div></div>`;
}

/* ---------- 平台登录（所有账号卡片） ---------- */
let PLAT_STATUS=[];  // 验证结果缓存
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
    <div class="desc" style="margin-top:6px">每个账号独立保存三个平台的登录态。卡片显示状态，点平台「登录」进行扫码或导入。</div></div>
    <div id="platCards" class="grid g2"></div>`;
  await loadAccounts();
  renderPlatCards();
}
async function renderPlatCards(){
  // 若无验证缓存，先用 /api/accounts 的 bool 状态
  let statusMap={};
  if(PLAT_STATUS.length) for(const r of PLAT_STATUS) statusMap[r.slug]=r;
  const cards=ACCOUNTS.map(a=>{
    const st=statusMap[a.slug]||{};
    const badge=(v,valid)=>`<span class="tag ${valid?(v==='VALID'?'ok':v==='EXPIRED'?'err':''):(v?'ok':'warn')}">${valid?STATE_LABEL[v]||v:(v?'已登录':'未登录')}</span>`;
    const row=(key,n)=>`<div class="row spread" style="padding:8px 0;border-bottom:1px solid var(--stroke)">
      <span>${n}</span><div class="row" style="gap:8px">${badge(st[key],!!st[key])}
      <button class="btn sm" onclick="openLogin(${js(key)},${js(n)},${js(a.slug)})">登录</button></div></div>`;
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
const STATE_LABEL={VALID:'有效',EXPIRED:'已失效',NONE:'未登录',ERROR:'错误'};
function refreshAccount(slug){
  // 刷新该账号三平台状态（触发一次该档案的登录态探测）
  api('/api/accounts').then(()=>{
    // 简单做法：切到该账号跑一次 verifyOne 逻辑——用 verify API 拿全部再过滤
    api('/api/accounts/verify').then(d=>{
      PLAT_STATUS=d.items||[];
      renderPlatCards();
      toast('已刷新 '+slug+' 的状态');
    });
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
      <div id="cxQrBox"><p class="small muted">用学习通 APP 扫一扫</p><div style="text-align:center"><img id="lmQr" style="width:220px;height:220px"></div><p id="lmMsg" class="small muted">点「二维码」开始</p><button class="btn" onclick="startCxQr()">生成二维码</button></div>
      <div id="cxPwdBox" style="display:none"><input id="cxUser" placeholder="账号" style="width:100%;margin-bottom:8px"><input id="cxPass" type="password" placeholder="密码" style="width:100%;margin-bottom:8px"><button class="btn primary" onclick="doCxPwd()">登录</button></div>`;
  }
  $('lmBody').innerHTML=body;
  window._loginPlat=plat; window._loginSlug=slug;
  if(plat==='zhs') startQr('zhs');
}
function cxTab(t){
  $('cxQrBox').style.display=t==='qr'?'':'none'; $('cxPwdBox').style.display=t==='pwd'?'':'none';
  $('tabQr').className='btn sm '+(t==='qr'?'primary':''); $('tabPwd').className='btn sm '+(t==='pwd'?'primary':'');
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
    if(st.state==='success'){ clearInterval(window._qrTimer); toast('登录成功'); PLAT_STATUS=[]; setTimeout(()=>{closeLogin();refresh();},800); }
    else if(st.state==='failed'||st.state==='expired'){ clearInterval(window._qrTimer); toast(st.message); }
  },1200);
}
function startCxQr(){ startQr('chaoxing'); }
async function doCxPwd(){
  const d=await post('/api/login/password',{slug:window._loginSlug,username:$('cxUser').value,password:$('cxPass').value});
  toast(d.message||''); if(d.ok){ closeLogin(); refresh(); }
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
  const acc=pageAcc('courses');
  if(!acc){ $('cBody').innerHTML='<div class="card"><div class="empty">请先选择账号，再查找课程</div></div>'; return; }
  const plat=getFilter('cPlat','all'), deep=getFilter('cDeep','1'), undone=getFilter('cUndone','0');
  $('cBody').innerHTML=`<div class="card"><div class="toolbar">
    <select id="cPlat"><option value="all">全部课程</option>${PLATS.map(([v,n])=>`<option value="${v}" ${v===plat?'selected':''}>${n}</option>`).join('')}</select>
    <label class="small muted"><input type="checkbox" id="cDeep" ${deep==='1'?'checked':''}> 含章节进度</label>
    <label class="small muted"><input type="checkbox" id="cUndone" ${undone==='1'?'checked':''} onchange="renderCoursesLocal()"> 只看未完成</label>
    <button class="btn primary" id="cLoadBtn" onclick="loadCourses()">加载课程</button>
    <span class="spacer"></span><span class="small muted" id="cCount"></span>
  </div><div id="cList"><div class="empty">选择平台后点「加载课程」</div></div></div>`;
  // 筛选值变更时持久化
  $('cPlat').onchange=e=>saveFilter('cPlat',e.target.value);
  $('cDeep').onchange=e=>saveFilter('cDeep',e.target.checked?'1':'0');
  $('cUndone').onchange=e=>saveFilter('cUndone',e.target.checked?'1':'0');
  // 有缓存先显示，再静默刷新（不闪不清空）
  if(COURSE_ROWS.length){ renderCoursesLocal(); loadCourses(true); }
  else loadCourses();
}
let COURSE_ROWS=[];
async function loadCourses(silent){
  const btn=$('cLoadBtn'); if(!silent && btn){btn.disabled=true;btn.textContent='加载中…';}
  const plat=$('cPlat').value, deep=$('cDeep').checked?1:0;
  if(!silent) $('cList').innerHTML='<div class="empty">加载中…</div>';
  const acc=pageAcc('courses');
  // 一次拉全部（不带 only_undone），过滤交给前端，避免闪烁
  let url=`/api/courses?platform=${plat}&deep=${deep}`;
  if(acc) url+=`&account=${encodeURIComponent(acc)}`;
  const d=await api(url);
  if(btn){btn.disabled=false;btn.textContent='加载课程';}
  if(d.error){ $('cList').innerHTML=`<div class="empty">加载失败：${esc(d.message)}</div>`; return; }
  COURSE_ROWS=d.courses||[];
  renderCoursesLocal();
}
function renderCoursesLocal(){
  const undone=$('cUndone').checked;
  const rows=undone ? COURSE_ROWS.filter(r=>!(r.total>0 && r.done>=r.total)) : COURSE_ROWS;
  $('cCount').textContent=`共 ${rows.length} / ${COURSE_ROWS.length} 门`;
  if(!rows.length){ $('cList').innerHTML='<div class="empty">没有课程</div>'; return; }
  $('cList').innerHTML=`<table><thead><tr><th>课程</th><th>平台</th><th style="width:180px">进度</th><th>状态</th><th></th></tr></thead><tbody>
    ${rows.map(r=>`<tr><td>${esc(r.name)}</td><td><span class="tag">${esc(r.platform_name||platLabel(r.platform))}</span></td>
    <td><div class="row"><div class="bar" style="flex:1"><i style="width:${Math.round(r.pct||0)}%"></i></div><span class="small muted">${r.done}/${r.total}</span></div></td>
    <td><span class="tag ${r.status&&r.status.includes('已完成')?'ok':''}">${esc(r.status)}</span></td>
    <td><button class="btn sm" onclick="queueBrush(${js(r.platform)},${js(r.key)},${js(r.name)})">刷课</button></td></tr>`).join('')}
  </tbody></table>`;
}
async function queueBrush(plat,key,name){
  const d=await post('/api/tasks/submit',{action:'brush',name:'刷课 '+name,platform:plat,keys:[key],account:pageAcc('courses')});
  toast(d.task_id?'已加入队列：'+d.task_id:'提交失败'); go('tasks');
}

/* ---------- 作业 ---------- */
let HW_ROWS=[];
async function pageHomework(){
  $('content').innerHTML=accountPicker('homework','renderHomeworkBody')+'<div id="hBody"></div>';
  renderHomeworkBody();
}
function renderHomeworkBody(){
  const acc=pageAcc('homework');
  if(!acc){ $('hBody').innerHTML='<div class="card"><div class="empty">请先选择账号，再查找作业</div></div>'; return; }
  const plat=getFilter('hPlat',''), undone=getFilter('hUndone','1'), course=getFilter('hCourse','');
  $('hBody').innerHTML=`<div class="card"><div class="toolbar">
    <select id="hPlat">${platOptions(plat)}</select>
    <select id="hCourse" onchange="renderHomework()"><option value="">全部课程</option></select>
    <label class="small muted"><input type="checkbox" id="hUndone" ${undone==='1'?'checked':''} onchange="renderHomework()"> 只看未完成</label>
    <button class="btn primary" id="hScanBtn" onclick="loadHomework()">扫描作业</button>
    <span class="spacer"></span><span class="small muted" id="hCount"></span>
  </div><div id="hList"><div class="empty">点「扫描作业」读取待做作业</div></div></div>`;
  $('hPlat').onchange=e=>saveFilter('hPlat',e.target.value);
  $('hUndone').onchange=e=>{saveFilter('hUndone',e.target.checked?'1':'0');renderHomework();};
  // 有缓存先渲染，再静默扫描
  if(HW_ROWS.length){ renderHomework(); loadHomework(true); }
  // 首次进不自动扫
}
async function loadHomework(silent){
  const btn=$('hScanBtn'); if(!silent && btn){btn.disabled=true;btn.textContent='扫描中…';}
  if(!silent) $('hList').innerHTML='<div class="empty">扫描中…（可能较慢）</div>';
  const undone=$('hUndone').checked?1:0, acc=pageAcc('homework');
  saveFilter('hUndone',undone);
  saveFilter('hPlat',$('hPlat').value);
  let url=`/api/homework?platform=${$('hPlat').value}`;
  if(acc) url+=`&account=${encodeURIComponent(acc)}`;
  const d=await api(url);
  if(btn){btn.disabled=false;btn.textContent='扫描作业';}
  HW_ROWS=d.items||[];
  // 课程下拉
  const courses=[...new Set(HW_ROWS.map(r=>r.course))];
  const hc=$('hCourse'); const prev=hc.value||getFilter('hCourse','');
  hc.innerHTML='<option value="">全部课程</option>'+courses.map(c=>`<option value="${esc(c)}">${esc(c)}</option>`).join('');
  if(courses.includes(prev)) hc.value=prev; saveFilter('hCourse',hc.value);
  renderHomework();
}
function renderHomework(){
  let rows=HW_ROWS.filter(r=>!$('hCourse').value || r.course===$('hCourse').value);
  if($('hUndone').checked) rows=rows.filter(r=>!(r.state&&(r.state.includes('已完成')||r.state.includes('已提交'))));
  $('hCount').textContent=`共 ${rows.length} 项 / ${HW_ROWS.length} 项`;
  if(!rows.length){ $('hList').innerHTML='<div class="empty">没有作业</div>'; return; }
  // 按课程分组
  const groups={};
  rows.forEach(r=>{ (groups[r.course]=groups[r.course]||[]).push(r); });
  $('hList').innerHTML=Object.entries(groups).map(([course,items])=>`
    <div style="margin-bottom:18px">
      <div class="row spread" style="padding:8px 0;border-bottom:2px solid var(--stroke)">
        <b>${esc(course)}</b><span class="small muted">${items.length} 项作业</span></div>
      <table><thead><tr><th><input type="checkbox" onchange="document.querySelectorAll('.hck-${esc(course).replace(/[^\w]/g,'_')}').forEach(c=>c.checked=this.checked)"></th><th>作业</th><th>平台</th><th>状态</th></tr></thead><tbody>
        ${items.map(r=>`<tr><td><input type="checkbox" class="hck hck-${esc(course).replace(/[^\w]/g,'_')}" value="${esc(r.key)}"></td><td>${esc(r.name)}</td><td><span class="tag">${esc(r.platform_name||platLabel(r.platform))}</span></td><td><span class="tag ${r.state&&r.state.includes('未')?'warn':'ok'}">${esc(r.state)}</span></td></tr>`).join('')}
      </tbody></table>
    </div>`).join('')+'<div style="margin-top:14px"><button class="btn primary" onclick="doHomework()">做选中的作业</button></div>';
}
async function doHomework(){
  const keys=[...document.querySelectorAll('.hck:checked')].map(c=>c.value);
  if(!keys.length){ toast('请先勾选作业'); return; }
  const d=await post('/api/tasks/submit',{action:'doHomework',name:'做作业 '+keys.length+' 项',keys,account:pageAcc('homework')});
  toast(d.task_id?'已加入队列':'提交失败'); go('tasks');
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

/* ---------- 日志 ---------- */
async function pageLogs(){
  $('content').innerHTML=`<div class="card"><div class="toolbar"><h3>运行日志</h3><span class="spacer"></span><button class="btn sm" onclick="clearLogs()">清空</button><button class="btn sm" onclick="refresh()">↻</button></div><div class="logbox" id="logBox"></div></div>`;
  const d=await api('/api/logs'); const rows=d.logs||[];
  $('logBox').innerHTML=rows.length?rows.map(l=>`<div class="logline"><span class="t">${new Date(l.time).toLocaleTimeString()}</span><span class="lv lv-${esc(l.level)}">${esc(l.level.toUpperCase())}</span><span>${esc(l.message)}</span></div>`).join(''):'<div class="empty">暂无日志</div>';
}
async function clearLogs(){ await post('/api/logs/clear',{}); refresh(); }

/* ---------- 主题 ---------- */
function initTheme(){ const t=localStorage.getItem('ch-theme')||'dark'; document.documentElement.dataset.theme=t; }
$('themeBtn')&&$('themeBtn').addEventListener('click',()=>{ const t=document.documentElement.dataset.theme==='dark'?'light':'dark'; document.documentElement.dataset.theme=t; localStorage.setItem('ch-theme',t); });

initTheme(); refresh();
