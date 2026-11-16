package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleCommandReceiptRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.EventType;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.LifecycleEventView;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Confirms the identity of a historical model-owned table, independently of data computation and publication. */
@Service
public class ModelStructureConfirmationService {
    public record Command(UUID modelSpecId, ModelStructureChangePlanService.Request preview, String expectedPlanChecksum,
        String idempotencyKey, String comment, boolean ownershipConfirmed) {}
    public record Result(UUID confirmationId, UUID modelSpecId, boolean replayed) {}
    private final ModelStructureChangePlanService plans;
    private final ModelStructureConfirmationCommitService commits;
    private final ModelLifecycleRepository events;
    private final ModelLifecycleCommandReceiptRepository hashes;
    private final ModelSpecApplicationService models;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;

    public ModelStructureConfirmationService(ModelStructureChangePlanService plans, ModelStructureConfirmationCommitService commits,
        ModelLifecycleRepository events, ModelLifecycleCommandReceiptRepository hashes, ModelSpecApplicationService models,
        ModelSpecPlanWriteAccessPort access, ReleaseDutyResolver duties) {
        this.plans=plans; this.commits=commits; this.events=events; this.hashes=hashes; this.models=models; this.access=access; this.duties=duties;
    }

    public Result confirm(String tenant, String actor, UUID planId, Command command) {
        if (command==null || command.modelSpecId()==null || command.preview()==null || !command.ownershipConfirmed()
            || command.expectedPlanChecksum()==null || !command.expectedPlanChecksum().matches("[a-f0-9]{64}")
            || command.idempotencyKey()==null || !command.idempotencyKey().matches("[A-Za-z0-9_.:-]{1,128}")
            || command.comment()==null || command.comment().trim().length()<5 || command.comment().length()>500) {
            throw invalid("请明确确认范围、计划校验值和归属确认依据（5至500字）");
        }
        requireOperator(tenant, actor, planId, access, duties);
        var current=models.get(tenant,command.modelSpecId());
        if (!planId.equals(current.planId())) throw invalid("模型不属于指定规划");
        String payloadHash=hashes.payloadHash(Map.of("actor",actor,"planId",planId,"command",command));
        var replay=events.findEvent(tenant,command.modelSpecId(),EventType.STRUCTURE_CONFIRMATION,command.idempotencyKey());
        if (replay.isPresent()) return receipt(replay.orElseThrow(),payloadHash,true);
        // Warehouse reads complete before the short metadata transaction starts.
        var preview=plans.preview(tenant,actor,planId,command.preview());
        if (!preview.checksum().equals(command.expectedPlanChecksum())) throw stale();
        var entry=preview.entries().stream().filter(item -> item.definition().modelSpecId().equals(command.modelSpecId()))
            .findFirst().orElseThrow(() -> invalid("确认模型不在所选结构计划内"));
        if (!entry.canConfirmOwnership()) throw invalid("只能确认有历史结构记录、实际结构一致且对象未被替换的模型目标");
        return commits.commit(tenant,actor,planId,command,preview,entry,payloadHash);
    }

    static Result receipt(LifecycleEventView event,String payloadHash,boolean replayed) {
        if (!Objects.equals(event.details().get("payloadHash"),payloadHash)) throw new ModelSpecException(
            "MODEL_STRUCTURE_CONFIRMATION_KEY_REUSED","该操作标识已用于不同确认，请重新核对请求",ModelSpecException.Kind.CONFLICT);
        return new Result(event.id(),event.modelSpecId(),replayed);
    }
    static void requireOperator(String tenant,String actor,UUID plan,ModelSpecPlanWriteAccessPort access,ReleaseDutyResolver duties) {
        if (!duties.currentDuties().contains(DeliveryActorRole.RELEASE_OPERATOR) || !access.canMaintain(tenant,plan,actor)) {
            throw new ModelSpecException("MODEL_STRUCTURE_CONFIRMATION_FORBIDDEN","需要结构运行维护权限及规划操作权限",ModelSpecException.Kind.FORBIDDEN);
        }
    }
    static ModelSpecException stale() {
        return new ModelSpecException("MODEL_STRUCTURE_CONFIRMATION_STALE","结构或版本事实已变化，请重新预览后确认",ModelSpecException.Kind.CONFLICT);
    }
    static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_STRUCTURE_CONFIRMATION_INVALID",message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
