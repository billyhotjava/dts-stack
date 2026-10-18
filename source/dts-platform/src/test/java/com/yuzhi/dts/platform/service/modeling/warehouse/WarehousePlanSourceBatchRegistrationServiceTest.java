package com.yuzhi.dts.platform.service.modeling.warehouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver.AccessContext;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanApplicationService.WarehousePlanException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.ConfirmationStatus;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceAction;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceBindingCommand;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceBindingView;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceInventoryCommand;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceInventoryView;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceLocator;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanSourceBatchRegistrationService.ItemStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class WarehousePlanSourceBatchRegistrationServiceTest {

    private static final UUID PLAN = UUID.randomUUID();
    private static final AccessContext ACCESS = new AccessContext("t", "alice", "dept");

    private final WarehousePlanApplicationService plans = mock(WarehousePlanApplicationService.class);
    private final AuditService audit = mock(AuditService.class);
    private final WarehousePlanSourceBatchRegistrationService service = new WarehousePlanSourceBatchRegistrationService(plans, audit);

    private static SourceBindingView binding(UUID bindingId, SourceType type, UUID table, ConfirmationStatus status) {
        return new SourceBindingView(
            bindingId, type, new SourceLocator(table, null, null, null, null, "public", "t"), table == null ? "x" : table.toString(),
            status, null, "t", null, "v1", SourceReferenceResolver.ResolutionStatus.AVAILABLE, null, null
        );
    }

    private void inventory(int version, List<SourceBindingView> firstPage, List<SourceBindingView> secondPage) {
        int total = firstPage.size() + secondPage.size();
        when(plans.getSources(eq("t"), eq(PLAN), eq(ACCESS), eq(0), anyInt(), eq(false)))
            .thenReturn(new SourceInventoryView(firstPage, null, List.of(), version, null, null, 0, 200, total, secondPage.isEmpty() ? 1 : 2));
        when(plans.getSources(eq("t"), eq(PLAN), eq(ACCESS), eq(1), anyInt(), eq(false)))
            .thenReturn(new SourceInventoryView(secondPage, null, List.of(), version, null, null, 1, 200, total, 2));
    }

    @Test
    void confirmsCandidatesAddsNewTablesKeepsEveryExistingBindingAndSkipsConfirmedOnes() {
        UUID confirmedTable = UUID.randomUUID();
        UUID candidateTable = UUID.randomUUID();
        UUID newTable = UUID.randomUUID();
        UUID confirmedBinding = UUID.randomUUID();
        UUID candidateBinding = UUID.randomUUID();
        UUID otherBinding = UUID.randomUUID();
        inventory(
            7,
            List.of(binding(confirmedBinding, SourceType.CATALOG_TABLE, confirmedTable, ConfirmationStatus.CONFIRMED)),
            List.of(
                binding(candidateBinding, SourceType.CATALOG_TABLE, candidateTable, ConfirmationStatus.CANDIDATE),
                binding(otherBinding, SourceType.CONNECTION_TABLE, null, ConfirmationStatus.EXCLUDED)
            )
        );

        var result = service.register("t", PLAN, List.of(confirmedTable, candidateTable, newTable, candidateTable), ACCESS);

        ArgumentCaptor<SourceInventoryCommand> command = ArgumentCaptor.forClass(SourceInventoryCommand.class);
        verify(plans).saveSources(eq("t"), eq(PLAN), eq(7), command.capture(), eq(ACCESS));
        List<SourceBindingCommand> bindings = command.getValue().bindings();
        assertThat(bindings).hasSize(4);
        assertThat(bindings).extracting(SourceBindingCommand::bindingId).contains(confirmedBinding, candidateBinding, otherBinding);
        assertThat(bindings.stream().filter(item -> candidateBinding.equals(item.bindingId())).findFirst().orElseThrow())
            .extracting(SourceBindingCommand::action, SourceBindingCommand::confirmationStatus)
            .containsExactly(SourceAction.CONFIRM, ConfirmationStatus.CONFIRMED);
        assertThat(bindings.stream().filter(item -> otherBinding.equals(item.bindingId())).findFirst().orElseThrow().confirmationStatus())
            .isEqualTo(ConfirmationStatus.EXCLUDED);
        assertThat(bindings.stream().filter(item -> item.bindingId() == null).findFirst().orElseThrow())
            .satisfies(added -> {
                assertThat(added.sourceType()).isEqualTo(SourceType.CATALOG_TABLE);
                assertThat(added.locator().assetId()).isEqualTo(newTable);
                assertThat(added.confirmationStatus()).isEqualTo(ConfirmationStatus.CONFIRMED);
            });
        assertThat(result.requested()).isEqualTo(3);
        assertThat(result.items()).extracting(item -> item.status()).containsExactly(ItemStatus.ALREADY_CONFIRMED, ItemStatus.REGISTERED, ItemStatus.REGISTERED);
        verify(audit).auditAction(eq(WarehousePlanSourceBatchRegistrationService.AUDIT_ACTION), eq(AuditStage.SUCCESS), eq(PLAN.toString()), any());
    }

    @Test
    void aRejectedChunkIsRetriedTableByTableSoOneBadTableDoesNotBlockTheOthers() {
        UUID good = UUID.randomUUID();
        UUID bad = UUID.randomUUID();
        inventory(3, List.of(), List.of());
        List<Integer> sizes = new ArrayList<>();
        when(plans.saveSources(eq("t"), eq(PLAN), anyInt(), any(), eq(ACCESS))).thenAnswer(invocation -> {
            SourceInventoryCommand command = invocation.getArgument(3);
            sizes.add(command.bindings().size());
            if (command.bindings().stream().anyMatch(item -> item.locator() != null && bad.equals(item.locator().assetId()))) {
                throw new WarehousePlanException("WAREHOUSE_PLAN_SOURCE_NOT_FOUND", "来源不存在或无权访问", null);
            }
            return null;
        });

        var result = service.register("t", PLAN, List.of(good, bad), ACCESS);

        assertThat(sizes).containsExactly(2, 1, 1);
        assertThat(result.registered()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.items().get(1))
            .extracting(item -> item.status(), item -> item.code())
            .containsExactly(ItemStatus.FAILED, "WAREHOUSE_PLAN_SOURCE_NOT_FOUND");
        verify(plans, times(3)).saveSources(eq("t"), eq(PLAN), anyInt(), any(), eq(ACCESS));
        verify(audit).auditAction(eq(WarehousePlanSourceBatchRegistrationService.AUDIT_ACTION), eq(AuditStage.FAIL), eq(PLAN.toString()), any());
    }
}
