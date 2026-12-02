package com.yuzhi.dts.admin.service.openmdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.service.OrganizationService;
import com.yuzhi.dts.admin.service.dept.DepartmentCodeException;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriUtils;

/**
 * F6/S3-S4: Opt-in authoritative write client from {@code dts-admin} to standalone {@code dts-mdm}.
 *
 * <p>Disabled by default ({@code dts.mdm.write-routing-enabled=false}). When enabled with a non-blank
 * {@code dts.mdm.base-url}, all organization maintenance, person department transfers, and institutional
 * MDM sync writes are committed to {@code dts-mdm} FIRST; any rejection (409/422/403/4xx/5xx) or
 * transport failure propagates an {@link MdmAuthorityWriteException} immediately so local snapshots are
 * never written out-of-sync with the authoritative store.</p>
 */
@Service
public class MdmAuthorityWriteClient {

    public static final String SERVICE_HEADER = "X-DTS-Service";
    public static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    public static final String ACTOR_HEADER = "X-DTS-Actor";
    public static final String CALLER_SERVICE_NAME = "dts-admin";

    private static final Logger LOG = LoggerFactory.getLogger(MdmAuthorityWriteClient.class);
    private static final Set<String> ENABLED_TOKENS = Set.of("1", "ACTIVE", "ENABLED", "TRUE");
    private static final Set<String> DISABLED_TOKENS = Set.of("0", "INACTIVE", "DISABLED", "FALSE");

    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final String mdmBaseUrl;
    private final String mdmServiceToken;
    private final boolean writeRoutingEnabled;

    @Autowired
    public MdmAuthorityWriteClient(
        ObjectMapper objectMapper,
        @Value("${dts.mdm.base-url:}") String mdmBaseUrl,
        @Value("${dts.mdm.service-token:}") String mdmServiceToken,
        @Value("${dts.mdm.write-routing-enabled:false}") boolean writeRoutingEnabled
    ) {
        this(objectMapper, new RestTemplate(), mdmBaseUrl, mdmServiceToken, writeRoutingEnabled);
    }

    public MdmAuthorityWriteClient(
        ObjectMapper objectMapper,
        RestTemplate restTemplate,
        String mdmBaseUrl,
        String mdmServiceToken,
        boolean writeRoutingEnabled
    ) {
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.mdmBaseUrl = mdmBaseUrl == null ? "" : mdmBaseUrl.trim();
        this.mdmServiceToken = mdmServiceToken == null ? "" : mdmServiceToken.trim();
        this.writeRoutingEnabled = writeRoutingEnabled;
    }

    /** Returns {@code true} only when authoritative write routing is explicitly enabled and configured. */
    public boolean isWriteRoutingActive() {
        return writeRoutingEnabled && StringUtils.hasText(mdmBaseUrl);
    }

