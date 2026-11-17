package com.yuzhi.dts.platform.repository.modeling;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
class ModelStructureQueueAdmissionTest {
 @Test void allQueueEntriesRejectLegacyDataCandidatesBeforeAccessingTheDatabase() {
  var repository=new ModelMaterializationBuildRepository(null,new ObjectMapper(),new ModelMaterializationProperties());
  var candidate=mock(ModelReleaseCandidateContract.CandidateView.class);
  when(candidate.status()).thenReturn(ModelLifecycleContract.DeliveryStatus.BUILDING);
  when(candidate.origin()).thenReturn(ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH);
  assertThatThrownBy(()->repository.createQueuedBuild(candidate,Instant.now()))
   .isInstanceOf(ModelReleaseCandidateException.class).extracting(error->((ModelReleaseCandidateException)error).code()).isEqualTo("MODEL_RUN_PLAN_REQUIRED");
  assertThatThrownBy(()->repository.requireQueuedBuild(candidate))
   .isInstanceOf(ModelReleaseCandidateException.class).extracting(error->((ModelReleaseCandidateException)error).code()).isEqualTo("MODEL_RUN_PLAN_REQUIRED");
 }
}
