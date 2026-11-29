package com.yuzhi.dts.platform.web.rest.infra;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.YonbipOpmCredentialService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialRequest;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialResult;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/infra/data-sources/yonbip-opm")
public class YonbipOpmCredentialResource {

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)";
    private static final String AUDIT_ACTION = "FOUNDATION_DATASOURCE_REGISTER";
    private static final String AUDIT_RESOURCE_ID = "yonbip-opm-credential";

    private final YonbipOpmCredentialService credentialService;
    private final AuditService auditService;

    private final IngestionAccessDecisionService accessDecision;

    public YonbipOpmCredentialResource(
        YonbipOpmCredentialService credentialService, AuditService auditService, IngestionAccessDecisionService accessDecision
    ) {
        this.credentialService = credentialService;
        this.auditService = auditService;
        this.accessDecision = accessDecision;
    }

    public record BusinessSignatureRequest(UUID dataSourceId, String publicKey, String requestBody) {}

    @PostMapping("/business-signature")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<Map<String, String>>> signBusinessBody(@RequestBody BusinessSignatureRequest request) {
        if (request == null || request.dataSourceId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择已保存的 API 数据源");
        }
        Map<String, Object> props = accessDecision.requireApiDataSourceProperties(request.dataSourceId());
        String signature;
        try {
            signature = credentialService.signManagedBusinessBody(props, request.publicKey(), request.requestBody());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(Map.of("signature", signature)));
    }

    @PostMapping("/credentials")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<YonbipOpmCredentialResult>> generateCredentials(
        @Valid @RequestBody YonbipOpmCredentialRequest request
    ) {
        Map<String, Object> auditDetails = safeAuditMetadata(request);
        try {
            YonbipOpmCredentialResult result = credentialService.generate(request);
            auditDetails.put("summary", "生成用友 OPM 连接凭据");
            auditDetails.put("customBody", !"{}".equals(result.requestBodyUsed()));
            auditService.auditAction(AUDIT_ACTION, AuditStage.SUCCESS, AUDIT_RESOURCE_ID, Map.copyOf(auditDetails));
            return ResponseEntity
                .ok()
                .cacheControl(CacheControl.noStore().mustRevalidate())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(ApiResponses.ok(result));
        } catch (IllegalArgumentException ex) {
            auditDetails.put("summary", "生成用友 OPM 连接凭据失败（参数校验未通过）");
            auditDetails.put("errorType", ex.getClass().getSimpleName());
            auditService.auditAction(AUDIT_ACTION, AuditStage.FAIL, AUDIT_RESOURCE_ID, Map.copyOf(auditDetails));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            auditDetails.put("summary", "生成用友 OPM 连接凭据异常");
            auditDetails.put("errorType", ex.getClass().getSimpleName());
            auditService.auditAction(AUDIT_ACTION, AuditStage.FAIL, AUDIT_RESOURCE_ID, Map.copyOf(auditDetails));
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "用友 OPM 凭据计算失败", ex);
        }
    }

    private static Map<String, Object> safeAuditMetadata(YonbipOpmCredentialRequest request) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (request != null) {
            if (StringUtils.hasText(request.bizCenter())) {
                details.put("bizCenter", request.bizCenter().trim());
            }
            if (StringUtils.hasText(request.clientId())) {
                details.put("clientId", request.clientId().trim());
            }
        }
        return details;
    }
}
