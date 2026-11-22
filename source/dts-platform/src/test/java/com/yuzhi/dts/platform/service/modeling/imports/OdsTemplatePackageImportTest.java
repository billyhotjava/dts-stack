package com.yuzhi.dts.platform.service.modeling.imports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertCommand;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertResult;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateService;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyCommandCodec;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.CandidateResult;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ResultStatus;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyRepository;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportCandidateTransactionWorker;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OdsTemplatePackageImportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void candidateTransactionWorkerImportsOdsTemplateWithoutCreatingModelSpecOrWarehouseTable() throws Exception {
        ModelSpecApplicationService modelSpecs = mock(ModelSpecApplicationService.class);
        ModelLifecycleService lifecycle = mock(ModelLifecycleService.class);
        ModelingDbtArtifactImportService artifactImports = mock(ModelingDbtArtifactImportService.class);
        ModelSpecImportApplyCommandCodec commandCodec = mock(ModelSpecImportApplyCommandCodec.class);
        ModelSpecImportApplyRepository applyRepo = mock(ModelSpecImportApplyRepository.class);
        OdsTemplateService odsTemplates = mock(OdsTemplateService.class);

        ModelSpecImportCandidateTransactionWorker worker = new ModelSpecImportCandidateTransactionWorker(
            modelSpecs,
            lifecycle,
            artifactImports,
            commandCodec,
            applyRepo
        );
        ReflectionTestUtils.setField(worker, "odsTemplates", odsTemplates);

        UUID planId = UUID.randomUUID();
        UUID domainId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        String evidenceJson = mapper.writeValueAsString(Map.of(
            "odsTemplate", true,
            "packageKey", "finance",
            "tableName", "ods_finance_budget",
            "schemaName", "public",
            "planId", planId.toString(),
            "domainId", domainId.toString(),
            "ownerDept", "DEPT_FIN"
        ));
        String applyPayloadJson = """
            {
              "dbt": {"projectName": "finance", "projectVersion": "1.0", "manifestVersion": "v12", "adapterType": "postgres"},
              "models": [
                {
                  "dbtUniqueId": "model.finance.ods_finance_budget",
                  "name": "ods_finance_budget",
                  "description": "财务预算ODS",
                  "resourcePath": "models/ods/ods_finance_budget.sql",
                  "sql": {
                    "rawSql": "{{ config(materialized='dts_schema_only', alias='ods_finance_budget', dts_ods_landing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}], dts_primary_keys=['id']) }}\\nselect cast(null as bigint) as id where false",
                    "rawSqlChecksum": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "effectiveSql": "{{ config(materialized='dts_schema_only', alias='ods_finance_budget', dts_ods_landing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}], dts_primary_keys=['id']) }}\\nselect cast(null as bigint) as id where false",
                    "effectiveSqlChecksum": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "effectiveSource": "raw"
                  },
                  "materialization": "dts_schema_only",
                  "config": {"materialized": "dts_schema_only", "dts_ods_landing": true},
                  "tags": ["ODS", "finance"],
                  "columns": [{"name": "id", "description": "主键", "dataType": "bigint", "role": "KEY", "tests": ["not_null"]}],
                  "tests": [],
                  "dependencies": []
                }
              ]
            }
            """;

        Candidate candidate = new Candidate(
            "model.finance.ods_finance_budget",
            UUID.randomUUID(),
            1,
            1,
            0,
            null,
            null,
            0,
            null,
            "a".repeat(64),
            "b".repeat(64),
            "CREATE",
            "DBT_BACKED",
            "{}",
            "{}",
            "{}",
            evidenceJson,
            "{}",
            "[]",
            "b".repeat(64),
            List.of()
        );

        UpsertCommand extracted = new UpsertCommand(
            "default", "finance", "public", "ods_finance_budget", "财务预算ODS", "财务预算ODS",
            domainId, "FINANCE", planId, "DEPT_FIN",
            List.of(OdsTemplateColumn.of("id", "主键", "bigint", false, true, true, null, "主键")),
            List.of("id"), List.of("ODS", "finance"), "PACKAGE_IMPORT", null, null, "model.finance.ods_finance_budget", "alice"
        );
        when(odsTemplates.extractCommand(eq("default"), any(), eq("finance"), any(), any(), eq(planId), eq(domainId), eq("DEPT_FIN"), eq("alice")))
            .thenReturn(extracted);
        when(odsTemplates.upsert(extracted)).thenReturn(new UpsertResult(
            new OdsTemplateView(UUID.randomUUID(), "finance:ods_finance_budget", "finance", "public", "ods_finance_budget",
                "财务预算ODS", "财务预算ODS", domainId, "FINANCE", planId, "DEPT_FIN", 1,
                extracted.columns(), extracted.primaryKeys(), extracted.tags(), "PACKAGE_IMPORT", null, null, Instant.now()),
            true, true, null
        ));
        when(applyRepo.recordSuccess(eq("default"), eq(runId), eq(attemptId), eq("owner-token"), any()))
            .thenAnswer(inv -> inv.getArgument(4));

        CandidateResult res = worker.execute(new ModelSpecImportCandidateTransactionWorker.Execution(
            "default", "alice", runId, attemptId, 0, candidate, applyPayloadJson,
            "idem-1", "c".repeat(64), "owner-token", Set.of()
        ));

        assertThat(res.status()).isEqualTo(ResultStatus.CREATED);
        assertThat(res.modelSpecId()).isNull();
        assertThat(res.revision()).isEqualTo(1);
        assertThat(res.artifactCount()).isZero();

        // Must NEVER create a SOURCE/ODS ModelSpec, implementation, or dbt artifact!
        verify(modelSpecs, never()).createImported(any(), any(), any(), any());
        verify(lifecycle, never()).saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(artifactImports, never()).importArtifacts(any());
        verify(odsTemplates).upsert(extracted);
    }
}
