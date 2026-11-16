package com.yuzhi.dts.admin.service.openmdm;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonImportRecord;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonImportRecordRepository;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.PersonnelSecurityLevel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * F1/T01: the only place that converts DTS organisation and personnel master data into the open-MDM wire shape
 * (integration guide §4). dts-dataservice copies the result into its own snapshot and never re-derives a field.
 *
 * <p>Each list is read with one query per table (no per-row lookups). A row that cannot be converted is skipped
 * with a warning so that one bad record does not block the whole export.
 *
 * <p>Persons come from the account snapshot {@code admin_keycloak_user}, which every MDM push and local account
 * change keeps current (person_profile has had no writer since 4d53821ba). Fields that only MDM carries (diepId,
 * sort, partnerCodes, the raw security level) come from the newest applied MDM import record of the account.
 */
@Service
public class OpenMdmExportService {

    public static final String VERSION = "v1";
    public static final String DEPT_TYPE = "部门";
    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    static final DateTimeFormatter WIRE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(BEIJING);
    private static final int MAX_ANCESTOR_DEPTH = 64;

    private static final Logger LOG = LoggerFactory.getLogger(OpenMdmExportService.class);

    private final OrganizationRepository organizationRepository;
    private final AdminKeycloakUserRepository keycloakUserRepository;
    private final PersonImportRecordRepository importRecordRepository;
    private final TriadAccountRegistry triadAccounts;
    private final Clock clock;

    @Autowired
    public OpenMdmExportService(
        OrganizationRepository organizationRepository,
        AdminKeycloakUserRepository keycloakUserRepository,
        PersonImportRecordRepository importRecordRepository,
        TriadAccountRegistry triadAccounts
    ) {
        this(organizationRepository, keycloakUserRepository, importRecordRepository, triadAccounts, Clock.systemUTC());
    }

    OpenMdmExportService(
        OrganizationRepository organizationRepository,
        AdminKeycloakUserRepository keycloakUserRepository,
        PersonImportRecordRepository importRecordRepository,
        TriadAccountRegistry triadAccounts,
        Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.keycloakUserRepository = keycloakUserRepository;
        this.importRecordRepository = importRecordRepository;
        this.triadAccounts = triadAccounts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public OpenMdmExportResponse<OpenMdmDeptItem> exportDepts() {
        List<OrganizationNode> nodes = organizationRepository.findAll(Sort.by("id"));
        return wrap(toDeptItems(nodes));
    }

    @Transactional(readOnly = true)
    public OpenMdmExportResponse<OpenMdmUserItem> exportUsers() {
        List<OrganizationNode> nodes = organizationRepository.findAll(Sort.by("id"));
        List<AdminKeycloakUser> accounts = keycloakUserRepository
            .findAllExcludingUsernames(triadAccounts.protectedUsernames(), Pageable.unpaged(Sort.by("id")))
            .getContent();
        List<PersonImportRecord> mdmRecords = importRecordRepository.findLatestAppliedMdmRecords();
        return wrap(toUserItems(accounts, mdmRecords, nodes));
    }

    private <T> OpenMdmExportResponse<T> wrap(List<T> items) {
        return new OpenMdmExportResponse<>(VERSION, WIRE_TIME.format(clock.instant()), items.size(), List.copyOf(items));
    }

    // ---------------------------------------------------------------- departments

    static List<OpenMdmDeptItem> toDeptItems(List<OrganizationNode> nodes) {
        OrgCodes orgCodes = new OrgCodes(nodes);
        Set<String> seen = new HashSet<>();
        List<OpenMdmDeptItem> items = new ArrayList<>(nodes.size());
        for (OrganizationNode node : nodes) {
            String deptCode = trim(node.getDeptCode());
            try {
                if (deptCode == null) {
                    LOG.warn("open-mdm.export.dept.skipped id={} reason=DEPT_CODE_MISSING", node.getId());
                    continue;
                }
                if (!seen.add(deptCode)) {
                    LOG.warn("open-mdm.export.dept.skipped deptCode={} reason=DEPT_CODE_DUPLICATE", deptCode);
                    continue;
                }
                String status = deptStatus(node.getStatus());
                if (status == null) {
                    LOG.warn("open-mdm.export.dept.skipped deptCode={} reason=STATUS_UNKNOWN", deptCode);
                    continue;
                }
                items.add(
                    new OpenMdmDeptItem(
                        "",
                        DEPT_TYPE,
                        text(node.getName()),
                        text(node.getShortName()),
                        deptCode,
                        parentCode(node),
                        status,
                        text(node.getSortOrder()),
                        orgCodes.of(node),
                        time(node.getCreatedDate()),
                        time(node.getLastModifiedDate())
                    )
                );
            } catch (RuntimeException ex) {
                LOG.warn("open-mdm.export.dept.skipped deptCode={} reason={}", deptCode, ex.getClass().getSimpleName());
            }
        }
        return items;
    }

    /** Null or blank means enabled (guide: status defaults to "1"); MDM pushes 0/1, older rows may carry words. */
    static String deptStatus(String raw) {
        String value = trim(raw);
        if (value == null) {
            return "1";
        }
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "1", "ACTIVE", "ENABLED", "TRUE" -> "1";
            case "0", "INACTIVE", "DISABLED", "FALSE", "DELETED" -> "0";
            default -> null;
        };
    }

