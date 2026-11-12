package com.yuzhi.dts.platform.web.rest;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.ModelDeliveryStatusQueryService.WorkbenchSummaryView;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.*;
import org.junit.jupiter.api.Test;
class ModelCurrentProgressReadBoundaryTest {
 @Test void onlyAuthorizedRootsReachTheIngestionProjection() {
  var delivery=mock(ModelDeliveryStatusQueryService.class);
  var actors=mock(WarehousePlanActorProvider.class);
  var current=mock(ModelCurrentProgressQueryService.class);
  UUID visible=UUID.randomUUID(),hidden=UUID.randomUUID();
  var authorized=new WorkbenchSummaryView(visible,1,"hash","OK",null,null,"OK",null,List.of());
  var forbidden=new WorkbenchSummaryView(hidden,0,null,"FAILED","MODEL_SPEC_FORBIDDEN",null,"FAILED",null,List.of());
  when(delivery.workbenchSummaries("tenant",null,List.of(visible,hidden),"dev")).thenReturn(List.of(authorized,forbidden));
  var ready=new ModelCurrentProgress(ModelCurrentProgress.State.NOT_READY,"ODS_NOT_INGESTED","尚未接入当前模型表",null,null,List.of(),null);
  when(current.current(eq("tenant"),eq("dev"),anyList())).thenReturn(Map.of(visible,ready));
  var resource=new ModelDeliveryStatusResource(delivery,actors,"tenant",current);
  var rows=resource.workbenchSummaries(new ModelDeliveryStatusResource.WorkbenchSummaryRequest(List.of(visible,hidden),"dev")).getData();
  assertThat(rows.getFirst().progress()).isEqualTo(ready);
  assertThat(rows.getLast().progress().reasonCode()).isEqualTo("MODEL_PROGRESS_READ_FAILED");
  assertThat(rows.getLast().progress().taskId()).isNull();
  verify(current).current(eq("tenant"),eq("dev"),argThat(requests->requests.size()==1 && requests.getFirst().modelSpecId().equals(visible)));
 }
}
