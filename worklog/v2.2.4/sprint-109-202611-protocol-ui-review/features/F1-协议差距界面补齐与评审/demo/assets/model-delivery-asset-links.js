(function () {
 'use strict';var G=window.DTS_G;if(!G)return;
 G.fieldsFor=function(asset){return asset&&asset.fields?asset.fields:G.data.fields;};
 G.sourceModelLink=function(asset,snapshot){if(!asset||!asset.modelRef)return '';var ref=asset.modelRef,params=new URLSearchParams({view:'dimensions-workbench',modelSpecId:ref.id,environment:'dev',step:'definition'});if(snapshot){params.set('snapshot','1');params.set('revision',ref.revision);params.set('candidateId',ref.candidateId);}return 'modeling-native.html?'+params.toString();};
 G.sourceModelAction=function(asset){var url=G.sourceModelLink(asset,true);return url?'<a class="button" href="'+G.e(url)+'">在来源功能中查看</a>':'';};
}());
