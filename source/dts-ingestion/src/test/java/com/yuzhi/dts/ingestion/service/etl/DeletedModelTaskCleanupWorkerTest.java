package com.yuzhi.dts.ingestion.service.etl;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.client.ResourceAccessException;

class DeletedModelTaskCleanupWorkerTest {
    private final UUID model=UUID.randomUUID();
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final PlatformInfraClient platform=mock(PlatformInfraClient.class);
    private final DeletedModelTaskPurgeService purge=mock(DeletedModelTaskPurgeService.class);
    private final DeletedModelTaskCleanupWorker worker=new DeletedModelTaskCleanupWorker(jdbc,platform,purge);
    private void pending() {
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<UUID>>any())).thenReturn(List.of(model));
        when(jdbc.queryForObject(anyString(),eq(Boolean.class),eq(model.toString()))).thenReturn(true);
    }
    @Test void aStillExistingModelIsNeverPurged() {
        pending();when(platform.existingModelIds(List.of(model))).thenReturn(Set.of(model));
        worker.cleanupModels();
        verifyNoInteractions(purge);
        verify(jdbc).update(contains("set last_error=?"),eq("MODEL_STILL_EXISTS"),eq(model));
        verify(jdbc,never()).update("delete from ingestion_model_deletion where model_spec_id=?",model);
    }
    @Test void aRunningTaskWaitsThenIsDeletedAutomaticallyAfterTheOwnerConfirmsIdle() throws Exception {
        pending();when(platform.existingModelIds(List.of(model))).thenReturn(Set.of());
        when(purge.deleteWhenIdle(model)).thenReturn(false,true);
        worker.cleanupModels();
        verify(jdbc).update(contains("set last_error=?"),eq("WAITING_FOR_RUNNING_TASK"),eq(model));
        verify(jdbc,never()).update("delete from ingestion_model_deletion where model_spec_id=?",model);
        worker.cleanupModels();
        verify(jdbc).update("delete from ingestion_model_deletion where model_spec_id=?",model);
    }
    @Test void anExistenceCheckOutageIsNeverTreatedAsAMissingModel() {
        pending();when(platform.existingModelIds(List.of(model))).thenThrow(new ResourceAccessException("offline"));
        worker.cleanupModels();
        verifyNoInteractions(purge);
        verify(jdbc).update(contains("attempts=case"),eq(true),eq("offline"),eq(model));
        verify(jdbc,never()).update("delete from ingestion_model_deletion where model_spec_id=?",model);
    }
    @Test void periodicOwnerReconciliationRepairsALostNotification() {
        UUID kept=UUID.randomUUID();
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<UUID>>any(),eq(""))).thenReturn(List.of(model,kept));
        when(platform.existingModelIds(List.of(model,kept))).thenReturn(Set.of(kept));
        worker.reconcileBindings();
        verify(jdbc).update(contains("insert into ingestion_model_deletion"),eq(model));
        verify(jdbc,never()).update(contains("insert into ingestion_model_deletion"),eq(kept));
    }
}
