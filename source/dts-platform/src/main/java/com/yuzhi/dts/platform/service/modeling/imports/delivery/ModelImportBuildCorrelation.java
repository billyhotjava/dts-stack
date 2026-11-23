package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.QueuedBuildGroup;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Copies a grouping reference; the existing pipeline run remains the build-attempt owner. */
public final class ModelImportBuildCorrelation {
    private ModelImportBuildCorrelation() {}

    public static QueuedBuildGroup attach(JdbcTemplate jdbc, CandidateView candidate, QueuedBuildGroup group) {
        TransactionOperations tx =
            TransactionSynchronizationManager.isActualTransactionActive() || jdbc.getDataSource() == null
                ? TransactionOperations.withoutTransaction()
                : new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.executeWithoutResult(status ->
            jdbc.update("""
                update modeling_pipeline_run run set import_run_id = candidate.import_run_id
                  from modeling_model_release_candidate candidate
                 where candidate.tenant_id = ? and candidate.id = ?
                   and candidate.import_run_id is not null
                   and run.tenant_id = candidate.tenant_id and run.release_candidate_id = candidate.id
                   and run.pipeline_run_group_id = ?
                """, candidate.tenantId(), candidate.id(), group.pipelineRunGroupId())
        );
        return group;
    }
}
