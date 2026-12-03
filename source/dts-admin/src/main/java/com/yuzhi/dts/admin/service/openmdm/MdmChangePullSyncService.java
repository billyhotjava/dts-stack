package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.admin.service.OrganizationService;
import com.yuzhi.dts.admin.service.OrganizationService.MdmOrgRecord;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelImportResult;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.personnel.PersonnelImportService;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/** Projects the independent MDM change feed into the Admin directory and Keycloak. */
@Service
public class MdmChangePullSyncService {

    private static final String READ_CURSOR = "select last_seq from admin_mdm_change_cursor where id = 1";
    private static final int DEFAULT_POLL_LIMIT = 200;

    private final OrganizationService organizations;
    private final PersonnelImportService personnel;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final RestTemplate restTemplate;
    private final String mdmBaseUrl;
    private final String mdmServiceToken;
    private final boolean syncEnabled;

    @Autowired
    public MdmChangePullSyncService(
        OrganizationService organizations,
        PersonnelImportService personnel,
        JdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        RestTemplateBuilder builder,
        @Value("${dts.mdm.base-url:}") String mdmBaseUrl,
        @Value("${dts.mdm.service-token:}") String mdmServiceToken,
        @Value("${dts.mdm.sync-enabled:false}") boolean syncEnabled
    ) {
        this(organizations, personnel, jdbc, new TransactionTemplate(transactionManager),
            builder.connectTimeout(Duration.ofSeconds(5)).readTimeout(Duration.ofSeconds(15)).build(),
            mdmBaseUrl, mdmServiceToken, syncEnabled);
    }

    MdmChangePullSyncService(
        OrganizationService organizations,
        PersonnelImportService personnel,
        JdbcTemplate jdbc,
        TransactionTemplate transaction,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken,
        boolean syncEnabled
    ) {
        this.organizations = organizations;
        this.personnel = personnel;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.restTemplate = restTemplate;
        String url = mdmBaseUrl.trim();
        this.mdmBaseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.mdmServiceToken = mdmServiceToken.trim();
        this.syncEnabled = syncEnabled;
    }

    public boolean isEnabled() {
        return StringUtils.hasText(mdmBaseUrl);
    }

    public boolean isScheduledSyncEnabled() {
        return syncEnabled && isEnabled();
    }

    public long getLastSyncedSeq() {
        return isEnabled() ? jdbc.queryForObject(READ_CURSOR, Long.class) : 0L;
    }

    @Scheduled(fixedDelayString = "${dts.mdm.sync-interval-ms:30000}")
    public void scheduledPull() {
        if (isScheduledSyncEnabled()) {
            pullOnce();
        }
    }

    public PullSummary pullOnce() {
        return pullOnce(DEFAULT_POLL_LIMIT);
    }

    public PullSummary pullOnce(int limit) {
        if (!isEnabled()) {
            return new PullSummary(false, 0L, 0, 0, 0);
        }
        long afterSeq = getLastSyncedSeq();
        String url = mdmBaseUrl + "/api/internal/open-mdm/v1/changes?afterSeq=" + afterSeq
            + "&limit=" + Math.max(1, Math.min(limit, 500));
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-DTS-Service", "dts-admin");
        headers.set("X-DTS-Service-Token", mdmServiceToken);
        JsonNode response = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
        if (response == null || !response.path("items").isArray()) {
            throw new IllegalStateException("独立主数据变更响应缺少 items");
        }

        int updated = 0;
        int skipped = 0;
        long previousSeq = afterSeq;
        for (JsonNode entry : response.path("items")) {
            long sequence = entry.path("changeSeq").asLong(0L);
            if (sequence <= previousSeq) {
                throw new IllegalStateException("独立主数据变更序号未严格递增: " + sequence);
            }
            long expectedCursor = previousSeq;
            boolean applied = Boolean.TRUE.equals(transaction.execute(status -> {
                long persisted = jdbc.queryForObject(READ_CURSOR + " for update", Long.class);
                if (persisted >= sequence) {
                    return false;
                }
                if (persisted != expectedCursor) {
                    throw new IllegalStateException("独立主数据游标在拉取期间发生变化");
                }
                applyChange(entry, sequence);
                jdbc.update("update admin_mdm_change_cursor set last_seq = ? where id = 1", sequence);
                return true;
            }));
            if (applied) {
                updated++;
            } else {
                skipped++;
            }
            previousSeq = sequence;
        }
        return new PullSummary(true, getLastSyncedSeq(), updated + skipped, updated, skipped);
    }

