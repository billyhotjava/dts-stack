package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * F6/S4/T01: Opt-in State-Pull consumer in dts-admin that pulls monotonic {@code change_seq}
 * updates from standalone {@code dts-mdm} ({@code /api/internal/open-mdm/v1/changes?afterSeq=})
 * and reconciles local {@code admin_keycloak_user} and {@code organization_node} snapshots without
 * cross-database writes. Scheduled polling is disabled by default unless {@code dts.mdm.sync-enabled=true}
 * and {@code dts.mdm.base-url} is configured.
 */
@Service
public class MdmChangePullSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(MdmChangePullSyncService.class);
    private static final int DEFAULT_POLL_LIMIT = 200;

    private final AdminKeycloakUserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final DepartmentAuthorityResolver departmentAuthorityResolver;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final String mdmBaseUrl;
    private final String mdmServiceToken;
    private final boolean syncEnabled;
    private final AtomicLong lastSyncedSeq = new AtomicLong(0L);

    @Autowired
    public MdmChangePullSyncService(
        AdminKeycloakUserRepository userRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        ObjectMapper objectMapper,
        @Value("${dts.mdm.base-url:}") String mdmBaseUrl,
        @Value("${dts.mdm.service-token:}") String mdmServiceToken,
        @Value("${dts.mdm.sync-enabled:false}") boolean syncEnabled,
        ObjectProvider<OrganizationRepository> organizationRepositoryProvider
    ) {
        this(
            userRepository,
            departmentAuthorityResolver,
            objectMapper,
            new RestTemplate(),
            mdmBaseUrl,
            mdmServiceToken,
            syncEnabled,
            organizationRepositoryProvider == null ? null : organizationRepositoryProvider.getIfAvailable()
        );
    }

    MdmChangePullSyncService(
        AdminKeycloakUserRepository userRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        ObjectMapper objectMapper,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken
    ) {
        this(userRepository, departmentAuthorityResolver, objectMapper, restTemplate, mdmBaseUrl, mdmServiceToken, false, null);
    }

    MdmChangePullSyncService(
        AdminKeycloakUserRepository userRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        ObjectMapper objectMapper,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken,
        boolean syncEnabled,
        OrganizationRepository organizationRepository
    ) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.departmentAuthorityResolver = departmentAuthorityResolver;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.mdmBaseUrl = mdmBaseUrl == null ? "" : mdmBaseUrl.trim();
        this.mdmServiceToken = mdmServiceToken == null ? "" : mdmServiceToken.trim();
        this.syncEnabled = syncEnabled;
    }

    public boolean isEnabled() {
        return StringUtils.hasText(mdmBaseUrl);
    }

    public boolean isScheduledSyncEnabled() {
        return syncEnabled && isEnabled();
    }

    public long getLastSyncedSeq() {
        return lastSyncedSeq.get();
    }

    @Scheduled(fixedDelayString = "${dts.mdm.sync-interval-ms:30000}")
    public void scheduledPull() {
        if (!isScheduledSyncEnabled()) {
            return;
        }
        pullOnce();
    }

    public PullSummary pullOnce() {
        return pullOnce(DEFAULT_POLL_LIMIT);
    }

    public PullSummary pullOnce(int limit) {
        if (!isEnabled()) {
            return new PullSummary(false, lastSyncedSeq.get(), 0, 0, 0);
        }
        long afterSeq = lastSyncedSeq.get();
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String url = stripTrailingSlash(mdmBaseUrl) + "/api/internal/open-mdm/v1/changes?afterSeq=" + afterSeq + "&limit=" + safeLimit;
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-DTS-Service", "dts-admin");
        if (StringUtils.hasText(mdmServiceToken)) {
            headers.set("X-DTS-Service-Token", mdmServiceToken);
        }
        long currentEntrySeq = afterSeq;
        int processed = 0;
        int updated = 0;
        int skipped = 0;
        try {
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || !StringUtils.hasText(response.getBody())) {
                return new PullSummary(true, afterSeq, 0, 0, 0);
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
            JsonNode items = data.has("items") && data.get("items").isArray() ? data.get("items") : null;
            if (items == null) {
                return new PullSummary(true, afterSeq, 0, 0, 0);
            }
            long candidateSeq = afterSeq;
            for (JsonNode entry : items) {
                long seq = entry.path("changeSeq").asLong(0L);
                currentEntrySeq = seq;
                if (seq <= 0L) {
                    throw new IllegalArgumentException("Invalid changeSeq in MDM change entry: " + entry);
                }
                JsonNode payload = extractPayload(entry, seq);
                String entityType = entry.path("entityType").asText("");
                boolean entryUpdated;
                if ("PERSON".equalsIgnoreCase(entityType)) {
                    entryUpdated = applyPersonChange(payload);
                } else if ("DEPT".equalsIgnoreCase(entityType)) {
                    entryUpdated = applyDeptChange(entry, payload);
                } else {
                    entryUpdated = false;
                }
                processed++;
                if (entryUpdated) {
                    updated++;
                } else {
                    skipped++;
                }
                if (seq > candidateSeq) {
                    candidateSeq = seq;
                }
            }
            // Atomically advance cursor ONLY AFTER every entry in this batch parsed & persisted cleanly.
            if (candidateSeq > afterSeq) {
                lastSyncedSeq.set(candidateSeq);
            }
            return new PullSummary(true, lastSyncedSeq.get(), processed, updated, skipped);
        } catch (Exception ex) {
            LOG.warn(
                "State-Pull from dts-mdm aborted at changeSeq={} preserving cursor lastSyncedSeq={}: {}",
                currentEntrySeq,
                afterSeq,
                ex.getMessage()
            );
            return new PullSummary(true, afterSeq, processed, updated, skipped);
        }
    }

    private boolean applyPersonChange(JsonNode payload) {
        String account = payload.path("account").asText("");
        if (!StringUtils.hasText(account)) {
            return false;
        }
        Optional<AdminKeycloakUser> userOpt = userRepository.findByUsernameIgnoreCase(account.trim());
        if (userOpt.isEmpty()) {
            return false;
        }
        AdminKeycloakUser user = userOpt.orElseThrow();
        boolean changed = false;
        String incomingDept = payload.path("deptCode").asText("");
        if (StringUtils.hasText(incomingDept)) {
            DepartmentAuthorityResolver.ResolutionResult resolution =
                departmentAuthorityResolver.resolve(incomingDept, false);
            String canonicalDept = resolution.isResolved() && StringUtils.hasText(resolution.canonicalCode())
                ? resolution.canonicalCode()
                : incomingDept.trim();
            if (StringUtils.hasText(canonicalDept) && !canonicalDept.equals(user.getDeptCode())) {
                user.setDeptCode(canonicalDept);
                changed = true;
            }
            if (resolution.isResolved()
                && resolution.organization() != null
                && StringUtils.hasText(resolution.organization().getName())
                && !resolution.organization().getName().trim().equals(user.getDeptName())) {
                user.setDeptName(resolution.organization().getName().trim());
                changed = true;
            }
        }
        if (payload.has("mdmEnabled") && !payload.get("mdmEnabled").isNull()) {
            int mdmEnabled = payload.get("mdmEnabled").asInt(1);
            if (user.getMdmEnabled() != mdmEnabled) {
                user.setMdmEnabled(mdmEnabled);
                changed = true;
            }
        }
        if (changed) {
            userRepository.save(user);
            return true;
        }
        return false;
    }

    private boolean applyDeptChange(JsonNode entry, JsonNode payload) {
        if (organizationRepository == null) {
            return false;
        }
        String deptCode = payload.path("deptCode").asText("");
        if (!StringUtils.hasText(deptCode)) {
            deptCode = entry.path("entityCode").asText("");
        }
        if (!StringUtils.hasText(deptCode)) {
            return false;
        }
        Optional<OrganizationNode> orgOpt = organizationRepository.findFirstByDeptCodeIgnoreCase(deptCode.trim());
        if (orgOpt.isEmpty()) {
            return false;
        }
        OrganizationNode org = orgOpt.orElseThrow();
        boolean changed = false;
        String deptName = payload.path("deptName").asText("");
        if (StringUtils.hasText(deptName) && !Objects.equals(deptName.trim(), org.getName())) {
            org.setName(deptName.trim());
            changed = true;
        }
        if (payload.has("parentDeptCode")) {
            String parentCode = payload.get("parentDeptCode").isNull() ? null : payload.get("parentDeptCode").asText(null);
            String normalizedParent = StringUtils.hasText(parentCode) ? parentCode.trim() : null;
            if (!Objects.equals(normalizedParent, org.getParentCode())) {
                org.setParentCode(normalizedParent);
                changed = true;
            }
        }
        if (payload.has("orgCode")) {
            String orgCode = payload.get("orgCode").isNull() ? null : payload.get("orgCode").asText(null);
            String normalizedOrgCode = StringUtils.hasText(orgCode) ? orgCode.trim() : null;
            if (!Objects.equals(normalizedOrgCode, org.getOrgCode())) {
                org.setOrgCode(normalizedOrgCode);
                changed = true;
            }
        }
        if (payload.has("enabled") && !payload.get("enabled").isNull()) {
            String targetStatus = payload.get("enabled").asBoolean(true) ? "1" : "0";
            if (!Objects.equals(targetStatus, org.getStatus())) {
                org.setStatus(targetStatus);
                changed = true;
            }
        }
        if (changed) {
            organizationRepository.save(org);
            return true;
        }
        return false;
    }

    /**
     * Reads the structured JSON object {@code payload} emitted by {@code dts-mdm}
     * ({@code OpenMdmChangesResponse.OpenMdmChangeItem}), with backward compatibility for string
     * {@code payloadJson}. Fails closed on missing or malformed payloads so cursor never skips.
     */
    private JsonNode extractPayload(JsonNode entry, long seq) throws Exception {
        JsonNode payloadNode = entry.get("payload");
        if (payloadNode != null && !payloadNode.isNull()) {
            if (payloadNode.isObject()) {
                return payloadNode;
            }
            if (payloadNode.isTextual() && StringUtils.hasText(payloadNode.asText())) {
                JsonNode parsed = objectMapper.readTree(payloadNode.asText());
                if (parsed != null && parsed.isObject()) {
                    return parsed;
                }
            }
            throw new IllegalArgumentException("Invalid payload node for changeSeq=" + seq);
        }
        JsonNode legacyNode = entry.get("payloadJson");
        if (legacyNode != null && !legacyNode.isNull()) {
            if (legacyNode.isObject()) {
                return legacyNode;
            }
            if (legacyNode.isTextual() && StringUtils.hasText(legacyNode.asText())) {
                JsonNode parsed = objectMapper.readTree(legacyNode.asText());
                if (parsed != null && parsed.isObject()) {
                    return parsed;
                }
            }
            throw new IllegalArgumentException("Invalid payloadJson node for changeSeq=" + seq);
        }
        throw new IllegalArgumentException("Missing payload/payloadJson for changeSeq=" + seq);
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public record PullSummary(boolean enabled, long lastSeq, int processed, int updated, int skipped) {}
}
