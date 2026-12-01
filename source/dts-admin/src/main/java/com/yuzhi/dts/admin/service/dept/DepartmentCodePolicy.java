package com.yuzhi.dts.admin.service.dept;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;

/**
 * Pure policy definitions for unified department codes across DTS (V225-F5 / F10).
 *
 * <p>Enforces:
 * <ul>
 *   <li>Global case-insensitive uniqueness of {@code deptCode} regardless of {@code orgCode}/hierarchy.</li>
 *   <li>Local {@code DTS-} prefix convention for locally managed organizations and {@code DTS-UNASSIGNED} reserved node.</li>
 *   <li>Strict MDM lifecycle parsing where missing or unknown status NEVER steals department maintenance authority (P2).</li>
 * </ul>
 */
public final class DepartmentCodePolicy {

    public static final String LOCAL_PREFIX = "DTS-";
    public static final String UNASSIGNED_CODE = "DTS-UNASSIGNED";
    public static final int MAX_LENGTH = 64;
    public static final Pattern VALID_CODE_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    public static final String ERR_DEPT_CODE_INVALID = "DEPT_CODE_INVALID";
    public static final String ERR_DEPT_CODE_NAMESPACE = "DEPT_CODE_NAMESPACE";
    public static final String ERR_DEPT_CODE_DUPLICATE = "DEPT_CODE_DUPLICATE";
    public static final String ERR_DEPT_CODE_IMMUTABLE = "DEPT_CODE_IMMUTABLE";
    public static final String ERR_DEPT_CODE_AMBIGUOUS_COLLISION = "DEPT_CODE_AMBIGUOUS_COLLISION";
    public static final String ERR_DEPT_CODE_UNKNOWN = "DEPT_CODE_UNKNOWN";
    public static final String ERR_ORG_MANAGED_BY_MDM = "ORG_MANAGED_BY_MDM";
    public static final String ERR_ORG_PARENT_NOT_ALLOWED = "ORG_PARENT_NOT_ALLOWED";
    public static final String ERR_ORG_DISABLED = "ORG_DISABLED";
    public static final String ERR_ORG_CODE_REQUIRED = "ORG_CODE_REQUIRED";
    public static final String ERR_PERSON_DEPT_MANAGED_BY_MDM = "PERSON_DEPT_MANAGED_BY_MDM";
    public static final String ERR_PERSON_ID_CONFLICT = "PERSON_ID_CONFLICT";

    public static final String MODE_COMPAT = "COMPAT";
    public static final String MODE_MIGRATING = "MIGRATING";
    public static final String MODE_COMPLETE = "COMPLETE";

    private static final Set<String> ENABLED_ORG_STATUSES = Set.of("1", "ACTIVE", "ENABLED", "TRUE");
    private static final Set<String> MDM_ENABLED_VALUES = Set.of("1", "ACTIVE", "ENABLED", "IN_SERVICE", "ON_DUTY", "TRUE");
    private static final Set<String> MDM_DISABLED_VALUES = Set.of("0", "INACTIVE", "DISABLED", "TERMINATED", "RETIRED", "DISMISSED", "FALSE");
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private DepartmentCodePolicy() {}

    public enum OrgMasterSource {
        MDM,
        LOCAL,
        RESERVED,
    }

    public enum MdmStatus {
        ENABLED,
        DISABLED,
        UNKNOWN,
    }

    public enum DeptMaintenanceOwner {
        MDM,
        LOCAL,
    }

    /**
     * Decision returned when evaluating whether an incoming MDM personnel push may write department fields.
     */
    public record MaintenanceAuthorityDecision(
        boolean allowMdmDepartmentWrite,
        DeptMaintenanceOwner effectiveOwner,
        boolean reclaimedByMdm,
        boolean pendingVerification,
        Integer nextMdmEnabled
    ) {}

    public static String normalize(String raw) {
        return StringUtils.trimToNull(raw);
    }

