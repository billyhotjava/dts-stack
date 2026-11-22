package com.yuzhi.dts.ingestion.security;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;
import org.springframework.util.StringUtils;

/**
 * Cross-department masking rules for target inspection and runtime target-conflict messages.
 */
public final class DepartmentVisibilitySupport {

    public static final String SNAPSHOT_ERROR_KIND = "errorMessageKind";
    public static final String KIND_WAITING_TARGET = "WAITING_TARGET";
    public static final String KIND_TIMEOUT_TARGET = "TIMEOUT_TARGET";

    private DepartmentVisibilitySupport() {}

    public record MaskedTaskIdentity(String taskName, String displayLabel, boolean crossDepartment) {}

    public static boolean canViewDepartment(String ownerDept, boolean globalVisibility, String viewerDept) {
        if (globalVisibility) {
            return true;
        }
        if (!StringUtils.hasText(ownerDept)) {
            return true;
        }
        return StringUtils.hasText(viewerDept) && ownerDept.trim().equalsIgnoreCase(viewerDept.trim());
    }

    public static MaskedTaskIdentity maskTask(Long taskId, String taskName, String ownerDept) {
        return maskTask(
            taskId,
            taskName,
            ownerDept,
            SecurityUtils.hasGlobalDataVisibility(),
            SecurityUtils.getCurrentUserDepartment().orElse(null)
        );
    }

    public static MaskedTaskIdentity maskTask(
        Long taskId,
        String taskName,
        String ownerDept,
        boolean globalVisibility,
        String viewerDept
    ) {
        String idSuffix = taskId == null ? "" : "#" + taskId;
        if (!canViewDepartment(ownerDept, globalVisibility, viewerDept)) {
            return new MaskedTaskIdentity(null, "其他部门任务 " + idSuffix, true);
        }
        String visibleName = StringUtils.hasText(taskName) ? taskName.trim() : ("任务 " + idSuffix).trim();
        return new MaskedTaskIdentity(visibleName, visibleName, false);
    }

    public static String formatActiveTargetConflict(
        String qualifiedTarget,
        Long taskId,
        String taskName,
        String ownerDept,
        Long executionId
    ) {
        return formatActiveTargetConflict(
            qualifiedTarget,
            null,
            taskId,
            taskName,
            ownerDept,
            executionId,
            SecurityUtils.hasGlobalDataVisibility(),
            SecurityUtils.getCurrentUserDepartment().orElse(null)
        );
    }

    public static String formatActiveTargetConflict(
        String qualifiedTarget,
        Long requestingTaskId,
        Long taskId,
        String taskName,
        String ownerDept,
        Long executionId
    ) {
        return formatActiveTargetConflict(
            qualifiedTarget,
            requestingTaskId,
            taskId,
            taskName,
            ownerDept,
            executionId,
            SecurityUtils.hasGlobalDataVisibility(),
            SecurityUtils.getCurrentUserDepartment().orElse(null)
        );
    }

    public static String formatActiveTargetConflict(
        String qualifiedTarget,
        Long taskId,
        String taskName,
        String ownerDept,
        Long executionId,
        boolean globalVisibility,
        String viewerDept
    ) {
        return formatActiveTargetConflict(
            qualifiedTarget,
            null,
            taskId,
            taskName,
            ownerDept,
            executionId,
            globalVisibility,
            viewerDept
        );
    }

