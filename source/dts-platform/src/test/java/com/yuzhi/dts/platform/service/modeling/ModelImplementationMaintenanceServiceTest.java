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

    @Test
    void autoTransfersIfOfflineAndSkipsSilentlyWhenAlreadyPlatformMaintained() {
        when(jdbc.update(anyString(), eq("t"), eq(MODEL))).thenReturn(1, 0);

        assertThat(service.transferToPlatformIfOffline("t", "alice", MODEL, "在线提交 SQL")).isTrue();
        assertThat(service.transferToPlatformIfOffline("t", "alice", MODEL, "在线提交 SQL")).isFalse();

        verify(writeAccess, org.mockito.Mockito.times(2)).requireEdit("t", MODEL, "alice");
        verify(audit, org.mockito.Mockito.times(1)).auditAction(
            eq(ModelImplementationMaintenanceService.TRANSFER_ACTION),
            eq(AuditStage.SUCCESS),
            eq(MODEL.toString()),
            any()
        );
    }

    @Test
    void recognisesOnlyImportedOdsStructuresAsBuiltFromThePackage() {
        var lifecycle = mock(com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "lifecycle", lifecycle);
        var imported = implementation(ModelSpecContract.ImplementationMode.DBT_MANAGED,
            new ModelLifecycleContract.GeneratedInput("DBT", java.util.Map.of("buildMode", "SCHEMA_ONLY")));
        var importedTransform = implementation(ModelSpecContract.ImplementationMode.DBT_MANAGED,
            new ModelLifecycleContract.GeneratedInput("DBT", java.util.Map.of()));
        var designed = implementation(ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            new ModelLifecycleContract.GeneratedInput("SCHEMA_ONLY", java.util.Map.of()));
        when(lifecycle.findImplementation("t", MODEL)).thenReturn(
            java.util.Optional.of(imported), java.util.Optional.of(importedTransform), java.util.Optional.of(designed), java.util.Optional.empty());

        assertThat(service.importedOdsStructure("t", MODEL)).isTrue();
        assertThat(service.importedOdsStructure("t", MODEL)).isFalse();
        assertThat(service.importedOdsStructure("t", MODEL)).isFalse();
        assertThat(service.importedOdsStructure("t", MODEL)).isFalse();
    }

    private static ModelLifecycleContract.ImplementationView implementation(
        ModelSpecContract.ImplementationMode ownership, ModelLifecycleContract.GeneratedInput input) {
        var view = mock(ModelLifecycleContract.ImplementationView.class);
        when(view.ownership()).thenReturn(ownership);
        when(view.inputMode()).thenReturn(ModelLifecycleContract.InputMode.GENERATED);
        when(view.inputs()).thenReturn(List.of(input));
        return view;
    }
}