    /** MDM's own parent code ("" = MDM top level); departments not (yet) pushed with it use the tree. */
    static String parentCode(OrganizationNode node) {
        if (node.getMdmParentCode() != null) {
            return node.getMdmParentCode().trim();
        }
        String direct = trim(node.getParentCode());
        if (direct != null) {
            return direct;
        }
        OrganizationNode parent = node.getParent();
        return parent == null ? "" : text(parent.getDeptCode());
    }

    // ---------------------------------------------------------------- persons

    static List<OpenMdmUserItem> toUserItems(
        List<AdminKeycloakUser> accounts,
        Collection<PersonImportRecord> mdmRecords,
        List<OrganizationNode> nodes
    ) {
        OrgCodes orgCodes = new OrgCodes(nodes);
        Map<String, PersonImportRecord> mdmByKeycloakId = new HashMap<>();
        for (PersonImportRecord record : mdmRecords) {
            mdmByKeycloakId.putIfAbsent(record.getKeycloakUserId(), record);
        }
        Set<String> seen = new HashSet<>();
        List<String> unknownLevels = new ArrayList<>();
        List<OpenMdmUserItem> items = new ArrayList<>(accounts.size());
        for (AdminKeycloakUser account : accounts) {
            // MDM persons are keyed by their MDM userCode; local persons by their DTS account.
            String userCode = firstText(account.getPersonCode(), account.getUsername());
            try {
                if (userCode.isEmpty()) {
                    LOG.warn("open-mdm.export.user.skipped id={} reason=USER_CODE_MISSING", account.getId());
                    continue;
                }
                if (!seen.add(userCode)) {
                    LOG.warn("open-mdm.export.user.skipped userCode={} reason=USER_CODE_DUPLICATE", userCode);
                    continue;
                }
                PersonImportRecord mdm = account.getKeycloakId() == null ? null : mdmByKeycloakId.get(account.getKeycloakId());
                Map<String, Object> attributes = mdm == null || mdm.getAttributes() == null ? Map.of() : mdm.getAttributes();
                String deptCode = firstText(account.getDeptCode(), mdm == null ? null : mdm.getDeptCode());
                String orgCode = firstText(orgCodes.ofDeptCode(deptCode), stringValue(attributes.get("orgCode")));
                String level = mdm == null ? snapshotLevel(account) : mdmLevel(attributes.get("securityLevel"), account);
                if (level == null) {
                    unknownLevels.add(userCode + "=" + attributes.get("securityLevel"));
                    level = String.valueOf(PersonnelSecurityLevel.GENERAL.number());
                }
                items.add(
                    new OpenMdmUserItem(
                        mdm == null ? "" : text(mdm.getExternalId()),
                        userCode,
                        firstText(account.getFullName(), mdm == null ? null : mdm.getFullName()),
                        account.getMdmEnabled() == 0 ? 0 : 1,
                        mdm == null ? "" : text(mdm.getGrade()),
                        level,
                        orgCode,
                        deptCode,
                        time(account.getCreatedDate()),
                        time(account.getLastModifiedDate()),
                        partnerCodes(attributes.get("partnerCodes"))
                    )
                );
            } catch (RuntimeException ex) {
                LOG.warn("open-mdm.export.user.skipped userCode={} reason={}", userCode, ex.getClass().getSimpleName());
            }
        }
        if (!unknownLevels.isEmpty()) {
            // One line per export (every sync), listing at most 20 persons, instead of one line per person.
            LOG.warn(
                "open-mdm.export.user.security-level-unknown count={} output=0 samples={}",
                unknownLevels.size(),
                unknownLevels.subList(0, Math.min(20, unknownLevels.size()))
            );
        }
        return items;
    }