    public static String formatActiveTargetConflict(
        String qualifiedTarget,
        Long requestingTaskId,
        Long taskId,
        String taskName,
        String ownerDept,
        Long executionId,
        boolean globalVisibility,
        String viewerDept
    ) {
        String target = StringUtils.hasText(qualifiedTarget) ? qualifiedTarget : "目标表";
        String execPart = executionId == null ? "" : "，执行 #" + executionId;
        if (requestingTaskId != null && Objects.equals(requestingTaskId, taskId)) {
            return "INGESTION_SHARED_TARGET_ACTIVE：目标表 "
                + target
                + " 正由本任务（#"
                + taskId
                + execPart
                + "）写入，请等该执行结束后重试";
        }
        MaskedTaskIdentity identity = maskTask(taskId, taskName, ownerDept, globalVisibility, viewerDept);
        if (identity.crossDepartment()) {
            String ref = taskId == null ? "其他部门任务" : "其他部门任务 #" + taskId;
            return "INGESTION_SHARED_TARGET_ACTIVE：目标表 "
                + target
                + " 正由"
                + ref
                + (executionId == null ? "" : "（执行 #" + executionId + "）")
                + "写入，请等该执行结束后重试";
        }
        String taskRef = taskId == null ? "" : "#" + taskId;
        String bracket = (taskRef.isEmpty() && execPart.isEmpty())
            ? ""
            : "（" + taskRef + execPart + "）";
        return "INGESTION_SHARED_TARGET_ACTIVE：目标表 "
            + target
            + " 正由任务“"
            + identity.displayLabel()
            + "”"
            + bracket
            + "写入，请等该执行结束后重试";
    }

    /** Department-neutral conflict string safe for persisting in DB without leaking cross-department task names. */
    public static String formatNeutralActiveTargetConflict(
        String qualifiedTarget,
        Long requestingTaskId,
        Long blockerTaskId,
        Long blockerExecutionId
    ) {
        String target = StringUtils.hasText(qualifiedTarget) ? qualifiedTarget : "目标表";
        if (requestingTaskId != null && Objects.equals(requestingTaskId, blockerTaskId)) {
            String execPart = blockerExecutionId == null ? "" : "，执行 #" + blockerExecutionId;
            return "INGESTION_SHARED_TARGET_ACTIVE：目标表 "
                + target
                + " 正由本任务（#"
                + blockerTaskId
                + execPart
                + "）写入，请等该执行结束后重试";
        }
        String ref = blockerTaskId == null ? "前序任务" : "任务 #" + blockerTaskId;
        String execBracket = blockerExecutionId == null ? "" : "（执行 #" + blockerExecutionId + "）";
        return "INGESTION_SHARED_TARGET_ACTIVE：目标表 " + target + " 正由" + ref + execBracket + "写入，请等该执行结束后重试";
    }

    public static String formatTargetWaitTimeout(
        String qualifiedTarget,
        Long requestingTaskId,
        Long blockerTaskId,
        String blockerTaskName,
        String blockerOwnerDept,
        Long blockerExecutionId,
        boolean globalVisibility,
        String viewerDept
    ) {
        String target = StringUtils.hasText(qualifiedTarget) ? qualifiedTarget : "目标表";
        if (blockerTaskId == null && !StringUtils.hasText(blockerTaskName)) {
            return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 " + target + " 释放超过配置时限，本次执行未启动";
        }
        String execPart = blockerExecutionId == null ? "" : "（执行 #" + blockerExecutionId + "）";
        if (requestingTaskId != null && Objects.equals(requestingTaskId, blockerTaskId)) {
            return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 "
                + target
                + " 上本任务前序执行（#"
                + blockerTaskId
                + (blockerExecutionId == null ? "" : "，执行 #" + blockerExecutionId)
                + "）释放超过配置时限，本次执行未启动";
        }
        MaskedTaskIdentity masked = maskTask(blockerTaskId, blockerTaskName, blockerOwnerDept, globalVisibility, viewerDept);
        String ownerDesc = masked.crossDepartment()
            ? masked.displayLabel()
            : "任务“" + masked.displayLabel() + "”（#" + blockerTaskId + "）";
        return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 " + target + " 上前序" + ownerDesc + execPart + "释放超过配置时限，本次执行未启动";
    }

