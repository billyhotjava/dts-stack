package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.*;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportDurableStorageQuotaDbTest {
    private ImportDbFixture database;
    private ModelImportDurableJobPayloads payloads;
    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID plan = UUID.randomUUID();
    private final Instant now = Instant.now();

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture(); database.jobs();
        var plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canMaintain(anyString(), eq(plan), anyString())).thenReturn(true);
        payloads = database.transactional(new ModelImportDurableJobPayloads(database.jdbc, mapper, new ModelImportRetentionPolicy(), plans, 1024));
    }
    @AfterEach void tearDown() { if (database != null) database.close(); }

    @Test void quotaUsesTheJsonbRepresentationAndFailedAdmissionDoesNotLeaveARow() {
        var input = mapper.createObjectNode();
        for (int i = 0; i < 95; i++) input.put("k" + i, "");
        assertThatThrownBy(() -> payloads.create("t", "alice", plan, TaskKind.INSPECT, input, null, now)).hasMessageContaining("已满");
        assertThat(database.jdbc.queryForObject("select count(*) from modeling_model_spec_import_preview_job", Integer.class)).isZero();
    }
    @Test void resultExpansionCannotOverflowTenantQuotaAndFailureCanStillBeRecorded() {
        UUID first = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), null, now);
        UUID second = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), null, now);
        UUID firstToken = UUID.randomUUID(), secondToken = UUID.randomUUID();
        assertThat(payloads.claim("t", first, firstToken, now)).isTrue();
        assertThat(payloads.claim("t", second, secondToken, now)).isTrue();
        var result = new Result(UUID.randomUUID(), mapper.createObjectNode().put("columns", "x".repeat(700)));
        payloads.finish("t", first, firstToken, "SUCCEEDED", result, null, null, now);
        assertThatThrownBy(() -> payloads.finish("t", second, secondToken, "SUCCEEDED", result, null, null, now)).hasMessageContaining("已满");
        assertThat(database.jdbc.queryForObject("select status from modeling_model_spec_import_preview_job where id = ?", String.class, second)).isEqualTo("RUNNING");
        payloads.finish("t", second, secondToken, "FAILED", null, "MODEL_IMPORT_JOB_CAPACITY_EXCEEDED", "空间已满", now);
        assertThat(database.jdbc.queryForObject("select input_json is null and result_json is null and status = 'FAILED' from modeling_model_spec_import_preview_job where id = ?", Boolean.class, second)).isTrue();
        // The quota applies per tenant, without blocking an unrelated tenant's inspection.
        assertThat(payloads.create("other", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), new byte[700], now)).isNotNull();
    }
}