    public void createOrganization(
        String deptCode,
        String name,
        String parentCode,
        String description,
        String actor
    ) {
        if (!isWriteRoutingActive()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (StringUtils.hasText(deptCode)) {
            body.put("deptCode", deptCode.trim());
        }
        if (StringUtils.hasText(name)) {
            body.put("deptName", name.trim());
        }
        if (StringUtils.hasText(parentCode)) {
            body.put("parentDeptCode", parentCode.trim());
        }
        if (StringUtils.hasText(description)) {
            body.put("description", description.trim());
        }
        body.put("sourceType", "LOCAL");
        body.put("maintenanceOwner", "LOCAL");
        body.put("enabled", Boolean.TRUE);
        body.put("enforceLocalPrefix", Boolean.FALSE);

        String url = stripTrailingSlash(mdmBaseUrl) + "/api/internal/mdm/v1/orgs";
        exchangeWrite("createOrganization", HttpMethod.POST, url, body, actor);
    }

    public void updateOrganization(
        String deptCode,
        String name,
        String parentCode,
        String status,
        String description,
        String actor
    ) {
        if (!isWriteRoutingActive()) {
            return;
        }
        String cleanCode = requireNonBlank(deptCode, "DEPT_CODE_REQUIRED", "更新组织时部门编码不能为空");
        Map<String, Object> body = new LinkedHashMap<>();
        if (StringUtils.hasText(name)) {
            body.put("deptName", name.trim());
        }
        if (parentCode != null) {
            body.put("parentDeptCode", parentCode.trim());
        }
        Boolean enabled = parseOptionalEnabled(status);
        if (enabled != null) {
            body.put("enabled", enabled);
        }
        if (description != null) {
            body.put("description", description);
        }

        String url =
            stripTrailingSlash(mdmBaseUrl) +
            "/api/internal/mdm/v1/orgs/" +
            UriUtils.encodePathSegment(cleanCode, StandardCharsets.UTF_8);
        exchangeWrite("updateOrganization", HttpMethod.PUT, url, body, actor);
    }

    public void disableOrganization(String deptCode, String actor) {
        if (!isWriteRoutingActive()) {
            return;
        }
        String cleanCode = requireNonBlank(deptCode, "DEPT_CODE_REQUIRED", "停用组织时部门编码不能为空");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enabled", Boolean.FALSE);

        String url =
            stripTrailingSlash(mdmBaseUrl) +
            "/api/internal/mdm/v1/orgs/" +
            UriUtils.encodePathSegment(cleanCode, StandardCharsets.UTF_8);
        exchangeWrite("disableOrganization", HttpMethod.PUT, url, body, actor);
    }

    public void updatePersonDepartment(String account, String personCode, String deptCode, String actor) {
        if (!isWriteRoutingActive()) {
            return;
        }
        String cleanDept = requireNonBlank(deptCode, "DEPT_CODE_REQUIRED", "调部门目标编码不能为空");
        if (!StringUtils.hasText(account) && !StringUtils.hasText(personCode)) {
            throw new MdmAuthorityWriteException(
                "PERSON_IDENTIFIER_REQUIRED",
                HttpStatus.BAD_REQUEST,
                "调部门时账号与人员编码不能同时为空"
            );
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (StringUtils.hasText(account)) {
            body.put("account", account.trim());
        }
        if (StringUtils.hasText(personCode)) {
            body.put("personCode", personCode.trim());
        }
        body.put("deptCode", cleanDept);

        String url = stripTrailingSlash(mdmBaseUrl) + "/api/internal/mdm/v1/persons/department";
        exchangeWrite("updatePersonDepartment", HttpMethod.PUT, url, body, actor);
    }

    public void syncInstitutionalOrganizations(List<OrganizationService.MdmOrgRecord> records, String actor) {
        if (!isWriteRoutingActive() || records == null || records.isEmpty()) {
            return;
        }
        List<Map<String, Object>> orgs = new ArrayList<>(records.size());
        for (OrganizationService.MdmOrgRecord record : records) {
            if (record == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("deptCode", record.deptCode());
            item.put("parentCode", record.parentCode());
            item.put("deptName", record.deptName());
            item.put("shortName", record.shortName());
            item.put("orgCode", record.orgCode());
            item.put("type", record.type());
            item.put("status", record.status());
            item.put("sort", record.sort());
            orgs.add(item);
        }
        if (orgs.isEmpty()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchId", "admin-orgs-" + UUID.randomUUID().toString().substring(0, 8));
        body.put("orgs", orgs);

        String url = stripTrailingSlash(mdmBaseUrl) + "/api/internal/mdm/v1/mdm-sync";
        exchangeWrite("syncInstitutionalOrganizations", HttpMethod.POST, url, body, actor);
    }

    public void syncInstitutionalPersons(List<PersonnelPayload> records, String actor) {
        if (!isWriteRoutingActive() || records == null || records.isEmpty()) {
            return;
        }
        List<Map<String, Object>> persons = new ArrayList<>(records.size());
        for (PersonnelPayload record : records) {
            if (record == null) {
                continue;
            }
            Map<String, Object> attrs = record.safeAttributes();
            String userCode = StringUtils.hasText(record.personCode()) ? record.personCode().trim() : trimToNull(record.account());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userCode", userCode);
            item.put("account", trimToNull(record.account()));
            item.put("userName", trimToNull(record.fullName()));
            item.put("deptCode", trimToNull(record.deptCode()));
            item.put("orgCode", firstText(attrs.get("orgCode"), attrs.get("org_code")));
            item.put("diepId", StringUtils.hasText(record.externalId()) ? record.externalId().trim() : firstText(attrs.get("diepId")));
            item.put("title", trimToNull(record.title()));
            item.put("sort", StringUtils.hasText(record.grade()) ? record.grade().trim() : firstText(attrs.get("sort")));
            item.put("email", trimToNull(record.email()));
            item.put("phone", trimToNull(record.phone()));
            Object securityLevel = attrs.getOrDefault("securityLevel", attrs.get("person_security_level"));
            if (securityLevel != null) {
                item.put("securityLevel", securityLevel);
            }
            Object status = attrs.containsKey("status") ? attrs.get("status") : trimToNull(record.status());
            if (status != null) {
                item.put("status", status);
            }
            Object partnerCodes = attrs.getOrDefault("partnerCodes", attrs.get("partner_codes"));
            if (partnerCodes != null) {
                item.put("partnerCodes", partnerCodes);
            }
            if (!attrs.isEmpty()) {
                item.put("rawAttributes", attrs);
            }
            persons.add(item);
        }
        if (persons.isEmpty()) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchId", "admin-persons-" + UUID.randomUUID().toString().substring(0, 8));
        body.put("persons", persons);

        String url = stripTrailingSlash(mdmBaseUrl) + "/api/internal/mdm/v1/mdm-sync";
        exchangeWrite("syncInstitutionalPersons", HttpMethod.POST, url, body, actor);
    }

    private void exchangeWrite(
        String operation,
        HttpMethod method,
        String url,
        Map<String, Object> body,
        String actor
    ) {
        HttpHeaders headers = buildHeaders(actor);
        String jsonPayload;
        try {
            jsonPayload = objectMapper.writeValueAsString(body);
        } catch (Exception ex) {
            throw new MdmAuthorityWriteException(
                "MDM_PAYLOAD_SERIALIZATION_ERROR",
                HttpStatus.INTERNAL_SERVER_ERROR,
                "序列化主数据权威写请求失败 (" + operation + "): " + ex.getMessage(),
                ex
            );
        }
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                url,
                method,
                new HttpEntity<>(jsonPayload, headers),
                String.class
            );
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw buildHttpRejectionException(operation, response.getStatusCode().value(), response.getBody(), null);
            }
            validateSuccessEnvelope(operation, response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn(
                "dts-mdm authority write rejected operation={} status={} url={}",
                operation,
                ex.getStatusCode().value(),
                url
            );
            throw buildHttpRejectionException(operation, ex.getStatusCode().value(), ex.getResponseBodyAsString(), ex);
        } catch (MdmAuthorityWriteException ex) {
            throw ex;
        } catch (RestClientException ex) {
            LOG.warn("dts-mdm authority write transport failure operation={} url={}: {}", operation, url, ex.getMessage());
            throw new MdmAuthorityWriteException(
                "MDM_AUTHORITY_UNAVAILABLE",
                HttpStatus.BAD_GATEWAY,
                "主数据权威服务调用失败 (" + operation + "): " + ex.getMessage(),
                ex
            );
        }
    }

    private HttpHeaders buildHeaders(String actor) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.set(SERVICE_HEADER, CALLER_SERVICE_NAME);
        if (StringUtils.hasText(mdmServiceToken)) {
            headers.set(SERVICE_TOKEN_HEADER, mdmServiceToken);
        }
        if (StringUtils.hasText(actor)) {
            headers.set(ACTOR_HEADER, actor.trim());
        }
        return headers;
    }

    private void validateSuccessEnvelope(String operation, String responseBody) {
        if (!StringUtils.hasText(responseBody)) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            if (root != null && root.has("status") && root.get("status").isInt() && root.get("status").asInt() < 0) {
                String code = root.path("code").asText("MDM_AUTHORITY_REJECTED");
                String msg = root.path("message").asText("主数据服务拒绝写入 (" + operation + ")");
                throw new MdmAuthorityWriteException(code, HttpStatus.UNPROCESSABLE_ENTITY, msg);
            }
        } catch (MdmAuthorityWriteException ex) {
            throw ex;
        } catch (Exception ignored) {
            // Non-JSON 2xx response body is tolerated as long as HTTP status succeeded.
        }
    }