    /** Department-neutral timeout string safe for persisting in DB without leaking cross-department task names. */
    public static String formatNeutralTargetWaitTimeout(
        String qualifiedTarget,
        Long requestingTaskId,
        Long blockerTaskId,
        Long blockerExecutionId
    ) {
        String target = StringUtils.hasText(qualifiedTarget) ? qualifiedTarget : "目标表";
        if (blockerTaskId == null) {
            return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 " + target + " 释放超过配置时限，本次执行未启动";
        }
        if (requestingTaskId != null && Objects.equals(requestingTaskId, blockerTaskId)) {
            return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 "
                + target
                + " 上本任务前序执行（#"
                + blockerTaskId
                + (blockerExecutionId == null ? "" : "，执行 #" + blockerExecutionId)
                + "）释放超过配置时限，本次执行未启动";
        }
        String execPart = blockerExecutionId == null ? "" : "（执行 #" + blockerExecutionId + "）";
        return "GOVERNANCE_QUEUE_TIMEOUT：等待目标表 " + target + " 上前序任务 #" + blockerTaskId + execPart + "释放超过配置时限，本次执行未启动";
    }

    /**
     * Dynamically formats viewer-appropriate errorMessage at read time using the current viewer's
     * department permissions, so persisted DB rows never bake scheduler/submitter visibility.
     */
    public static String resolveExecutionErrorMessage(
        JsonNode admissionSnapshot,
        Long requestingTaskId,
        String rawErrorMessage
    ) {
        if (!StringUtils.hasText(rawErrorMessage) || admissionSnapshot == null || !admissionSnapshot.isObject()) {
            return rawErrorMessage;
        }
        String kind = admissionSnapshot.path(SNAPSHOT_ERROR_KIND).asText(null);
        if (!StringUtils.hasText(kind)) {
            return rawErrorMessage;
        }
        boolean globalVisibility = SecurityUtils.hasGlobalDataVisibility();
        String viewerDept = SecurityUtils.getCurrentUserDepartment().orElse(null);
        Long selfTaskId = requestingTaskId != null
            ? requestingTaskId
            : (admissionSnapshot.hasNonNull("taskId") ? admissionSnapshot.path("taskId").asLong() : null);

        if (KIND_WAITING_TARGET.equals(kind) && admissionSnapshot.hasNonNull("waitingForTarget")) {
            String target = admissionSnapshot.path("waitingForTarget").asText("目标表");
            Long blockerTaskId = admissionSnapshot.hasNonNull("waitingForTaskId")
                ? admissionSnapshot.path("waitingForTaskId").asLong()
                : null;
            String blockerTaskName = admissionSnapshot.path("waitingForTaskName").asText(null);
            String blockerDept = admissionSnapshot.path("waitingForOwnerDept").asText(null);
            Long blockerExecId = admissionSnapshot.hasNonNull("waitingForExecutionId")
                ? admissionSnapshot.path("waitingForExecutionId").asLong()
                : null;
            return formatActiveTargetConflict(
                target, selfTaskId, blockerTaskId, blockerTaskName, blockerDept, blockerExecId, globalVisibility, viewerDept
            ) + "；正在排队等待前序执行结束";
        }
        if (KIND_TIMEOUT_TARGET.equals(kind) && admissionSnapshot.hasNonNull("timeoutTarget")) {
            String target = admissionSnapshot.path("timeoutTarget").asText("目标表");
            Long blockerTaskId = admissionSnapshot.hasNonNull("timeoutBlockerTaskId")
                ? admissionSnapshot.path("timeoutBlockerTaskId").asLong()
                : null;
            String blockerTaskName = admissionSnapshot.path("timeoutBlockerTaskName").asText(null);
            String blockerDept = admissionSnapshot.path("timeoutBlockerOwnerDept").asText(null);
            Long blockerExecId = admissionSnapshot.hasNonNull("timeoutBlockerExecutionId")
                ? admissionSnapshot.path("timeoutBlockerExecutionId").asLong()
                : null;
            return formatTargetWaitTimeout(
                target, selfTaskId, blockerTaskId, blockerTaskName, blockerDept, blockerExecId, globalVisibility, viewerDept
            );
        }
        return rawErrorMessage;
    }
}
