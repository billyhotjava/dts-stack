(function(){
  var M=window.DTS_M;if(!M)return;var ui=window.DTS_UI;
  document.addEventListener('click',function(event){
    if(!event.target.closest('[data-review-info]'))return;event.stopImmediatePropagation();
    var meta=M.meta(),aliases=M.view.indexOf('standards-')===0?['standards']:M.view.indexOf('metrics-')===0?['metrics']:M.view.indexOf('dimensions-')===0||M.view.indexOf('graphs-')===0||M.view.indexOf('tools-')===0?['modeling','model-editor']:['modeling','model-editor','metrics','standards'];
    var items=window.DTS_DEMO.items.filter(function(item){return item.pages.some(function(page){return aliases.indexOf(page)>=0;});});
    ui.drawer('界面评审说明',M.kv([['当前入口',meta.route],['实际路由',meta.canonical_route],['源码依据',meta.component],['范围','现有完整页面与缺失内容的静态稿']])+M.panel('关联任务 · '+items.length+'项',items.map(function(item){return '<p><strong>'+M.e(item.id+' · '+item.title)+'</strong><br><small>'+M.e(item.ref)+'</small> <a target="_blank" rel="noopener" href="'+M.e(item.url)+'">'+M.e(item.jira)+'</a></p>';}).join(''))+'<p>关联项表示宿主能力范围，不代表每个子视图都承接全部条款。</p><label for="m-review-note">记录本页评审意见</label><textarea id="m-review-note" aria-label="本页评审意见"></textarea>'+M.note,'<button data-close-drawer>关闭</button><button data-m-action="modeling-review-download">下载本页意见</button>',true);
  },true);
  M.actions['modeling-review-download']=function(){ui.download('数据建模-'+M.meta().title+'-评审意见.json',JSON.stringify({example:true,route:M.meta().route,component:M.meta().component,note:document.querySelector('#m-review-note').value},null,2),'application/json');};
}());
