import { readFileSync } from 'node:fs'
import { brandMarkup, brandStylesheet, faviconLinks } from './branding.mjs'

export const theme = readFileSync(new URL('../assets/theme.css', import.meta.url), 'utf8')
export const styles = `
*{box-sizing:border-box}html,body{margin:0;min-height:100%;font-family:var(--dsw-font-family)}
body{background:var(--dsw-alias-bg-base,#fff);color:var(--dsw-alias-label-primary,#151517)}
main{min-height:100vh;display:grid;place-items:center;padding:32px 20px}.panel{width:100%;max-width:360px}
.brand{display:flex;align-items:center;gap:10px;font-size:15px;font-weight:500;margin-bottom:48px}
h1{font-size:24px;line-height:32px;font-weight:600;letter-spacing:-.4px;margin:0 0 10px}p{color:var(--dsw-alias-label-secondary,#65676b);font-size:14px;line-height:22px;margin:0 0 28px}
label{display:block;font-size:13px;line-height:20px;margin:18px 0 8px}input,.tenant-trigger{width:100%;height:42px;padding:0 12px;border:.5px solid var(--dsw-alias-border-l4,#dedede);border-radius:var(--dsw-radius-md);background:var(--dsw-alias-bg-layer-1,#fafafa);color:inherit;font:inherit;font-size:14px;outline:none}input:not([type=hidden]){display:block}input:focus,.tenant-trigger:focus-visible{border-color:var(--dsw-alias-state-business-primary,#4176e6)}
button{width:100%;height:40px;border:0;border-radius:var(--dsw-radius-md);font:inherit;font-size:14px;cursor:pointer;margin-top:22px;background:var(--dsw-alias-button-primary-fill,#4176e6);color:var(--dsw-alias-label-primary-foreground,#fff)}button:hover{filter:brightness(.96)}button:disabled{opacity:.5;cursor:wait}.secondary{background:transparent;color:var(--dsw-alias-label-secondary,#65676b);margin-top:8px}button:focus-visible{outline:2px solid #4176e6;outline-offset:3px}.hint{font-size:12px;margin:8px 0 0;color:var(--dsw-alias-label-tertiary,#7f8287)}.error{color:#d84b4b;min-height:22px;font-size:13px;margin:14px 0 0}.footer{margin-top:42px;font-size:12px;color:var(--dsw-alias-label-tertiary,#7f8287)}
[hidden]{display:none!important}.login-modes{display:flex;gap:4px;padding:4px;background:var(--dsw-alias-bg-module-platform,#f5f5f5);border-radius:var(--dsw-radius-lg);margin:24px 0 10px}.login-modes button{margin:0;height:34px;background:transparent;color:var(--dsw-alias-label-secondary,#65676b)}.login-modes button[aria-pressed=true]{background:var(--dsw-alias-bg-layer-3,#fff);color:var(--dsw-alias-label-primary,#151517);font-weight:600;box-shadow:0 0 0 .5px var(--dsw-alias-border-l3,#dedede)}
.tenant-trigger{display:flex;align-items:center;gap:10px;justify-content:space-between;margin:0;text-align:left;cursor:pointer}.tenant-trigger:hover{filter:none;border-color:var(--dsw-alias-border-l3)}.tenant-trigger[aria-expanded=true]{border-color:var(--dsw-alias-border-l2)}.tenant-trigger[aria-invalid=true]{border-color:var(--dsw-alias-state-error-primary,#d84b4b)}.tenant-trigger svg{flex:none;color:var(--dsw-alias-label-secondary);transition:transform .15s;transform-origin:center}.tenant-trigger[aria-expanded=true] svg{transform:rotate(180deg)}.tenant-value{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.tenant-trigger[data-placeholder=true] .tenant-value{color:var(--dsw-alias-label-tertiary)}
.tenant-options{position:fixed;z-index:100;display:grid;gap:0;overflow-y:auto;padding:4px;border-radius:var(--dsw-radius-lg);background:var(--dsw-alias-bg-layer-2,#fff);--dsw-elevation-stroke-color:var(--dsw-alias-border-l1);box-shadow:var(--dsw-elevation-prominent,0 8px 28px #0002);overscroll-behavior:contain}.tenant-option{display:flex;align-items:center;gap:8px;min-height:34px;padding:6px 8px;border-radius:var(--dsw-radius-md);font-size:13px;line-height:20px;cursor:pointer}.tenant-option[data-active=true]{background:var(--dsw-alias-interactive-bg-hover,#f2f2f2)}.tenant-option span{flex:1;min-width:0;overflow-wrap:anywhere}.tenant-option svg{flex:none;width:14px;height:14px;visibility:hidden}.tenant-option[aria-selected=true] svg{visibility:visible}
.login-feedback{height:44px;display:flex;align-items:flex-start;gap:8px;margin-top:14px}.login-feedback .error{flex:1;min-width:0;margin:0;line-height:20px}.login-feedback .secondary{flex:none;width:auto;height:auto;min-height:20px;margin:0;padding:0;line-height:20px;color:var(--dsw-alias-label-primary)}#submit{margin-top:0}.hint{min-height:22px;line-height:22px}#platform-scope{cursor:default}body[data-ds-dark-theme]{color-scheme:dark}
@media(prefers-reduced-motion:reduce){.tenant-trigger svg{transition:none}}
`
export const loginPage = () => `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>登录 · Gooci AIOS</title><link rel="stylesheet" href="/assets/gooci-theme.css"><link rel="stylesheet" href="/assets/gooci.css">${brandStylesheet}${faviconLinks}<script src="/assets/gooci-login.js" defer></script></head><body><main><section class="panel"><div class="brand">${brandMarkup()}</div><h1>登录你的工作空间</h1><p>继续你的对话、项目和工作。</p><form id="login"><div class="login-modes" role="group" aria-label="登录方式"><button type="button" data-mode="tenant" aria-pressed="true">租户账号</button><button type="button" data-mode="platform" aria-pressed="false">超级管理员</button></div><div id="tenant-field"><label id="tenant-label" for="tenant-trigger">租户</label><input type="hidden" name="tenantId"><button id="tenant-trigger" class="tenant-trigger" type="button" role="combobox" aria-labelledby="tenant-label" aria-haspopup="listbox" aria-required="true" aria-describedby="error" aria-expanded="false" aria-controls="tenant-options" data-placeholder="true" disabled><span class="tenant-value">正在加载租户…</span><svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.3" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m4 6 4 4 4-4"/></svg></button><input id="platform-scope" value="平台管理" readonly tabindex="-1" hidden></div><label for="username">账号</label><input id="username" name="username" autocomplete="username" placeholder="输入账号" required minlength="3" maxlength="64"><label for="password">密码</label><input id="password" name="password" type="password" autocomplete="current-password" placeholder="输入密码" required minlength="12"><p class="hint" id="login-hint">租户管理员和普通用户请先选择租户。</p><div class="login-feedback"><p id="error" class="error" role="alert"></p><button id="retry-tenants" type="button" class="secondary" hidden>重新加载租户</button></div><button id="submit" disabled>登录</button></form><p class="footer">账号由管理员创建，会话和工作区仅对你开放。</p></section></main><div id="tenant-options" class="tenant-options" role="listbox" aria-label="租户" hidden></div></body></html>`
export const loginScript = `
const dark=matchMedia('(prefers-color-scheme:dark)');function palette(){document.body.toggleAttribute('data-ds-dark-theme',dark.matches)}palette();dark.addEventListener('change',palette);
const form=document.querySelector('#login'),error=document.querySelector('#error'),tenant=form.elements.tenantId,retry=document.querySelector('#retry-tenants');
const trigger=document.querySelector('#tenant-trigger'),menu=document.querySelector('#tenant-options'),value=trigger.querySelector('.tenant-value');
let mode='tenant',ready=false,busy=false,failed=false,tenants=[],active=-1,typeahead='',typedAt=0;
function controls(){
  for(const button of form.querySelectorAll('button'))button.disabled=busy;
  trigger.disabled=busy||!ready||!tenants.length||mode==='platform';
  retry.hidden=!failed||mode==='platform';
  form.querySelector('#submit').disabled=busy||(mode==='tenant'&&(!ready||!tenants.length));
}
function closeMenu(){menu.hidden=true;trigger.setAttribute('aria-expanded','false');trigger.removeAttribute('aria-activedescendant')}
function positionMenu(){
  if(menu.hidden)return;
  const rect=trigger.getBoundingClientRect(),below=innerHeight-rect.bottom-16,above=rect.top-16;
  const topSide=below<Math.min(260,menu.scrollHeight)&&above>below;
  menu.style.width=rect.width+'px';menu.style.left=Math.max(12,Math.min(rect.left,innerWidth-rect.width-12))+'px';
  menu.style.maxHeight=Math.max(34,Math.min(260,topSide?above:below))+'px';
  menu.style.top=(topSide?rect.top-Math.min(menu.scrollHeight,parseFloat(menu.style.maxHeight))-4:rect.bottom+4)+'px';
}
function highlight(index,scroll=true){
  active=index;
  for(const [i,option] of [...menu.children].entries())option.dataset.active=String(i===index);
  const option=menu.children[index];
  if(option){trigger.setAttribute('aria-activedescendant',option.id);if(scroll)option.scrollIntoView({block:'nearest'})}
}
function openMenu(edge){
  if(trigger.disabled)return;
  const selected=tenants.findIndex(item=>item.tenantId===tenant.value);
  menu.hidden=false;trigger.setAttribute('aria-expanded','true');positionMenu();
  highlight(edge==='last'?tenants.length-1:edge==='first'?0:selected<0?0:selected);
}
function selectTenant(index){
  const item=tenants[index];if(!item)return;
  tenant.value=item.tenantId;value.textContent=item.label;trigger.dataset.placeholder='false';trigger.removeAttribute('aria-invalid');error.textContent='';
  for(const [i,option] of [...menu.children].entries())option.setAttribute('aria-selected',String(i===index));
  closeMenu();trigger.focus();
}
trigger.onclick=()=>{if(menu.hidden)openMenu();else closeMenu()};
trigger.onkeydown=event=>{
  if(event.key==='Escape'){if(!menu.hidden){event.preventDefault();closeMenu()}return}
  if(event.key==='Tab'){closeMenu();return}
  if(['ArrowDown','ArrowUp','Home','End'].includes(event.key)){
    event.preventDefault();
    if(menu.hidden)openMenu(event.key==='End'||event.key==='ArrowUp'?'last':'first');
    else highlight(event.key==='Home'?0:event.key==='End'?tenants.length-1:(active+(event.key==='ArrowDown'?1:-1)+tenants.length)%tenants.length);
    return;
  }
  if(event.key==='Enter'||event.key===' '){event.preventDefault();if(menu.hidden)openMenu();else selectTenant(active);return}
  if(event.key.length===1&&!event.ctrlKey&&!event.metaKey&&!event.altKey){
    const now=Date.now();typeahead=(now-typedAt>700?'':typeahead)+event.key.toLocaleLowerCase();typedAt=now;
    const index=tenants.findIndex(item=>item.label.toLocaleLowerCase().startsWith(typeahead));
    if(index>=0){event.preventDefault();if(menu.hidden)openMenu();highlight(index)}
  }
};
document.addEventListener('pointerdown',event=>{if(!menu.hidden&&!menu.contains(event.target)&&!trigger.contains(event.target))closeMenu()});
document.addEventListener('focusin',event=>{if(!menu.hidden&&event.target!==trigger&&!menu.contains(event.target))closeMenu()});
addEventListener('resize',positionMenu);addEventListener('scroll',positionMenu,true);
for(const button of form.querySelectorAll('[data-mode]'))button.onclick=()=>{
  if(mode===button.dataset.mode)return;
  closeMenu();mode=button.dataset.mode;error.textContent='';trigger.removeAttribute('aria-invalid');form.elements.password.value='';
  for(const item of form.querySelectorAll('[data-mode]'))item.setAttribute('aria-pressed',String(item===button));
  const platform=mode==='platform',label=document.querySelector('#tenant-label');
  trigger.hidden=platform;document.querySelector('#platform-scope').hidden=!platform;
  label.textContent=platform?'登录范围':'租户';label.htmlFor=platform?'platform-scope':'tenant-trigger';
  document.querySelector('#login-hint').textContent=platform?'使用平台超级管理员账号登录。':'租户管理员和普通用户请先选择租户。';controls();
};
async function loadTenants(){
  ready=false;failed=false;closeMenu();value.textContent='正在加载租户…';trigger.dataset.placeholder='true';controls();
  try{
    const response=await fetch('/auth/login-tenants');if(!response.ok)throw Error('租户列表加载失败，请重试。');
    const data=await response.json();
    tenants=data.items.map(item=>({...item,label:item.name+(data.items.filter(other=>other.name===item.name).length>1?' · '+item.tenantId.slice(0,8):'')}));
    menu.replaceChildren();
    for(const [index,item] of tenants.entries()){
      const option=document.createElement('div'),label=document.createElement('span');
      option.className='tenant-option';option.id='tenant-option-'+index;option.setAttribute('role','option');option.setAttribute('aria-selected',String(item.tenantId===tenant.value));
      label.textContent=item.label;option.append(label);
      const svg=document.createElementNS('http://www.w3.org/2000/svg','svg'),path=document.createElementNS('http://www.w3.org/2000/svg','path');
      svg.setAttribute('viewBox','0 0 16 16');svg.setAttribute('fill','none');svg.setAttribute('stroke','currentColor');svg.setAttribute('stroke-width','1.4');svg.setAttribute('stroke-linecap','round');svg.setAttribute('stroke-linejoin','round');svg.setAttribute('aria-hidden','true');path.setAttribute('d','m3.5 8 3 3 6-6');svg.append(path);option.append(svg);
      option.onpointermove=()=>highlight(index,false);option.onmousedown=event=>event.preventDefault();option.onclick=()=>selectTenant(index);menu.append(option);
    }
    const selected=tenants.find(item=>item.tenantId===tenant.value);if(!selected)tenant.value='';
    value.textContent=selected?.label??(tenants.length?'请选择租户':'暂无可登录租户');trigger.dataset.placeholder=String(!selected);ready=true;if(mode==='tenant')error.textContent='';
  }catch(e){failed=true;value.textContent='租户列表暂不可用';if(mode==='tenant')error.textContent=e.message||'租户列表加载失败，请重试。'}
  finally{controls()}
}
async function submit(){
  if(busy||mode==='tenant'&&!ready)return;
  if(mode==='tenant'&&!tenant.value){error.textContent='请选择租户。';trigger.setAttribute('aria-invalid','true');trigger.focus();return}
  if(!form.reportValidity())return;
  error.textContent='';busy=true;closeMenu();controls();
  try{
    const body={username:form.elements.username.value,password:form.elements.password.value};if(mode==='tenant')body.tenantId=tenant.value;
    const response=await fetch('/auth/login',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify(body)}),data=await response.json();
    if(!response.ok)throw Error(data.message);
    sessionStorage.clear();localStorage.clear();localStorage.setItem('gooci-auth-change',String(Date.now()));location.assign('/');
  }catch(e){error.textContent=e.message||'连接失败，请重试。'}finally{busy=false;controls()}
}
retry.onclick=()=>loadTenants();form.onsubmit=e=>{e.preventDefault();submit()};loadTenants();
`
