package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionRestoreRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Atomic definition-only restore; no implementation, publication, structure or data rollback. */
@Service
public class ModelDefinitionRestoreService {
    public record Command(int sourceRevision, String sourceChecksum, int expectedRevision, String expectedChecksum, String comment) {}
    public record Provenance(UUID modelSpecId, int revision, String checksum, int sourceRevision, String sourceChecksum,
        String actorId, String comment, Instant createdAt) {}
    public record Result(ModelSpecView modelSpec, Provenance restoredFrom) {}
    private final ModelSpecApplicationService models;
    private final ModelDefinitionRestoreRepository history;
    private final AuditService audit;
    private final ModelImplementationMaintenanceService maintenance;

    public ModelDefinitionRestoreService(ModelSpecApplicationService models, ModelDefinitionRestoreRepository history, AuditService audit, ModelImplementationMaintenanceService maintenance) {
        this.models=models;this.history=history;this.audit=audit;this.maintenance=maintenance;
    }

    @Transactional(timeout=30)
    public Result restore(String tenant, String actor, UUID id, Command command) {
        requireCommand(id,command);
        var change=models.restoreHistoricalDefinition(tenant,actor,id,
            new ExpectedVersion(id,command.expectedRevision(),command.expectedChecksum()),
            new ModelRevisionRef(id,command.sourceRevision()),command.sourceChecksum());
        ModelSpecView restored=change.modelSpec();
        if(ModelImplementationMaintenanceService.OFFLINE_DBT.equals(maintenance.maintainedBy(tenant,id))) {
            ModelImplementationMaintenanceService.requireSameFieldStructure(id,change.previous().fields(),restored.fields());
        } else if(maintenance.importedOdsStructure(tenant,id)) {
            ModelImplementationMaintenanceService.requireSameImportedOdsStructure(id,change.previous().fields(),restored.fields());
        }
        Provenance provenance=history.append(tenant,new Provenance(id,restored.revision(),restored.checksum(),
            command.sourceRevision(),command.sourceChecksum(),actor,command.comment()==null?"":command.comment(),restored.updatedAt()));
        var payload=new LinkedHashMap<String,Object>();
        payload.put("actor",actor);payload.put("tenantId",tenant);payload.put("planId",restored.planId());
        payload.put("domainId",restored.domainId());payload.put("modelSpecId",id);payload.put("revision",restored.revision());
        payload.put("checksum",restored.checksum());payload.put("operation","RESTORE_DEFINITION");
        payload.put("restoredFromRevision",provenance.sourceRevision());payload.put("restoredFromChecksum",provenance.sourceChecksum());
        payload.put("comment",provenance.comment());
        audit.auditActionStrict("MODELING_MODEL_SPEC_UPDATE",AuditStage.SUCCESS,id.toString(),payload);
        return new Result(restored,provenance);
    }

    @Transactional(readOnly=true)
    public Provenance provenance(String tenant, UUID id, int revision) {
        ModelSpecView target=models.revision(tenant,new ModelRevisionRef(id,revision));
        Provenance value=history.find(tenant,id,revision).orElse(null);
        if(value==null)return null;
        ModelSpecView source=models.revision(tenant,new ModelRevisionRef(id,value.sourceRevision()));
        if(!Objects.equals(target.checksum(),value.checksum()) || !Objects.equals(source.checksum(),value.sourceChecksum())) {
            throw new ModelSpecException("MODEL_DEFINITION_RESTORE_HISTORY_CONFLICT",
                "恢复来源记录与设计快照不一致，请核对历史记录",ModelSpecException.Kind.CONFLICT);
        }
        return value;
    }

    private static void requireCommand(UUID id,Command command) {
        if(id==null || command==null || command.sourceRevision()<1 || command.expectedRevision()<1 ||
            command.sourceRevision()>command.expectedRevision() || command.expectedRevision()==Integer.MAX_VALUE ||
            command.sourceChecksum()==null || !command.sourceChecksum().matches("[a-f0-9]{64}") ||
            command.expectedChecksum()==null || !command.expectedChecksum().matches("[a-f0-9]{64}") ||
            command.comment()!=null && (command.comment().length()>2000 || command.comment().indexOf('\0')>=0)) {
            throw new ModelSpecException("MODEL_DEFINITION_RESTORE_REQUEST_INVALID",
                "请指定有效的历史修订及校验值、预期当前修订及校验值，说明最多2000字",ModelSpecException.Kind.BAD_REQUEST);
        }
    }
}
