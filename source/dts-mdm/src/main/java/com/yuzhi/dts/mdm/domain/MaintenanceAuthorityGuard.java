package com.yuzhi.dts.mdm.domain;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Pure domain guard for MDM vs LOCAL source and maintenance-owner authority (D36, D41-D43, M-2).
 *
 * <p>Key invariants:
 * <ul>
 *   <li>A {@code LOCAL}-sourced organization or person is never overtaken by institutional MDM sync.</li>
 *   <li>When maintenance ownership is {@code LOCAL}, a missing, blank, unknown, or inactive MDM status
 *       NEVER steals maintenance ownership back to {@code MDM}.</li>
 *   <li>Only an explicit active/enabled MDM status can return an {@code MDM}-sourced record from
 *       {@code LOCAL} maintenance back to {@code MDM}.</li>
 *   <li>When MDM explicitly disables an {@code MDM}-owned record, maintenance ownership hands off
 *       to {@code LOCAL} so DTS can continue managing department assignments locally.</li>
 * </ul>
 */
public final class MaintenanceAuthorityGuard {

    public static final String SOURCE_MDM = "MDM";
    public static final String SOURCE_LOCAL = "LOCAL";
    public static final String OWNER_MDM = "MDM";
    public static final String OWNER_LOCAL = "LOCAL";

    private static final Set<String> EXPLICIT_ENABLED_TOKENS = Set.of(
        "1",
        "ACTIVE",
        "ENABLED",
        "TRUE",
        "IN_SERVICE",
        "ON_DUTY"
    );
    private static final Set<String> EXPLICIT_DISABLED_TOKENS = Set.of(
        "0",
        "INACTIVE",
        "DISABLED",
        "FALSE",
        "DELETED",
        "TERMINATED",
        "RETIRED",
        "DISMISSED"
    );

    private MaintenanceAuthorityGuard() {}

    public enum MdmStatusSignal {
        EXPLICIT_ENABLED,
        EXPLICIT_DISABLED,
        MISSING_OR_UNKNOWN,
    }

    public record OrgSyncDecision(
        boolean canOverwriteFields,
        String nextSourceType,
        String nextMaintenanceOwner,
        boolean nextEnabled,
        String reason
    ) {}

    public record PersonSyncDecision(
        boolean canOverwriteFields,
        String nextSourceType,
        String nextMaintenanceOwner,
        int nextMdmEnabled,
        int nextStatus,
        String reason
    ) {}

    public static MdmStatusSignal parseMdmStatus(Object raw) {
        if (raw == null) {
            return MdmStatusSignal.MISSING_OR_UNKNOWN;
        }
        if (raw instanceof Boolean b) {
            return b ? MdmStatusSignal.EXPLICIT_ENABLED : MdmStatusSignal.EXPLICIT_DISABLED;
        }
        if (raw instanceof Number n) {
            int val = n.intValue();
            if (val == 1) {
                return MdmStatusSignal.EXPLICIT_ENABLED;
            }
            if (val == 0) {
                return MdmStatusSignal.EXPLICIT_DISABLED;
            }
            return MdmStatusSignal.MISSING_OR_UNKNOWN;
        }
        String token = String.valueOf(raw).trim();
        if (token.isEmpty()) {
            return MdmStatusSignal.MISSING_OR_UNKNOWN;
        }
        String normalized = token.toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (EXPLICIT_ENABLED_TOKENS.contains(normalized)) {
            return MdmStatusSignal.EXPLICIT_ENABLED;
        }
        if (EXPLICIT_DISABLED_TOKENS.contains(normalized)) {
            return MdmStatusSignal.EXPLICIT_DISABLED;
        }
        return MdmStatusSignal.MISSING_OR_UNKNOWN;
    }

    public static OrgSyncDecision resolveOrgSync(MdmOrganization existing, MdmStatusSignal signal) {
        MdmStatusSignal effectiveSignal = signal == null ? MdmStatusSignal.MISSING_OR_UNKNOWN : signal;
        if (existing == null) {
            if (effectiveSignal == MdmStatusSignal.EXPLICIT_DISABLED) {
                return new OrgSyncDecision(true, SOURCE_MDM, OWNER_LOCAL, false, "MDM_NEW_DISABLED_LOCAL_OWNER");
            }
            return new OrgSyncDecision(true, SOURCE_MDM, OWNER_MDM, true, "MDM_NEW_ACTIVE");
        }
        if (SOURCE_LOCAL.equalsIgnoreCase(existing.sourceType())) {
            return new OrgSyncDecision(false, existing.sourceType(), OWNER_LOCAL, existing.enabled(), "LOCAL_SOURCE_PROTECTED");
        }
        if (OWNER_LOCAL.equalsIgnoreCase(existing.maintenanceOwner())) {
            if (effectiveSignal == MdmStatusSignal.EXPLICIT_ENABLED) {
                return new OrgSyncDecision(true, SOURCE_MDM, OWNER_MDM, true, "RECLAIMED_BY_EXPLICIT_MDM_ENABLED");
            }
            return new OrgSyncDecision(false, existing.sourceType(), OWNER_LOCAL, existing.enabled(), "LOCAL_OWNER_PROTECTED");
        }
        return switch (effectiveSignal) {
            case EXPLICIT_ENABLED -> new OrgSyncDecision(true, SOURCE_MDM, OWNER_MDM, true, "MDM_ACTIVE_SYNC");
            case EXPLICIT_DISABLED -> new OrgSyncDecision(true, SOURCE_MDM, OWNER_LOCAL, false, "MDM_DISABLED_HANDOFF_TO_LOCAL");
            case MISSING_OR_UNKNOWN -> new OrgSyncDecision(true, SOURCE_MDM, OWNER_MDM, existing.enabled(), "MDM_SYNC_STATUS_PRESERVED");
        };
    }

