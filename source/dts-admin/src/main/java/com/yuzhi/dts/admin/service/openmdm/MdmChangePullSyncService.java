package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * F6/S4/T01: Opt-in State-Pull consumer in dts-admin that pulls monotonic {@code change_seq}
 * updates from standalone {@code dts-mdm} ({@code /api/internal/open-mdm/v1/changes?afterSeq=})
 * and reconciles local {@code admin_keycloak_user} department and MDM enabled state without
 * cross-database writes. Inactive by default when {@code dts.mdm.base-url} is blank.
 */
@Service
public class MdmChangePullSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(MdmChangePullSyncService.class);

    private final AdminKeycloakUserRepository userRepository;
    private final DepartmentAuthorityResolver departmentAuthorityResolver;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final String mdmBaseUrl;
    private final String mdmServiceToken;
    private final AtomicLong lastSyncedSeq = new AtomicLong(0L);

    @Autowired
    public MdmChangePullSyncService(
        AdminKeycloakUserRepository userRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        ObjectMapper objectMapper,
        @Value("${dts.mdm.base-url:}") String mdmBaseUrl,
        @Value("${dts.mdm.service-token:}") String mdmServiceToken
    ) {
        this(userRepository, departmentAuthorityResolver, objectMapper, new RestTemplate(), mdmBaseUrl, mdmServiceToken);
    }

    MdmChangePullSyncService(
        AdminKeycloakUserRepository userRepository,
        DepartmentAuthorityResolver departmentAuthorityResolver,
        ObjectMapper objectMapper,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken
    ) {
        this.userRepository = userRepository;
        this.departmentAuthorityResolver = departmentAuthorityResolver;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.mdmBaseUrl = mdmBaseUrl == null ? "" : mdmBaseUrl.trim();
        this.mdmServiceToken = mdmServiceToken == null ? "" : mdmServiceToken.trim();
    }

    public boolean isEnabled() {
        return StringUtils.hasText(mdmBaseUrl);
    }

    public long getLastSyncedSeq() {
        return lastSyncedSeq.get();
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
            int processed = 0;
            int updated = 0;
            int skipped = 0;
            long maxSeq = afterSeq;
            for (JsonNode entry : items) {
                long seq = entry.path("changeSeq").asLong(0L);
                if (seq > maxSeq) {
                    maxSeq = seq;
                }
                processed++;
                String entityType = entry.path("entityType").asText("");
                if (!"PERSON".equalsIgnoreCase(entityType)) {
                    skipped++;
                    continue;
                }
                JsonNode payload = parsePayload(entry.path("payloadJson").asText(""));
                String account = payload.path("account").asText("");
                if (!StringUtils.hasText(account)) {
                    skipped++;
                    continue;
                }
                Optional<AdminKeycloakUser> userOpt = userRepository.findByUsernameIgnoreCase(account.trim());
                if (userOpt.isEmpty()) {
                    skipped++;
                    continue;
                }
                AdminKeycloakUser user = userOpt.get();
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
                    updated++;
                } else {
                    skipped++;
                }
            }
            if (maxSeq > afterSeq) {
                lastSyncedSeq.set(maxSeq);
            }
            return new PullSummary(true, maxSeq, processed, updated, skipped);
        } catch (Exception ex) {
            LOG.warn("State-Pull from dts-mdm failed (non-blocking): {}", ex.getMessage());
            return new PullSummary(true, afterSeq, 0, 0, 0);
        }
    }

    private JsonNode parsePayload(String payloadJson) {
        if (!StringUtils.hasText(payloadJson)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(payloadJson);
        } catch (Exception ex) {
            return objectMapper.createObjectNode();
        }
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public record PullSummary(boolean enabled, long lastSeq, int processed, int updated, int skipped) {}
}
