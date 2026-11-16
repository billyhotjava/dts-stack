(function () {
 'use strict';
 var storageKey='dts-s109-static-review-v1',registered={},state={version:1,modules:{}},http=/^https?:$/.test(location.protocol),message='',saved=false,readBlocked=false,resetting=false;
 var S=window.DTS_SESSION={version:1};
 function status(text){message=text;var output=document.getElementById('demo-session-message');if(output)output.textContent=text;}
 var raw=null;
 if(http){
  try{raw=window.sessionStorage.getItem(storageKey);}
  catch(error){if(error.name!=='SecurityError')throw error;http=false;message='浏览器禁止保存示例状态；当前修改仅在本页有效。';}
  if(raw){
   var parsed;
   try{parsed=JSON.parse(raw);}
   catch(error){if(!(error instanceof SyntaxError))throw error;readBlocked=true;message='保存的示例内容无法读取，已载入固定示例；请重置示例后再继续。';}
   if(parsed&&parsed.version===1&&parsed.modules&&typeof parsed.modules==='object'&&!Array.isArray(parsed.modules))state=parsed;
   else if(!readBlocked){readBlocked=true;message='保存的示例版本不适用，已载入固定示例；请重置示例后再继续。';}
  }
 }else message='当前为文件预览，修改仅在本页有效；完整联动请从本机静态评审服务打开。';
 S.attach=function(name,seed,keys){
  var fields=keys||Object.keys(seed).filter(function(key){return typeof seed[key]!=='function';}),stored=state.modules[name];
  if(stored&&fields.some(function(key){return Object.prototype.hasOwnProperty.call(stored,key)&&(Array.isArray(seed[key])?!Array.isArray(stored[key]):typeof seed[key]!==typeof stored[key]);})){readBlocked=true;status('保存的模块示例结构不适用，已载入固定示例；请重置示例后再继续。');stored=null;}
  if(stored&&typeof stored==='object'&&!Array.isArray(stored))fields.forEach(function(key){if(Object.prototype.hasOwnProperty.call(stored,key))seed[key]=stored[key];});
  registered[name]={data:seed,keys:fields};return seed;
 };
 S.save=function(){
  if(!http||readBlocked||resetting)return false;
  Object.keys(registered).forEach(function(name){var module=registered[name],data={};module.keys.forEach(function(key){data[key]=module.data[key];});state.modules[name]=data;});
  var payload=JSON.stringify(state);
  try{window.sessionStorage.setItem(storageKey,payload);}
  catch(error){if(error.name!=='QuotaExceededError'&&error.name!=='SecurityError')throw error;saved=false;status('示例变更未保存：浏览器存储不可用或空间不足。当前页面数据保留，离开页面可能丢失。');return false;}
  saved=true;status('静态示例已保存在本浏览器当前会话，可跨页继续；未写入业务后台。');return true;
 };
 S.reset=function(){
  if(!window.confirm('重置当前会话的全部静态示例修改？不会操作业务后台。'))return;
  if(http){
   try{window.sessionStorage.removeItem(storageKey);}
   catch(error){if(error.name!=='SecurityError')throw error;status('浏览器禁止清除保存状态，本次未重置；当前页面数据保留。');return;}
  }
  resetting=true;location.reload();
 };
 S.read=function(name){var module=registered[name],value=module?module.data:state.modules[name];return value?JSON.parse(JSON.stringify(value)):null;};
 S.isPersistent=function(){return http&&saved;};
 document.addEventListener('DOMContentLoaded',function(){
  var main=document.querySelector('main');if(!main)return;
  var bar=document.createElement('aside');bar.className='notice demo-session-status';bar.setAttribute('aria-label','静态示例状态');
  var output=document.createElement('span');output.id='demo-session-message';output.setAttribute('role','status');output.setAttribute('aria-live','polite');output.textContent=message||'静态示例将在本浏览器当前会话中保存，未连接业务后台。';
  var button=document.createElement('button');button.type='button';button.className='button';button.textContent='重置示例';button.addEventListener('click',S.reset);
  bar.appendChild(output);bar.appendChild(button);main.insertBefore(bar,main.firstChild);
 });
 ['click','change','submit'].forEach(function(type){document.addEventListener(type,function(){setTimeout(S.save,0);});});
 window.addEventListener('pagehide',S.save);
}());