    public static PersonSyncDecision resolvePersonSync(MdmPerson existing, MdmStatusSignal signal) {
        MdmStatusSignal effectiveSignal = signal == null ? MdmStatusSignal.MISSING_OR_UNKNOWN : signal;
        if (existing == null) {
            if (effectiveSignal == MdmStatusSignal.EXPLICIT_DISABLED) {
                return new PersonSyncDecision(true, SOURCE_MDM, OWNER_LOCAL, 0, 0, "MDM_NEW_DISABLED_LOCAL_OWNER");
            }
            return new PersonSyncDecision(true, SOURCE_MDM, OWNER_MDM, 1, 1, "MDM_NEW_ACTIVE");
        }
        if (SOURCE_LOCAL.equalsIgnoreCase(existing.sourceType())) {
            return new PersonSyncDecision(
                false,
                existing.sourceType(),
                OWNER_LOCAL,
                existing.mdmEnabled(),
                existing.status(),
                "LOCAL_SOURCE_PROTECTED"
            );
        }
        if (OWNER_LOCAL.equalsIgnoreCase(existing.maintenanceOwner())) {
            if (effectiveSignal == MdmStatusSignal.EXPLICIT_ENABLED) {
                return new PersonSyncDecision(true, SOURCE_MDM, OWNER_MDM, 1, 1, "RECLAIMED_BY_EXPLICIT_MDM_ENABLED");
            }
            return new PersonSyncDecision(
                false,
                existing.sourceType(),
                OWNER_LOCAL,
                existing.mdmEnabled(),
                existing.status(),
                "LOCAL_OWNER_PROTECTED"
            );
        }
        return switch (effectiveSignal) {
            case EXPLICIT_ENABLED -> new PersonSyncDecision(true, SOURCE_MDM, OWNER_MDM, 1, 1, "MDM_ACTIVE_SYNC");
            case EXPLICIT_DISABLED -> new PersonSyncDecision(true, SOURCE_MDM, OWNER_LOCAL, 0, 0, "MDM_DISABLED_HANDOFF_TO_LOCAL");
            case MISSING_OR_UNKNOWN -> new PersonSyncDecision(
                true,
                SOURCE_MDM,
                OWNER_MDM,
                existing.mdmEnabled(),
                existing.status(),
                "MDM_SYNC_STATUS_PRESERVED"
            );
        };
    }

    public static String normalizeSourceType(String raw, String defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (SOURCE_MDM.equals(upper)) {
            return SOURCE_MDM;
        }
        if (SOURCE_LOCAL.equals(upper) || "DTS".equals(upper)) {
            return SOURCE_LOCAL;
        }
        return defaultValue;
    }

    public static String normalizeOwner(String raw, String defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (OWNER_MDM.equals(upper)) {
            return OWNER_MDM;
        }
        if (OWNER_LOCAL.equals(upper) || "DTS".equals(upper)) {
            return OWNER_LOCAL;
        }
        return defaultValue;
    }

    /** Generates a local department code using the configured prefix (default {@code DTS-}). */
    public static String generateLocalDeptCode(String prefix) {
        String effectivePrefix = (prefix == null || prefix.isBlank()) ? "DTS-" : prefix.trim();
        return effectivePrefix + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
    }

    /** Optionally ensures a local dept code uses the configured {@code DTS-} prefix when requested. */
    public static String applyLocalPrefixIfRequested(String rawCode, String prefix, boolean enforcePrefix) {
        String trimmed = rawCode == null ? "" : rawCode.trim();
        String effectivePrefix = (prefix == null || prefix.isBlank()) ? "DTS-" : prefix.trim();
        if (trimmed.isEmpty()) {
            return generateLocalDeptCode(effectivePrefix);
        }
        if (enforcePrefix && !trimmed.toUpperCase(Locale.ROOT).startsWith(effectivePrefix.toUpperCase(Locale.ROOT))) {
            return effectivePrefix + trimmed;
        }
        return trimmed;
    }
}
