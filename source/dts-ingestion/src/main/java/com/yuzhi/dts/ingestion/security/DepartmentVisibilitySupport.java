package com.yuzhi.dts.ingestion.security;

import org.springframework.util.StringUtils;

/**
 * Cross-department masking rules for target inspection and runtime target-conflict messages.
 */
public final class DepartmentVisibilitySupport {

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
        MaskedTaskIdentity identity = maskTask(taskId, taskName, ownerDept, globalVisibility, viewerDept);
        String target = StringUtils.hasText(qualifiedTarget) ? qualifiedTarget : "目标表";
        String execPart = executionId == null ? "" : "，执行 #" + executionId;
        if (identity.crossDepartment()) {
            String ref = taskId == null ? "其他部门任务" : "其他部门任务 #" + taskId;
            return "INGESTION_SHARED_TARGET_ACTIVE：目标表 "
                + target
                + " 正由"
                + ref
                + (executionId == null ? "" : "（执行 #" + executionId + "）")
                + "写入，请等该执行结束后重试，或选择排队执行";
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
            + "写入，请等该执行结束后重试，或选择排队执行";
    }
}