    private MdmAuthorityWriteException buildHttpRejectionException(
        String operation,
        int statusCode,
        String responseBody,
        Throwable cause
    ) {
        HttpStatus resolvedStatus = HttpStatus.resolve(statusCode);
        HttpStatus httpStatus = resolvedStatus != null ? resolvedStatus : HttpStatus.BAD_GATEWAY;
        String errorCode = "MDM_AUTHORITY_HTTP_" + statusCode;
        String message = "主数据权威服务拒绝写入 (" + operation + ", HTTP " + statusCode + ")";
        if (StringUtils.hasText(responseBody)) {
            try {
                JsonNode root = objectMapper.readTree(responseBody);
                if (root != null && root.isObject()) {
                    String parsedCode = trimToNull(root.path("code").asText(null));
                    String parsedMsg = trimToNull(root.path("message").asText(null));
                    if (parsedCode != null) {
                        errorCode = parsedCode;
                    }
                    if (parsedMsg != null) {
                        message = parsedMsg;
                    }
                }
            } catch (Exception ignored) {
                // Fall back to default message when error body is plain text.
            }
        }
        return new MdmAuthorityWriteException(errorCode, httpStatus, message, cause);
    }

    private static Boolean parseOptionalEnabled(String status) {
        String clean = trimToNull(status);
        if (clean == null) {
            return null;
        }
        String upper = clean.toUpperCase(Locale.ROOT);
        if (ENABLED_TOKENS.contains(upper)) {
            return Boolean.TRUE;
        }
        if (DISABLED_TOKENS.contains(upper)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static String requireNonBlank(String value, String errorCode, String message) {
        String clean = trimToNull(value);
        if (clean == null) {
            throw new MdmAuthorityWriteException(errorCode, HttpStatus.BAD_REQUEST, message);
        }
        return clean;
    }

    private static String firstText(Object... candidates) {
        if (candidates == null) {
            return null;
        }
        for (Object candidate : candidates) {
            if (candidate != null) {
                String clean = trimToNull(String.valueOf(candidate));
                if (clean != null) {
                    return clean;
                }
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    /**
     * Structured runtime exception thrown when {@code dts-mdm} rejects or fails an authoritative write.
     * Extends {@link DepartmentCodeException} so existing REST handlers preserve HTTP status and error code.
     */
    public static class MdmAuthorityWriteException extends DepartmentCodeException {

        public MdmAuthorityWriteException(String errorCode, HttpStatus httpStatus, String message) {
            super(errorCode, httpStatus, message);
        }

        public MdmAuthorityWriteException(String errorCode, HttpStatus httpStatus, String message, Throwable cause) {
            super(errorCode, httpStatus, message);
            if (cause != null) {
                initCause(cause);
            }
        }
    }
}
