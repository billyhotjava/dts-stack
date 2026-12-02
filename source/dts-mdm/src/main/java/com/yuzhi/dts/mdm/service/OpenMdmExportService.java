package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.PersonnelSecurityLevel;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.domain.MdmPersonImportDetail;
import com.yuzhi.dts.mdm.repository.MdmChangeLogRepository;
import com.yuzhi.dts.mdm.repository.MdmOrganizationRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonImportDetailRepository;
import com.yuzhi.dts.mdm.repository.MdmPersonRepository;
import com.yuzhi.dts.mdm.web.OpenMdmChangesResponse;
import com.yuzhi.dts.mdm.web.OpenMdmDeptItem;
import com.yuzhi.dts.mdm.web.OpenMdmExportResponse;
import com.yuzhi.dts.mdm.web.OpenMdmUserItem;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Produces the Open-MDM v1 snapshot and incremental State-Pull change feed (M-4 / M-5).
 *
 * <p>JSON shape, field order, security level mapping, ancestor {@code orgCode} inheritance, and Beijing
 * timestamp formatting match {@code dts-admin}'s {@code OpenMdmExportService} byte-for-byte.</p>
 */
@Service
public class OpenMdmExportService {

    public static final String VERSION = "v1";
    public static final String DEPT_TYPE = "部门";
    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    static final DateTimeFormatter WIRE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(BEIJING);
    private static final int MAX_ANCESTOR_DEPTH = 64;

    private static final Logger log = LoggerFactory.getLogger(OpenMdmExportService.class);

    private final MdmOrganizationRepository organizationRepository;
    private final MdmPersonRepository personRepository;
    private final MdmPersonImportDetailRepository importDetailRepository;
    private final MdmChangeLogRepository changeLogRepository;
    private final MdmProperties properties;
    private final Clock clock;

