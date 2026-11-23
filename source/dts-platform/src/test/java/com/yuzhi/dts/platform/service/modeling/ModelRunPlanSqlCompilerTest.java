package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunPlanSqlCompilerTest {
    private final UUID source=UUID.randomUUID(),model=UUID.randomUUID();
    private final InputFact input=new InputFact(source,"v1",7,11,"batch-11",5,"ods","payments",UUID.randomUUID().toString(),null,Instant.EPOCH);
    private final Request request=new Request(1,Mode.TRIAL,List.of(new SourceBatch(source,"v1",7,"batch-11",11,null)),
        new DateRange("event_date",LocalDate.of(2026,11,1),LocalDate.of(2026,12,1)),new Budget(100,100,new BigDecimal("10000"),30,1));
    private CandidateArtifactEntry entry(String sql) {
        return new CandidateArtifactEntry(model,1,"a".repeat(64),1,"b".repeat(64),"model.dts.payments",
            List.of(new CandidateArtifact("models/payments.sql",ModelRunPlanSqlCompiler.sha256(sql),sql,"MODEL","table")));
    }
    @Test void staticSourcesUseOnlyTheChosenCommittedBatch() {
        var query=ModelRunPlanSqlCompiler.compile(List.of(entry("select event_date from {{ source('ods','payments') }}")),List.of(input),request).getFirst();
        assertThat(query.sql()).contains("\"_dts_task_id\"::text='7'","\"_dts_batch_id\"::text='batch-11'","date '2026-11-01'","date '2026-12-01'");
    }
    @Test void undeclaredReadsAndDynamicTemplatesDoNotEnterTheExecutor() {
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(List.of(entry("select * from secret.payments")),List.of(input),request))
            .isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(List.of(entry("{% if execute %} select 1 {% endif %}")),List.of(input),request))
            .isInstanceOf(ModelSpecException.class);
    }
    @Test void missingModelReferencesDoNotFallBackToTheMutableWorkspace() {
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(List.of(entry("select * from {{ ref('unplanned') }}")),List.of(input),request))
            .isInstanceOf(ModelSpecException.class);
    }
    @Test void externalReferencesUseAnExplicitModelAndDataVersion() {
        var pin=new OperationalModelDependencies.Pin(UUID.randomUUID(),2,"c".repeat(64),3,"d".repeat(64),"model.dts.dim_customer");
        var upstream=new UpstreamInput(pin,UUID.randomUUID(),"e".repeat(64),"warehouse","dwd","dim_customer",5,Instant.EPOCH);
        var query=ModelRunPlanSqlCompiler.compile(List.of(entry("select event_date from {{ ref('dim_customer') }}")),List.of(),
            new Request(1,Mode.TRIAL,List.of(),request.outputRange(),request.budget()),Map.of(),List.of(upstream)).getFirst();
        assertThat(query.sql()).contains("\"dwd\".\"dim_customer\"").doesNotContain("ref(");
    }

    @Test void migratedOdsRefsUseTheCommittedBatchAndPreserveUpstreamQueryShape() {
        String root = "select event_date from {{ ref('staged_payments') }}";
        String stage = """
            select event_date, count(*) as payment_count, row_number() over (order by event_date) as rank
            from {{ ref('ods_payments') }} group by event_date
            """;
        var templateInput = new InputFact(source, "v1", 7, 11, "batch-11", 5, "ods", "ods_payments",
            input.dataSourceId(), null, Instant.EPOCH);
        var candidate = new CandidateArtifactEntry(model, 1, "a".repeat(64), 1, "b".repeat(64), "model.dts.payments", List.of(
            new CandidateArtifact("models/payments.sql", ModelRunPlanSqlCompiler.sha256(root), root, "MODEL", "table"),
            new CandidateArtifact("models/staged_payments.sql", ModelRunPlanSqlCompiler.sha256(stage), stage, "EPHEMERAL", "ephemeral"),
            OdsPhysicalReferenceBridge.renderArtifact("ods", "ods_payments")
        ));

        var query = ModelRunPlanSqlCompiler.compile(List.of(candidate), List.of(templateInput), request, Map.of(), List.of(),
            Map.of("ods_payments", templateInput)).getFirst();

        assertThat(query.sql()).contains("\"ods\".\"ods_payments\"", "\"_dts_task_id\"::text='7'", "\"_dts_batch_id\"::text='batch-11'")
            .doesNotContain("ref(");
        assertThat(query.aggregates()).isTrue();
        assertThat(query.analytics()).isTrue();
    }

    @Test void migratedOdsRefsRequireTheExactChosenBatch() {
        var alteredInput = new InputFact(source, "v1", 7, 12, "batch-12", 5, "ods", "payments",
            input.dataSourceId(), null, Instant.EPOCH);

        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(
            List.of(entry("select event_date from {{ ref('ods_payments') }}")), List.of(alteredInput), request,
            Map.of(), List.of(), Map.of("ods_payments", alteredInput)
        )).isInstanceOf(ModelSpecException.class).hasMessageContaining("缺少输入批次范围");
    }

    @Test void migratedOdsRefsCannotReplaceAnAuthoredModel() {
        assertThatThrownBy(() -> ModelRunPlanSqlCompiler.compile(
            List.of(entry("select 1")), List.of(input), request, Map.of(), List.of(), Map.of("payments", input)
        )).isInstanceOf(ModelSpecException.class).hasMessageContaining("迁移来源与加工节点名称冲突");
    }

    @Test void tableSnapshotReadsWholePhysicalRelationWithoutSingleBatchFilter() {
        String digest = "c".repeat(32);
        String snapshotId = "table-snapshot:v1:" + "d".repeat(32);
        var snapshotFact = new InputFact(source, "v1", 0, 0, snapshotId, 15, "ods", "payments",
            input.dataSourceId(), null, Instant.EPOCH, InputCoverage.UNSPECIFIED, 42L, InputScope.TABLE_SNAPSHOT, digest);
        var snapshotRequest = new Request(1, Mode.INITIALIZE,
            List.of(new SourceBatch(source, "v1", 0, snapshotId, 0, null, InputScope.TABLE_SNAPSHOT, 42L, digest)),
            null, request.budget());
        var query = ModelRunPlanSqlCompiler.compile(
            List.of(entry("select event_date from {{ source('ods','payments') }}")),
            List.of(snapshotFact), snapshotRequest
        ).getFirst();
        assertThat(query.sql()).contains("\"ods\".\"payments\"").doesNotContain("_dts_task_id").doesNotContain("_dts_batch_id");
    }
}
