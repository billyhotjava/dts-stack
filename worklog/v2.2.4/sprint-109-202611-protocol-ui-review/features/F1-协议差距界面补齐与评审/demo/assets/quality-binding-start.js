(function(){
 'use strict';var B=window.DTS_QUALITY_BINDING;B.ready=window.DTS_MODEL_DELIVERY.ready.then(function(){if(!window.DTS_MODEL_DELIVERY.state.initialized)return;var data=window.DTS_QUALITY_DATA;if(data.bindingNeedsSeed){B.seedRules(window.DTS_MODELING_DATA.deliveryBaselineDetail);data.bindingNeedsSeed=false;window.DTS_SESSION.save();}});
}());