    private void applyChange(JsonNode entry, long sequence) {
        JsonNode payload = entry.path("payload");
        if (!payload.isObject()) {
            throw new IllegalStateException("独立主数据变更缺少对象 payload，序号 " + sequence);
        }
        String changeType = entry.path("changeType").asText();
        boolean disabled = switch (changeType) {
            case "UPSERT" -> false;
            case "DISABLE" -> true;
            default -> throw new IllegalStateException("未知主数据变更类型，序号 " + sequence);
        };
        switch (entry.path("entityType").asText()) {
            case "DEPT" -> {
                String parentCode = field(payload, "parentDeptCode");
                if (StringUtils.hasText(parentCode) && organizations.findByDeptCodeIgnoreCase(parentCode).isEmpty()) {
                    throw new IllegalStateException("待同步部门的上级尚未就绪，序号 " + sequence);
                }
                int count = organizations.projectMdmAuthorityOrganization(new MdmOrgRecord(
                    field(payload, "deptCode"), field(payload, "orgCode"), parentCode, field(payload, "deptName"),
                    field(payload, "shortName"), !disabled && payload.path("enabled").asBoolean() ? "1" : "0",
                    field(payload, "sortOrder"), field(payload, "mdmType"), field(payload, "mdmParentCode"),
                    field(payload, "dataLevel"), field(payload, "contact"), field(payload, "phone"), field(payload, "description")
                ));
                if (count != 1) {
                    throw new IllegalStateException("部门未同步，序号 " + sequence);
                }
            }
            case "PERSON" -> {
                String department = field(payload, "deptCode");
                String departmentName = StringUtils.hasText(department)
                    ? organizations.findByDeptCodeIgnoreCase(department)
                        .orElseThrow(() -> new IllegalStateException("待同步人员的部门尚未就绪，序号 " + sequence)).getName()
                    : null;
                Map<String, Object> attributes = new LinkedHashMap<>();
                for (String name : List.of("orgCode", "securityLevel", "rawMdmSecurityLevel", "partnerCodes")) {
                    String value = field(payload, name);
                    if (value != null) {
                        attributes.put(name, value);
                    }
                }
                attributes.put("mdmEnabled", disabled ? 0 : payload.path("mdmEnabled").asInt());
                if (payload.path("mdmEnabled").isIntegralNumber()) {
                    attributes.put("status", disabled ? 0 : payload.path("mdmEnabled").intValue());
                }
                PersonnelPayload person = new PersonnelPayload(
                    field(payload, "personCode"), field(payload, "diepId"), field(payload, "account"), field(payload, "fullName"),
                    null, department, departmentName, null, field(payload, "title"), field(payload, "grade"),
                    field(payload, "email"), field(payload, "phone"),
                    !disabled && payload.path("status").asInt() == 1 ? "ACTIVE" : "INACTIVE", null, null, attributes
                );
                PersonnelImportResult imported = personnel.projectMdmAuthorityPerson(sequence, person);
                if (imported.successRecords() != 1) {
                    throw new IllegalStateException("人员及 Keycloak 同步未成功，序号 " + sequence);
                }
            }
            default -> throw new IllegalStateException("未知主数据变更实体，序号 " + sequence);
        }
    }

    private static String field(JsonNode payload, String field) {
        return payload.path(field).asText(null);
    }

    public record PullSummary(boolean enabled, long lastSeq, int processed, int updated, int skipped) {}
}
