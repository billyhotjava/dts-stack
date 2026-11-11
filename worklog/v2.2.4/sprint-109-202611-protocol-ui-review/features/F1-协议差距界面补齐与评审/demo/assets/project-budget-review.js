(function () {
 'use strict';
 var root=document.getElementById('project-budget-review');
 if(!root)return;
 var data=window.DTS_PROJECT_BUDGET;
 function number(value){return (value/10000).toLocaleString('zh-CN',{maximumFractionDigits:2});}
 function percent(numerator,denominator){return denominator?(numerator/denominator*100).toFixed(2)+'%':'不适用（分母为零）';}
 function render(){
  var code=document.getElementById('project-budget-filter').value;
  var projects=data.projects.filter(function(project){return !code||project.code===code;});
  var budget=0,contract=0,paid=0;
  document.getElementById('project-budget-rows').innerHTML=projects.map(function(project){
   budget+=project.approvedBudget;contract+=project.contractAmount;paid+=project.paidAmount;
   return '<tr><td>'+project.code+'<br>'+project.name+'</td><td>'+number(project.approvedBudget)+'</td><td>'+number(project.contractAmount)+'</td><td>'+number(project.paidAmount)+'</td><td>'+percent(project.paidAmount,project.approvedBudget)+'</td><td>'+percent(project.paidAmount,project.contractAmount)+'</td><td>'+project.progress+'%</td></tr>';
  }).join('');
  document.getElementById('project-budget-totals').textContent='当前范围：批准预算 '+number(budget)+' 万元 · 合同金额 '+number(contract)+' 万元 · 实际付款 '+number(paid)+' 万元 · 预算执行率 '+percent(paid,budget)+' · 合同支付进度 '+percent(paid,contract);
 }
 document.getElementById('project-budget-filter').addEventListener('change',render);
 render();
}());
