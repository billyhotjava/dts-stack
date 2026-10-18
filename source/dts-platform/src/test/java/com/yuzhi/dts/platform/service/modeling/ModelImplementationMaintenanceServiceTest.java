package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelImplementationMaintenanceServiceTest {

    private static final UUID MODEL = UUID.randomUUID();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AuditService audit = mock(AuditService.class);
    private final ModelSpecPlanWriteAccessPort writeAccess = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelImplementationMaintenanceService service = new ModelImplementationMaintenanceService(jdbc, audit, writeAccess);

    @Test
    void rejectsPlatformEditsOfOfflineMaintainedModelsWithGuidance() {
        when(jdbc.queryForList(anyString(), eq(String.class), eq("t"), eq(MODEL))).thenReturn(List.of("OFFLINE_DBT"));

        assertThatThrownBy(() -> service.requirePlatformMaintained("t", MODEL))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> {
                assertThat(error.code()).isEqualTo("MODEL_OFFLINE_MAINTAINED");
                assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
            })
            .hasMessageContaining("转为平台维护");
    }

    @Test
    void offlineFieldNamesMayBeReorderedButNotAddedRemovedOrRenamed() {
        ModelImplementationMaintenanceService.requireSameFieldNames(MODEL, List.of("a", "b"), List.of("b", "a"));

        assertThatThrownBy(() -> ModelImplementationMaintenanceService.requireSameFieldNames(MODEL, List.of("a", "b"), List.of("a", "c")))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> {
                assertThat(error.code()).isEqualTo("MODEL_OFFLINE_FIELDS_MAINTAINED");
                assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT);
                assertThat(error.details()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).containsEntry("addedFields", java.util.Set.of("c")).containsEntry("removedFields", java.util.Set.of("b"));
            })
            .hasMessageContaining("重新导入");
    }

    @Test
    void allowsPlatformMaintainedModelsAndModelsWithoutImplementation() {
        when(jdbc.queryForList(anyString(), eq(String.class), eq("t"), eq(MODEL))).thenReturn(List.of("PLATFORM"), List.of());

        service.requirePlatformMaintained("t", MODEL);
        assertThat(service.maintainedBy("t", MODEL)).isEqualTo("PLATFORM");
    }

    @Test
    void transfersOnlyWithAReasonAndEditRightsAndAuditsTheTransfer() {
        when(jdbc.update(anyString(), eq("t"), eq(MODEL))).thenReturn(1);

        assertThatThrownBy(() -> service.transferToPlatform("t", "alice", MODEL, " "))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.code()).isEqualTo("MODEL_MAINTENANCE_TRANSFER_REASON_REQUIRED"));

        assertThat(service.transferToPlatform("t", "alice", MODEL, "需在平台内修复紧急缺陷")).isEqualTo("PLATFORM");

        // Authorisation is checked before input validation, so both calls reached it.
        verify(writeAccess, org.mockito.Mockito.times(2)).requireEdit("t", MODEL, "alice");
        verify(audit).auditAction(eq(ModelImplementationMaintenanceService.TRANSFER_ACTION), eq(AuditStage.SUCCESS), eq(MODEL.toString()), any());
    }

    @Test
    void refusesTransferWithoutEditRightsOrWhenNotOffline() {
        doThrow(new ModelSpecException("MODEL_SPEC_FORBIDDEN", "no", ModelSpecException.Kind.FORBIDDEN))
            .when(writeAccess)
            .requireEdit("t", MODEL, "mallory");

        assertThatThrownBy(() -> service.transferToPlatform("t", "mallory", MODEL, "reason")).isInstanceOf(ModelSpecException.class);
        verify(jdbc, never()).update(anyString(), eq("t"), eq(MODEL));

        when(jdbc.update(anyString(), eq("t"), eq(MODEL))).thenReturn(0);
        assertThatThrownBy(() -> service.transferToPlatform("t", "alice", MODEL, "reason"))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.code()).isEqualTo("MODEL_MAINTENANCE_TRANSFER_NOT_APPLICABLE"));
    }
}
