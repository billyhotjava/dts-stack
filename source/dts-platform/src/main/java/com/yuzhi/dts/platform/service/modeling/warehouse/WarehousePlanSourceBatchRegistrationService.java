package com.yuzhi.dts.platform.service.modeling.warehouse;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Registers and confirms many catalog tables as sources of a plan at once (S106 F3-T02).
 *
 * <p>Every change goes through {@link WarehousePlanApplicationService#saveSources}, so asset visibility, modeling
 * scope and version checks are exactly those of the single-source dialog. That save replaces the whole inventory
 * and requires every existing binding to be carried, so each step re-reads all pages first. Tables are applied in
 * chunks; a rejected chunk is retried table by table so one bad table never blocks the others. Tables already
 * confirmed are left alone, which makes a repeated submission a no-op.
 */
@Service
public class WarehousePlanSourceBatchRegistrationService {

    public static final String AUDIT_ACTION = "MODELING_SOURCE_BATCH_REGISTER";
    static final int MAX_TABLES = 1_000;
    static final int CHUNK_SIZE = 50;
    private static final int PAGE_SIZE = 200;

    public enum ItemStatus {
        REGISTERED,
        ALREADY_CONFIRMED,
        FAILED,
    }

    public record ItemResult(UUID tableId, ItemStatus status, UUID bindingId, String code, String message) {}

    public record BatchResult(int requested, int registered, int alreadyConfirmed, int failed, List<ItemResult> items, List<SourceBindingView> bindings) {}

    private final WarehousePlanApplicationService plans;
    private final AuditService auditService;

    public WarehousePlanSourceBatchRegistrationService(WarehousePlanApplicationService plans, AuditService auditService) {
        this.plans = plans;
        this.auditService = auditService;
    }

    public BatchResult register(String tenantId, UUID planId, List<UUID> tableIds, AccessContext access) {
        List<UUID> requested = new ArrayList<>(new LinkedHashSet<>(tableIds == null ? List.<UUID>of() : tableIds.stream().filter(Objects::nonNull).toList()));
        if (requested.isEmpty() || requested.size() > MAX_TABLES) {
            throw new WarehousePlanException(
                "WAREHOUSE_PLAN_SOURCE_BATCH_INVALID",
                "Between 1 and " + MAX_TABLES + " catalog tables are required",
                null,
                WarehousePlanContract.EditUnit.SOURCES
            );
        }
        Map<UUID, ItemResult> results = new LinkedHashMap<>();
        for (int start = 0; start < requested.size(); start += CHUNK_SIZE) {
            List<UUID> chunk = requested.subList(start, Math.min(requested.size(), start + CHUNK_SIZE));
            try {
                results.putAll(apply(tenantId, planId, chunk, access));
            } catch (RuntimeException chunkFailure) {
                for (UUID tableId : chunk) {
                    try {
                        results.putAll(apply(tenantId, planId, List.of(tableId), access));
                    } catch (RuntimeException failure) {
                        results.put(tableId, failed(tableId, failure));
                    }
                }
            }
        }
        List<SourceBindingView> bindings = allBindings(tenantId, planId, access).bindings();
        Map<UUID, UUID> bindingByTable = bindingsByTable(bindings);
        List<ItemResult> items = requested.stream()
            .map(tableId -> {
                ItemResult result = results.get(tableId);
                return result.status() == ItemStatus.FAILED
                    ? result
                    : new ItemResult(tableId, result.status(), bindingByTable.get(tableId), null, null);
            })
            .toList();
        int registered = (int) items.stream().filter(item -> item.status() == ItemStatus.REGISTERED).count();
        int already = (int) items.stream().filter(item -> item.status() == ItemStatus.ALREADY_CONFIRMED).count();
        int failed = items.size() - registered - already;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", access.actorId());
        payload.put("planId", planId);
        payload.put("requested", requested.size());
        payload.put("registered", registered);
        payload.put("alreadyConfirmed", already);
        payload.put("failed", failed);
        payload.put("tables", items.stream().map(item -> item.tableId() + ":" + item.status()).toList());
        auditService.auditAction(AUDIT_ACTION, failed == 0 ? AuditStage.SUCCESS : AuditStage.FAIL, planId.toString(), payload);
        return new BatchResult(requested.size(), registered, already, failed, items, bindings);
    }

    /** One save that carries every existing binding and confirms or adds the chunk's tables. */
    private Map<UUID, ItemResult> apply(String tenantId, UUID planId, List<UUID> tableIds, AccessContext access) {
        Inventory inventory = allBindings(tenantId, planId, access);
        Map<UUID, SourceBindingView> existingByTable = new LinkedHashMap<>();
        for (SourceBindingView binding : inventory.bindings()) {
            UUID table = tableOf(binding);
            if (table != null) existingByTable.putIfAbsent(table, binding);
        }
        Map<UUID, ItemResult> results = new LinkedHashMap<>();
        Map<UUID, SourceBindingCommand> confirmations = new LinkedHashMap<>();
        List<SourceBindingCommand> additions = new ArrayList<>();
        for (UUID tableId : tableIds) {
            SourceBindingView existing = existingByTable.get(tableId);
            if (existing != null && existing.confirmationStatus() == ConfirmationStatus.CONFIRMED) {
                results.put(tableId, new ItemResult(tableId, ItemStatus.ALREADY_CONFIRMED, existing.bindingId(), null, null));
            } else if (existing != null) {
                confirmations.put(
                    existing.bindingId(),
                    new SourceBindingCommand(existing.bindingId(), null, null, ConfirmationStatus.CONFIRMED, null, SourceAction.CONFIRM, null, null)
                );
                results.put(tableId, new ItemResult(tableId, ItemStatus.REGISTERED, existing.bindingId(), null, null));
            } else {
                additions.add(
                    new SourceBindingCommand(
                        null,
                        SourceType.CATALOG_TABLE,
                        new SourceLocator(tableId, null, null, null, null, null, null),
                        ConfirmationStatus.CONFIRMED,
                        null
                    )
                );
                results.put(tableId, new ItemResult(tableId, ItemStatus.REGISTERED, null, null, null));
            }
        }
        if (confirmations.isEmpty() && additions.isEmpty()) return results;
        List<SourceBindingCommand> commands = new ArrayList<>();
        for (SourceBindingView binding : inventory.bindings()) {
            commands.add(
                confirmations.getOrDefault(
                    binding.bindingId(),
                    new SourceBindingCommand(binding.bindingId(), null, null, binding.confirmationStatus(), binding.exclusionReason())
                )
            );
        }
        commands.addAll(additions);
        plans.saveSources(tenantId, planId, inventory.version(), new SourceInventoryCommand(commands), access);
        return results;
    }

    private record Inventory(int version, List<SourceBindingView> bindings) {}

    private Inventory allBindings(String tenantId, UUID planId, AccessContext access) {
        List<SourceBindingView> bindings = new ArrayList<>();
        Integer version = null;
        for (int page = 0; ; page++) {
            SourceInventoryView view = plans.getSources(tenantId, planId, access, page, PAGE_SIZE, false);
            if (version == null) version = view.version();
            else if (version != view.version()) throw new WarehousePlanException(
                "WAREHOUSE_PLAN_SOURCE_VERSION_CHANGED",
                "The source inventory changed while it was being read",
                view.version(),
                WarehousePlanContract.EditUnit.SOURCES
            );
            bindings.addAll(view.bindings());
            if (page + 1 >= view.totalPages()) break;
        }
        return new Inventory(version, List.copyOf(bindings));
    }

    private static Map<UUID, UUID> bindingsByTable(List<SourceBindingView> bindings) {
        Map<UUID, UUID> result = new LinkedHashMap<>();
        for (SourceBindingView binding : bindings) {
            UUID table = tableOf(binding);
            if (table != null) result.putIfAbsent(table, binding.bindingId());
        }
        return result;
    }

    private static UUID tableOf(SourceBindingView binding) {
        if (binding.sourceType() != SourceType.CATALOG_TABLE) return null;
        if (binding.locator() != null && binding.locator().assetId() != null) return binding.locator().assetId();
        try {
            return binding.sourceId() == null ? null : UUID.fromString(binding.sourceId());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static ItemResult failed(UUID tableId, RuntimeException failure) {
        String code = failure instanceof WarehousePlanException plan ? plan.code() : "WAREHOUSE_PLAN_SOURCE_BATCH_ITEM_FAILED";
        String message = failure instanceof WarehousePlanException
            ? failure.getMessage()
            : "该来源未能登记，请在来源清单中单独登记以查看原因";
        return new ItemResult(tableId, ItemStatus.FAILED, null, code, message);
    }
}
