package com.yuzhi.dts.platform.service.modeling.imports.kit;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/** Streams the checker made by the formal image build; it never assembles a tool at request time. */
@Service
public class ModelImportOfflineCheckerDistribution {
    private final ModelSpecPlanWriteAccessPort plans;
    private final WarehousePlanActorProvider actors;
    private final AuditService audit;
    private final String tenant;
    private final Path archive;

    public ModelImportOfflineCheckerDistribution(ModelSpecPlanWriteAccessPort plans, WarehousePlanActorProvider actors,
        AuditService audit, @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant,
        @Value("${dts.modeling.import.checker-distribution:/app/offline/dts-dbt-check.zip}") String archive) {
        this.plans = plans;
        this.actors = actors;
        this.audit = audit;
        this.tenant = tenant;
        this.archive = Path.of(archive).toAbsolutePath().normalize();
    }

    public Resource download(UUID planId) throws IOException {
        var actor = actors.currentActor();
        String actorId = actor == null ? null : actor.ownerId();
        if (planId == null || actorId == null || !plans.canMaintain(tenant, planId, actorId)) {
            throw new ModelSpecException("MODEL_OFFLINE_KIT_PLAN_NOT_FOUND", "Warehouse plan not found", ModelSpecException.Kind.NOT_FOUND);
        }
        if (!Files.isRegularFile(archive) || !Files.isReadable(archive) || Files.size(archive) > 512L * 1024 * 1024) {
            throw new ModelSpecException("MODEL_OFFLINE_CHECKER_UNAVAILABLE", "此版本的离线校验工具暂不可用，请联系管理员确认交付文件",
                ModelSpecException.Kind.NOT_FOUND);
        }
        audit.auditAction(ModelImportOfflineKitService.EXPORT_ACTION, AuditStage.SUCCESS, planId.toString(),
            Map.of("actor", actorId, "tenantId", tenant, "planId", planId, "exportType", "OFFLINE_CHECKER"));
        return new FileSystemResource(archive);
    }
}