    /**
     * T02: MDM's own 0/1/2 is passed through unchanged; any other value MDM sent returns null so the caller logs it
     * and outputs "0". A record without a level falls back to the account snapshot.
     */
    static String mdmLevel(Object raw, AdminKeycloakUser account) {
        String value = raw == null ? null : trim(String.valueOf(raw));
        if (value == null) {
            return snapshotLevel(account);
        }
        return switch (value) {
            case "0", "1", "2" -> value;
            default -> null;
        };
    }

    /** Local persons: the level DTS keeps on the account (GENERAL/IMPORTANT/CORE). */
    static String snapshotLevel(AdminKeycloakUser account) {
        PersonnelSecurityLevel level = PersonnelSecurityLevel.parse(account.getPersonSecurityLevel());
        return String.valueOf(level == null ? PersonnelSecurityLevel.GENERAL.number() : level.number());
    }

    /** Array → comma-joined; string → unchanged; missing → "". */
    static String partnerCodes(Object raw) {
        if (raw == null) {
            return "";
        }
        if (raw instanceof Collection<?> values) {
            return values.stream().filter(Objects::nonNull).map(String::valueOf).map(String::trim).filter(v -> !v.isEmpty()).collect(Collectors.joining(","));
        }
        if (raw instanceof Object[] values) {
            return partnerCodes(List.of(values));
        }
        return String.valueOf(raw);
    }

    // ---------------------------------------------------------------- helpers

    static String time(Instant instant) {
        return instant == null ? "" : WIRE_TIME.format(instant);
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String text(String value) {
        String trimmed = trim(value);
        return trimmed == null ? "" : trimmed;
    }

    private static String lower(String value) {
        String trimmed = trim(value);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static String firstText(String first, String second) {
        String a = trim(first);
        return a != null ? a : text(second);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** deptCode → orgCode; a department without its own org_code inherits the nearest ancestor's. */
    private static final class OrgCodes {

        private final Map<String, OrganizationNode> byCode = new HashMap<>();

        OrgCodes(List<OrganizationNode> nodes) {
            for (OrganizationNode node : nodes) {
                String code = lower(node.getDeptCode());
                if (code != null) {
                    byCode.putIfAbsent(code, node);
                }
            }
        }

        String ofDeptCode(String deptCode) {
            String code = lower(deptCode);
            OrganizationNode node = code == null ? null : byCode.get(code);
            return node == null ? null : trim(of(node));
        }

        String of(OrganizationNode start) {
            OrganizationNode current = start;
            for (int depth = 0; current != null && depth < MAX_ANCESTOR_DEPTH; depth++) {
                String own = trim(current.getOrgCode());
                if (own != null) {
                    return own;
                }
                String parentCode = lower(current.getParentCode());
                OrganizationNode next = parentCode == null ? null : byCode.get(parentCode);
                current = next != null ? next : current.getParent();
            }
            return "";
        }
    }
}
