package com.yuzhi.dts.platform.service.modeling.imports.reset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** S106 F5-T03: retiring declared models narrows the import reset scope to the selected dbt models. */
class ModelSpecImportResetSubsetTest {

    private static final UUID PLAN = UUID.randomUUID();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelSpecImportResetService service = new ModelSpecImportResetService(
        jdbc,
        mock(ModelSpecApplicationService.class),
        new ObjectMapper(),
        access
    );

    @Test
    @SuppressWarnings("unchecked")
    void previewOfASubsetCoversOnlyTheSelectedModels() {
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        when(jdbc.query(anyString(), any(RowMapper.class), eq("t"), eq(PLAN), eq("pm"))).thenReturn(
            List.of(row("model.pm.a"), row("model.pm.b"), row("model.pm.c"))
        );

        var whole = service.preview("t", "alice", new ModelSpecImportResetService.ResetScopeRequest(PLAN, "pm"));
        var subset = service.preview(
            "t",
            "alice",
            new ModelSpecImportResetService.ResetScopeRequest(PLAN, "pm", List.of("model.pm.c", "model.pm.a"))
        );

        assertThat(whole.items()).hasSize(3);
        assertThat(subset.items()).extracting(ModelSpecImportResetService.ResetItem::dbtUniqueId).containsExactly("model.pm.a", "model.pm.c");
        assertThat(subset.scopeChecksum()).isNotEqualTo(whole.scopeChecksum());
    }

    @Test
    void rejectsBlankSubsetEntries() {
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);

        assertThatThrownBy(() ->
            service.preview("t", "alice", new ModelSpecImportResetService.ResetScopeRequest(PLAN, "pm", List.of(" ")))
        )
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_RESET_REQUEST_INVALID"));
    }

    private static ModelSpecImportResetService.ScopeRow row(String dbtUniqueId) {
        return new ModelSpecImportResetService.ScopeRow(UUID.randomUUID(), dbtUniqueId, dbtUniqueId, "DRAFT", 1, "c".repeat(64), Set.of());
    }
}
