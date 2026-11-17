package com.yuzhi.dts.ingestion.service.etl;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.client.ResourceAccessException;

class DeletedModelTaskArtifactCleanupTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final AirflowClient airflow=mock(AirflowClient.class);
    private final AirflowDagService dags=mock(AirflowDagService.class);
    private final AddaxJobService jobs=mock(AddaxJobService.class);
    private final IngestionRuntimeArtifactService artifacts=mock(IngestionRuntimeArtifactService.class);
    private final PlatformInfraClient platform=mock(PlatformInfraClient.class);
    private DeletedModelTaskArtifactCleanup worker() {
        when(jdbc.query(anyString(),org.mockito.ArgumentMatchers.<RowMapper<DeletedModelTaskArtifactCleanup.Work>>any()))
            .thenReturn(List.of(new DeletedModelTaskArtifactCleanup.Work(7,List.of("task7"),List.of("/jobs/task7.json"),"[]","[]")));
        return new DeletedModelTaskArtifactCleanup(jdbc,airflow,dags,jobs,artifacts,mock(IngestionRuntimeControl.class),platform,new ObjectMapper());
    }
    @Test void retainsTransientFailuresThenRemovesOnlyOwnedFilesAndNotifiesTheCatalogOwner() {
        var cleanup=worker();
        doThrow(new ResourceAccessException("offline")).doNothing().when(airflow).deleteDagStrict("task7");
        cleanup.cleanup();
        verify(jdbc,never()).update("delete from ingestion_deleted_task_artifact where task_id=?",7L);
        verify(jdbc).update(contains("attempts=case"),eq(true),eq("offline"),eq(7L));
        verifyNoInteractions(platform);
        cleanup.cleanup();
        verify(jobs).deleteJobIfExists("/jobs/task7.json");
        verify(platform).removeDeletedTaskLineageReceipt(7L);
        verify(jdbc).update("delete from ingestion_deleted_task_artifact where task_id=?",7L);
    }
    @Test void aStillRunningDagWaitsWithoutErasingFilesOrConsumingTheRetryBudget() {
        var cleanup=worker();
        when(airflow.pauseForModelDeletion("task7")).thenReturn(true);
        when(airflow.isQuiescentForOdsMaintenance("task7")).thenReturn(false);
        cleanup.cleanup();
        verifyNoInteractions(dags,jobs,artifacts,platform);
        verify(jdbc).update(contains("WAITING_FOR_RUNNING_TASK"),eq(7L));
        verify(jdbc,never()).update(contains("attempts=case"),anyBoolean(),anyString(),anyLong());
        verify(jdbc,never()).update("delete from ingestion_deleted_task_artifact where task_id=?",7L);
    }
    @Test void oldPlatformRejectionDuringIngestionFirstUpgradeIsRetriedButOtherClientErrorsAreNot() {
        org.assertj.core.api.Assertions.assertThat(DeletedModelTaskArtifactCleanup.transientFailure(
            org.springframework.web.client.HttpClientErrorException.create(org.springframework.http.HttpStatus.UNAUTHORIZED,"Unauthorized",null,null,null))).isTrue();
        org.assertj.core.api.Assertions.assertThat(DeletedModelTaskArtifactCleanup.transientFailure(
            org.springframework.web.client.HttpClientErrorException.create(org.springframework.http.HttpStatus.BAD_REQUEST,"Bad Request",null,null,null))).isFalse();
    }
}
