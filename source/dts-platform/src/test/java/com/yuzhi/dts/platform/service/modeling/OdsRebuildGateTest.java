package com.yuzhi.dts.platform.service.modeling;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.*;
import org.junit.jupiter.api.Test;
class OdsRebuildGateTest {
 @Test void disabledByDefaultRejectsNewJobsBeforeWriterChecksOrWarehouseChanges(){
  var preparation=mock(OdsPreparationService.class);
  var registry=mock(OdsPreparationRepository.class);
  var jobs=mock(OdsRebuildRepository.class);
  var nativeOps=mock(OdsRebuildNativeExecutor.class);
  var writers=mock(OdsIngestionQuiescenceClient.class);
  var service=new OdsRebuildService(preparation,registry,jobs,nativeOps,writers,new ObjectMapper(),mock(AuditService.class));
  var identity=new ModelingIdentityService(mock(AdminDirectoryGateway.class));
  UUID model=UUID.randomUUID();
  when(preparation.inspectForUser("tenant",model)).thenReturn(mock(OdsPreparationService.Preparation.class));
  assertThatThrownBy(()->identity.withIdentity(new ModelingUser("owner","owner","Owner","dept","Dept",
   List.of("ROLE_INST_DATA_OWNER"),true,"GENERAL"),()->service.start("tenant",model,null)))
    .isInstanceOf(ModelReleaseCandidateException.class)
    .satisfies(e->assertThat(((ModelReleaseCandidateException)e).code()).isEqualTo("ODS_REBUILD_DISABLED"));
  verifyNoInteractions(jobs,registry,nativeOps,writers);
 }
 @Test void disabledEntryStillEnforcesInstitutionScopeBeforeReportingItsStatus(){
  var service=new OdsRebuildService(mock(OdsPreparationService.class),mock(OdsPreparationRepository.class),
   mock(OdsRebuildRepository.class),mock(OdsRebuildNativeExecutor.class),mock(OdsIngestionQuiescenceClient.class),
   new ObjectMapper(),mock(AuditService.class));
  var identity=new ModelingIdentityService(mock(AdminDirectoryGateway.class));
  assertThatThrownBy(()->identity.withIdentity(new ModelingUser("author","author","Author","dept","Dept",
   List.of("ROLE_DEPT_DATA_OWNER"),true,"GENERAL"),()->service.start("tenant",UUID.randomUUID(),null)))
    .isInstanceOf(ModelReleaseCandidateException.class)
    .satisfies(e->assertThat(((ModelReleaseCandidateException)e).code()).isEqualTo("ODS_REBUILD_FORBIDDEN"));
 }
}
