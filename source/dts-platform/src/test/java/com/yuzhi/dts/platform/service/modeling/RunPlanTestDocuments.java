package com.yuzhi.dts.platform.service.modeling;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
final class RunPlanTestDocuments {
 static ModelRunPlanContract.View approved(Instant now, UUID planId, UUID bindingId, UUID group) {
  return new ModelRunPlanContract.View(UUID.randomUUID(),planId,bindingId,4,"PROD","postgres-primary",
   new ModelRunPlanContract.Target(UUID.randomUUID(),"warehouse","finance","sha256:"+"b".repeat(64)),
   "a".repeat(64),"d".repeat(64),"e".repeat(64),"f".repeat(64),
   new ModelRunPlanContract.Request(4,ModelRunPlanContract.Mode.INITIALIZE,List.of(),null,
    new ModelRunPlanContract.Budget(100,100,BigDecimal.TEN,120,1)),List.of(),List.of(),List.of(),now,now.plusSeconds(900),group);
 }
}
