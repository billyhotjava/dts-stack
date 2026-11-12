(function(){
  if(new URLSearchParams(location.search).get('embedded')!=='1')return;
  document.documentElement.classList.add('s109-embedded');
  var style=document.createElement('style');style.textContent='.s109-embedded .sidebar,.s109-embedded .topbar,.s109-embedded .review-bar,.s109-embedded .breadcrumbs,.s109-embedded .page-head,.s109-embedded .example-footnote,.s109-embedded [data-modeling-subview]{display:none!important}.s109-embedded .main,.s109-embedded .main-shell,.s109-embedded .app-main,.s109-embedded .content{margin-left:0!important;padding:16px!important;width:100%!important}.s109-embedded body{min-width:0}.s109-embedded .m-embedded{height:1000px}.s109-embedded .workbench-flow>.toolbar,.s109-embedded .workbench-flow>.tabs{display:none!important}.s109-embedded .workbench-flow{padding:0;border:0;box-shadow:none}';document.head.appendChild(style);if(window.DTS_DEMO.page==='standards'){var documentStyle=document.createElement('style');documentStyle.textContent='.s109-embedded .tabs{display:none!important}';document.head.appendChild(documentStyle);}
  var restored=false;
  window.addEventListener('message',function(event){
    if(event.source!==window.parent||!event.data||event.data.type!=='s109-review-state')return;
    var payload=event.data,state=payload.operatorState,canvas=document.querySelector('#operator-canvas');
    if(state&&canvas&&!restored){
      canvas.querySelectorAll('.flow-node').forEach(function(node){node.remove();});
      state.nodes.forEach(function(item){var node=document.createElement('div');node.className='flow-node'+(item.selected?' selected':'');node.dataset.node=item.kind;if(item.configuration)node.dataset.configuration=item.configuration;var strong=document.createElement('strong'),small=document.createElement('small');strong.textContent=item.label;small.textContent=item.caption;node.appendChild(strong);node.appendChild(small);canvas.appendChild(node);});
      var selected=canvas.querySelector('.flow-node.selected')||canvas.querySelector('.flow-node');if(selected)selected.click();
      document.querySelectorAll('.operator-config [name]').forEach(function(input){if(Object.prototype.hasOwnProperty.call(state.inputs,input.name))input.value=state.inputs[input.name];});restored=true;
    }
    var select=document.querySelector('#review-state');if(select){select.value=payload.locked?'disabled':'default';select.dispatchEvent(new Event('change',{bubbles:true}));}
  });
  function publishOperatorState(dirty){
    var canvas=document.querySelector('#operator-canvas');if(!canvas)return;
    var inputs={};document.querySelectorAll('.operator-config [name]').forEach(function(input){inputs[input.name]=input.value;});
    window.parent.postMessage({type:'s109-operator-state',dirty:dirty,state:{nodes:Array.from(canvas.querySelectorAll('.flow-node')).map(function(node){return {kind:node.dataset.node,label:node.querySelector('strong').textContent,caption:node.querySelector('small').textContent,configuration:node.dataset.configuration||'',selected:node.classList.contains('selected')};}),inputs:inputs}},'*');
  }
  document.addEventListener('click',function(event){if(event.target.closest('[data-apply-operator],[data-add-operator],.flow-node'))publishOperatorState(Boolean(event.target.closest('[data-apply-operator],[data-add-operator]')));});
  document.addEventListener('input',function(event){if(event.target.closest('.operator-config'))publishOperatorState(true);});
  document.querySelectorAll('a').forEach(function(a){a.target='_top';});
}());