    public static String canonicalKey(String raw) {
        String trimmed = normalize(raw);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    public static boolean isValidFormat(String code) {
        String trimmed = normalize(code);
        return trimmed != null && trimmed.length() <= MAX_LENGTH && VALID_CODE_PATTERN.matcher(trimmed).matches();
    }

    public static boolean isLocalCode(String code) {
        String trimmed = normalize(code);
        return trimmed != null && trimmed.toUpperCase(Locale.ROOT).startsWith(LOCAL_PREFIX);
    }

    public static boolean isReservedCode(String code) {
        String trimmed = normalize(code);
        return trimmed != null && UNASSIGNED_CODE.equalsIgnoreCase(trimmed);
    }

    public static boolean isNumericId(String value) {
        String trimmed = normalize(value);
        if (trimmed == null || trimmed.length() > 18) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch < '0' || ch > '9') {
                return false;
            }
        }
        return true;
    }

    public static boolean isEnabledOrgStatus(String status) {
        String trimmed = normalize(status);
        return trimmed == null || ENABLED_ORG_STATUSES.contains(trimmed.toUpperCase(Locale.ROOT));
    }

    public static boolean isAssignableDepartment(OrganizationNode node) {
        return node != null && !node.isRoot() && isEnabledOrgStatus(node.getStatus());
    }

    /**
     * Determines the logical master source of an organization node for reporting & directory display.
     */
    public static OrgMasterSource resolveOrgMasterSource(OrganizationNode node) {
        if (node == null) {
            return OrgMasterSource.LOCAL;
        }
        String code = normalize(node.getDeptCode());
        if (isReservedCode(code)) {
            return OrgMasterSource.RESERVED;
        }
        if (isLocalCode(code)) {
            return OrgMasterSource.LOCAL;
        }
        if (isStrictlyMdmManaged(node)) {
            return OrgMasterSource.MDM;
        }
        return code == null ? OrgMasterSource.LOCAL : OrgMasterSource.MDM;
    }

    /**
     * Strict MDM ownership marker set by MDM sync ({@code mdmParentCode}, {@code orgCode}, or {@code mdmType}).
     * Excludes local {@code DTS-} and reserved nodes.
     */
    public static boolean isStrictlyMdmManaged(OrganizationNode node) {
        if (node == null) {
            return false;
        }
        String code = normalize(node.getDeptCode());
        if (isLocalCode(code) || isReservedCode(code)) {
            return false;
        }
        return (
            node.getMdmParentCode() != null ||
            StringUtils.isNotBlank(node.getOrgCode()) ||
            StringUtils.isNotBlank(node.getMdmType())
        );
    }

    /**
     * Generates a fresh local department code with the {@code DTS-} prefix that does not collide with
     * {@code existingLowerCodes}.
     */
    public static String generateLocalDeptCode(Set<String> existingLowerCodes) {
        for (int attempt = 0; attempt < 64; attempt++) {
            StringBuilder suffix = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                suffix.append(CODE_ALPHABET[RANDOM.nextInt(CODE_ALPHABET.length)]);
            }
            String candidate = LOCAL_PREFIX + suffix;
            if (existingLowerCodes == null || !existingLowerCodes.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return LOCAL_PREFIX + Long.toString(System.nanoTime(), 36).toUpperCase(Locale.ROOT);
    }

    /**
     * Parses MDM personnel lifecycle status strictly.
     * Missing or unrecognized values return {@link MdmStatus#UNKNOWN} rather than guessing enabled.
     */
    public static MdmStatus parseMdmStatus(Object rawAttributeStatus, String lifecycleStatus) {
        if (rawAttributeStatus != null) {
            String raw = normalize(String.valueOf(rawAttributeStatus));
            if (raw != null) {
                String upper = raw.toUpperCase(Locale.ROOT);
                if (MDM_ENABLED_VALUES.contains(upper)) {
                    return MdmStatus.ENABLED;
                }
                if (MDM_DISABLED_VALUES.contains(upper)) {
                    return MdmStatus.DISABLED;
                }
                return MdmStatus.UNKNOWN;
            }
        }
        String lifecycle = normalize(lifecycleStatus);
        if (lifecycle != null) {
            String upper = lifecycle.toUpperCase(Locale.ROOT);
            if (MDM_ENABLED_VALUES.contains(upper)) {
                return MdmStatus.ENABLED;
            }
            if (MDM_DISABLED_VALUES.contains(upper)) {
                return MdmStatus.DISABLED;
            }
            return MdmStatus.UNKNOWN;
        }
        return MdmStatus.UNKNOWN;
    }

    /**
     * Evaluates department maintenance authority for an incoming MDM push (P2 + D36):
     * <ul>
     *   <li>When {@code incomingStatus == UNKNOWN}: NEVER steals maintenance authority; preserves existing owner and
     *       existing {@code mdmEnabled}; marks {@code pendingVerification = true} and skips department overwrite on
     *       existing users.</li>
     *   <li>When {@code incomingStatus == DISABLED}: hands maintenance to LOCAL ({@code mdmEnabled = 0}); subsequent
     *       disabled pushes do not overwrite DTS-maintained department on existing users.</li>
     *   <li>When {@code incomingStatus == ENABLED}: MDM maintains department ({@code mdmEnabled = 1}); if the existing
     *       MDM-linked user was previously disabled ({@code mdmEnabled == 0}), marks {@code reclaimedByMdm = true}.</li>
     * </ul>
     */
    public static MaintenanceAuthorityDecision evaluateMdmDepartmentAuthority(
        AdminKeycloakUser existingUser,
        MdmStatus incomingStatus
    ) {
        MdmStatus status = incomingStatus == null ? MdmStatus.UNKNOWN : incomingStatus;
        if (existingUser == null) {
            return switch (status) {
                case ENABLED -> new MaintenanceAuthorityDecision(true, DeptMaintenanceOwner.MDM, false, false, 1);
                case DISABLED -> new MaintenanceAuthorityDecision(true, DeptMaintenanceOwner.LOCAL, false, false, 0);
                case UNKNOWN -> new MaintenanceAuthorityDecision(true, DeptMaintenanceOwner.LOCAL, false, true, 1);
            };
        }

        boolean localSource = "LOCAL".equalsIgnoreCase(normalize(existingUser.getSourceSystem()));
        boolean currentlyMdmDisabled = existingUser.getMdmEnabled() == 0;
        DeptMaintenanceOwner currentOwner = (localSource || currentlyMdmDisabled)
            ? DeptMaintenanceOwner.LOCAL
            : DeptMaintenanceOwner.MDM;

        return switch (status) {
            case UNKNOWN -> new MaintenanceAuthorityDecision(
                false,
                currentOwner,
                false,
                true,
                existingUser.getMdmEnabled()
            );
            case DISABLED -> {
                boolean hasDept = StringUtils.isNotBlank(existingUser.getDeptCode());
                yield new MaintenanceAuthorityDecision(
                    !hasDept,
                    DeptMaintenanceOwner.LOCAL,
                    false,
                    false,
                    0
                );
            }
            case ENABLED -> {
                if (localSource && StringUtils.isBlank(existingUser.getPersonCode())) {
                    yield new MaintenanceAuthorityDecision(false, DeptMaintenanceOwner.LOCAL, false, true, existingUser.getMdmEnabled());
                }
                boolean reclaimed = currentlyMdmDisabled;
                yield new MaintenanceAuthorityDecision(true, DeptMaintenanceOwner.MDM, reclaimed, false, 1);
            }
        };
    }

    /**
     * Checks whether DTS manual edit is permitted to alter the given user's department.
     * Explicitly MDM-sourced active users are maintained by MDM (F4-TC07 / D36).
     */
    public static boolean isPersonDepartmentManagedByMdm(AdminKeycloakUser user) {
        if (user == null) {
            return false;
        }
        return "MDM".equalsIgnoreCase(normalize(user.getSourceSystem())) && user.getMdmEnabled() == 1;
    }
}
