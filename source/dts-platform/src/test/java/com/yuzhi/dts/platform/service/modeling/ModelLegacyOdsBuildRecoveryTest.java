package com.yuzhi.dts.platform.service.modeling;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import java.util.*;
import org.junit.jupiter.api.Test;
/** Legacy reservations stay explicit: a structure request cannot silently cancel another workflow. */
class ModelLegacyOdsBuildRecoveryTest {
 @Test void propagatesLegacyReservationConflictWithoutCancellingHistory() {
  var candidates=mock(ModelReleaseCandidateApplicationService.class);
  var structures=mock(ModelStructureBuildService.class);
  var service=new ModelReleaseProgressService(candidates,mock(ModelSpecApplicationService.class),mock(ModelReleaseProgressRepository.class),structures,mock(ModelCurrentProgressQueryService.class));
  var conflict=new ModelReleaseCandidateException("MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS","历史任务尚未结束",ModelReleaseCandidateException.Kind.CONFLICT);
  when(structures.start(any(),any(),any(),any(),any())).thenThrow(conflict);
  assertThatThrownBy(()->service.build("tenant","actor",UUID.randomUUID(),"request",new ModelReleaseProgressService.BuildCommand("dev",List.of(UUID.randomUUID()),null))).isSameAs(conflict);
  verifyNoInteractions(candidates);
 }
}