    public OpenMdmExportService(
        MdmOrganizationRepository organizationRepository,
        MdmPersonRepository personRepository,
        MdmPersonImportDetailRepository importDetailRepository,
        MdmChangeLogRepository changeLogRepository,
        MdmProperties properties,
        Clock clock
    ) {
        this.organizationRepository = organizationRepository;
        this.personRepository = personRepository;
        this.importDetailRepository = importDetailRepository;
        this.changeLogRepository = changeLogRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public OpenMdmExportResponse<OpenMdmDeptItem> exportDepts() {
        List<MdmOrganization> orgs = organizationRepository.findAllOrderedById();
        return wrap(toDeptItems(orgs));
    }

    @Transactional(readOnly = true)
    public OpenMdmExportResponse<OpenMdmUserItem> exportUsers() {
        List<MdmOrganization> orgs = organizationRepository.findAllOrderedById();
        List<MdmPerson> persons = personRepository.findAllOrderedById();
        List<MdmPersonImportDetail> latestDetails = importDetailRepository.findLatestByPersonCode();
        return wrap(toUserItems(persons, latestDetails, orgs));
    }

    @Transactional(readOnly = true)
    public OpenMdmChangesResponse exportChanges(long afterSeq, Integer requestedLimit, String entityType) {
        if (afterSeq < 0) {
            throw MdmApiException.badRequest("PARAM_INVALID", "afterSeq 必须大于等于 0");
        }
        String normalizedType = null;
        if (entityType != null && !entityType.isBlank()) {
            String upper = entityType.trim().toUpperCase(Locale.ROOT);
            if (!MdmChangeLogEntry.ENTITY_DEPT.equals(upper) && !MdmChangeLogEntry.ENTITY_PERSON.equals(upper)) {
                throw MdmApiException.badRequest("PARAM_INVALID", "entityType 仅支持 DEPT 或 PERSON");
            }
            normalizedType = upper;
        }
        int defaultLimit = Math.max(1, properties.getDefaultChangeLimit());
        int maxLimit = Math.max(defaultLimit, properties.getMaxChangeLimit());
        int effectiveLimit = requestedLimit == null ? defaultLimit : Math.min(Math.max(1, requestedLimit), maxLimit);

        List<MdmChangeLogEntry> fetched = changeLogRepository.findAfterSeq(afterSeq, normalizedType, effectiveLimit + 1);
        boolean hasMore = fetched.size() > effectiveLimit;
        List<MdmChangeLogEntry> slice = hasMore ? fetched.subList(0, effectiveLimit) : fetched;
        List<OpenMdmChangesResponse.OpenMdmChangeItem> items = slice
            .stream()
            .map(entry ->
                new OpenMdmChangesResponse.OpenMdmChangeItem(
                    entry.changeSeq(),
                    entry.entityType(),
                    entry.entityCode(),
                    entry.changeType(),
                    entry.payload(),
                    time(entry.changedAt())
                )
            )
            .toList();
        long nextSeq = items.isEmpty() ? afterSeq : items.get(items.size() - 1).changeSeq();
        long latestSeq = changeLogRepository.latestVisibleSeq();
        return new OpenMdmChangesResponse(
            VERSION,
            WIRE_TIME.format(clock.instant()),
            afterSeq,
            nextSeq,
            latestSeq,
            hasMore,
            items.size(),
            items
        );
    }

    private <T> OpenMdmExportResponse<T> wrap(List<T> items) {
        return new OpenMdmExportResponse<>(VERSION, WIRE_TIME.format(clock.instant()), items.size(), List.copyOf(items));
    }

    public static List<OpenMdmDeptItem> toDeptItems(List<MdmOrganization> orgs) {
        OrgCodes orgCodes = new OrgCodes(orgs);
        Set<String> seen = new HashSet<>();
        List<OpenMdmDeptItem> items = new ArrayList<>(orgs.size());
        for (MdmOrganization org : orgs) {
            String deptCode = trim(org.deptCode());
            if (deptCode == null) {
                log.warn("open-mdm.export.dept.skipped id={} reason=DEPT_CODE_MISSING", org.id());
                continue;
            }
            if (!seen.add(deptCode)) {
                log.warn("open-mdm.export.dept.skipped deptCode={} reason=DEPT_CODE_DUPLICATE", deptCode);
                continue;
            }
            String parentCode = org.mdmParentCode() != null ? org.mdmParentCode().trim() : text(org.parentDeptCode());
            items.add(
                new OpenMdmDeptItem(
                    text(org.diepId()),
                    firstText(org.mdmType(), DEPT_TYPE),
                    text(org.deptName()),
                    text(org.shortName()),
                    deptCode,
                    parentCode,
                    org.enabled() ? "1" : "0",
                    text(org.sortOrder()),
                    orgCodes.of(org),
                    time(org.createdAt()),
                    time(org.updatedAt())
                )
            );
        }
        return items;
    }

    public static List<OpenMdmUserItem> toUserItems(
        List<MdmPerson> persons,
        Collection<MdmPersonImportDetail> latestDetails,
        List<MdmOrganization> orgs
    ) {
        OrgCodes orgCodes = new OrgCodes(orgs);
        Map<String, MdmPersonImportDetail> detailByPersonCode = new HashMap<>();
        if (latestDetails != null) {
            for (MdmPersonImportDetail detail : latestDetails) {
                if (detail != null && detail.personCode() != null) {
                    detailByPersonCode.putIfAbsent(detail.personCode().trim(), detail);
                }
            }
        }
        Set<String> seen = new HashSet<>();
        List<String> unknownLevels = new ArrayList<>();
        List<OpenMdmUserItem> items = new ArrayList<>(persons.size());
        for (MdmPerson person : persons) {
            String userCode = trim(person.personCode());
            if (userCode == null) {
                log.warn("open-mdm.export.user.skipped id={} reason=USER_CODE_MISSING", person.id());
                continue;
            }
            if (!seen.add(userCode)) {
                log.warn("open-mdm.export.user.skipped userCode={} reason=USER_CODE_DUPLICATE", userCode);
                continue;
            }
            MdmPersonImportDetail detail = detailByPersonCode.get(userCode);
            Map<String, Object> attrs = detail == null || detail.attributes() == null ? Map.of() : detail.attributes();
            String deptCode = firstText(person.deptCode(), detail == null ? null : detail.deptCode());
            String orgCode = firstText(
                orgCodes.ofDeptCode(deptCode),
                firstText(person.orgCode(), stringValue(attrs.get("orgCode")))
            );
            String rawMdmLevel = trim(person.rawMdmSecurityLevel());
            if (rawMdmLevel == null && detail != null) {
                rawMdmLevel = trim(detail.rawSecurityLevel());
            }
            if (rawMdmLevel == null && attrs.get("securityLevel") != null) {
                rawMdmLevel = trim(String.valueOf(attrs.get("securityLevel")));
            }
            String level;
            if (rawMdmLevel != null) {
                if ("0".equals(rawMdmLevel) || "1".equals(rawMdmLevel) || "2".equals(rawMdmLevel)) {
                    level = rawMdmLevel;
                } else {
                    unknownLevels.add(userCode + "=" + rawMdmLevel);
                    level = String.valueOf(PersonnelSecurityLevel.GENERAL.number());
                }
            } else {
                PersonnelSecurityLevel parsed = PersonnelSecurityLevel.parse(person.securityLevel());
                level = String.valueOf(parsed == null ? PersonnelSecurityLevel.GENERAL.number() : parsed.number());
            }
            int wireStatus = (person.mdmEnabled() == 0 || person.status() == 0) ? 0 : 1;
            String partnerCodes = firstText(
                person.partnerCodes(),
                detail == null ? "" : firstText(detail.partnerCodes(), partnerCodes(attrs.get("partnerCodes")))
            );
            items.add(
                new OpenMdmUserItem(
                    firstText(person.diepId(), detail == null ? null : detail.externalId()),
                    userCode,
                    text(person.fullName()),
                    wireStatus,
                    firstText(person.grade(), detail == null ? null : detail.grade()),
                    level,
                    orgCode,
                    deptCode,
                    time(person.createdAt()),
                    time(person.updatedAt()),
                    partnerCodes
                )
            );
        }
        if (!unknownLevels.isEmpty()) {
            log.warn(
                "open-mdm.export.user.security-level-unknown count={} output=0 samples={}",
                unknownLevels.size(),
                unknownLevels.subList(0, Math.min(20, unknownLevels.size()))
            );
        }
        return items;
    }

    public static String partnerCodes(Object raw) {
        if (raw == null) {
            return "";
        }
        if (raw instanceof Collection<?> values) {
            return values
                .stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .collect(Collectors.joining(","));
        }
        if (raw instanceof Object[] values) {
            return partnerCodes(List.of(values));
        }
        return String.valueOf(raw).trim();
    }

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

    /** deptCode -> orgCode; inherits nearest ancestor's orgCode identically to dts-admin OpenMdmExportService. */
    private static final class OrgCodes {

        private final Map<String, MdmOrganization> byCode = new HashMap<>();

        OrgCodes(List<MdmOrganization> orgs) {
            if (orgs != null) {
                for (MdmOrganization org : orgs) {
                    String code = lower(org.deptCode());
                    if (code != null) {
                        byCode.putIfAbsent(code, org);
                    }
                }
            }
        }

        String ofDeptCode(String deptCode) {
            String code = lower(deptCode);
            MdmOrganization org = code == null ? null : byCode.get(code);
            return org == null ? null : trim(of(org));
        }

        String of(MdmOrganization start) {
            MdmOrganization current = start;
            for (int depth = 0; current != null && depth < MAX_ANCESTOR_DEPTH; depth++) {
                String own = trim(current.orgCode());
                if (own != null) {
                    return own;
                }
                String parentCode = lower(current.parentDeptCode());
                current = parentCode == null ? null : byCode.get(parentCode);
            }
            return "";
        }
    }
}
