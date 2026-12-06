package com.yuzhi.dts.admin.service.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.common.audit.ChangeSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class AuditV2Service {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final AuditRecorder recorder;
    private final AuditButtonRegistry buttonRegistry;
    private final ChangeSnapshotFormatter changeSnapshotFormatter;
    private final ObjectMapper objectMapper;
    private final AuditActionCatalogService actionCatalogService;

    public AuditV2Service(
        AuditRecorder recorder,
        AuditButtonRegistry buttonRegistry,
        ChangeSnapshotFormatter changeSnapshotFormatter,
        ObjectMapper objectMapper,
        AuditActionCatalogService actionCatalogService
    ) {
        this.recorder = recorder;
        this.buttonRegistry = buttonRegistry;
        this.changeSnapshotFormatter = changeSnapshotFormatter;
        this.objectMapper = objectMapper;
        this.actionCatalogService = actionCatalogService;
    }

    public AuditEntry record(AuditActionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        if ("system".equalsIgnoreCase(request.actorId()) && !request.allowSystemActor()) {
            return null;
        }
        String sourceSystem = normalizeSourceSystem(request.sourceSystem());
        AuditActionCatalogService.ResolvedAction catalogAction = actionCatalogService
            .resolve(sourceSystem, request.buttonCode())
            .orElse(null);
        boolean businessCatalogMiss = catalogAction == null && isBusinessSource(sourceSystem);
        if (businessCatalogMiss) {
            actionCatalogService.recordMiss(request, "NO_CATALOG_MATCH");
        }
        AuditButtonMetadata metadata = businessCatalogMiss ? null : buttonRegistry.resolve(request.buttonCode()).orElse(null);

        String moduleKey = businessCatalogMiss
            ? unclassifiedModuleKey(sourceSystem)
            : firstNonBlank(
                catalogAction != null ? catalogAction.moduleKey() : null,
                request.moduleKeyOverride(),
                metadata != null ? metadata.moduleKey() : null
            );
        if (!StringUtils.hasText(moduleKey)) {
            throw new IllegalStateException("Missing moduleKey for button " + request.buttonCode());
        }
        AuditOperationKind operationKind = catalogAction != null
            ? catalogAction.operationKind()
            : request.operationKindOverride() != null
            ? request.operationKindOverride()
            : metadata != null ? metadata.operationKind() : AuditOperationKind.OTHER;
        boolean allowEmptyTargets = request.allowEmptyTargets() ||
            businessCatalogMiss ||
            (catalogAction != null && catalogAction.allowEmptyTargets()) ||
            (metadata != null && metadata.allowEmptyTargets());

        AuditResultStatus effectiveResult = Optional.ofNullable(request.result()).orElse(AuditResultStatus.SUCCESS);
        AuditRecorder.AuditBuilder builder = recorder
            .start(request.actorId())
            .sourceSystem(sourceSystem)
            .module(moduleKey)
            .actorName(request.actorName())
            .actorRoles(request.actorRoles())
            .result(effectiveResult)
            .changeRequestRef(request.changeRequestRef())
            .buttonCode(request.buttonCode());

        if (allowEmptyTargets) {
            builder.allowEmptyTargets();
        }

        if (request.occurredAt() != null) {
            builder.occurredAt(request.occurredAt());
        }
        String moduleName = businessCatalogMiss
            ? unclassifiedModuleName(sourceSystem)
            : firstNonBlank(
                catalogAction != null ? catalogAction.moduleName() : null,
                request.moduleNameOverride(),
                metadata != null ? metadata.moduleName() : null
            );
        if (StringUtils.hasText(moduleName)) {
            builder.moduleName(moduleName);
        }
        String operationCode = businessCatalogMiss
            ? request.buttonCode()
            : firstNonBlank(
                catalogAction != null ? catalogAction.operationCode() : null,
                request.operationCodeOverride(),
                metadata != null ? metadata.operationCode() : null
            );
        String operationName = businessCatalogMiss
            ? firstNonBlank(request.summary(), request.operationNameOverride(), request.buttonCode())
            : firstNonBlank(
                catalogAction != null ? catalogAction.operationName() : null,
                request.operationNameOverride(),
                metadata != null ? metadata.operationName() : null
            );
        builder.operation(operationCode, operationName, operationKind);

        String summary = resolveSummary(request, catalogAction, metadata);
        if (StringUtils.hasText(summary)) {
            builder.summary(summary);
        }

        builder.client(request.clientIp(), request.clientAgent()).request(request.requestUri(), request.httpMethod());

        String targetIp = resolveTargetIp(request);
        String affectedFeature = resolveAffectedFeature(request, moduleName, moduleKey, operationName, operationCode);
        String errorMessage = resolveErrorMessage(request, effectiveResult, summary);
        Integer httpStatus = resolveHttpStatus(request);
        Long durationMs = resolveDurationMs(request);
        builder
            .targetIp(targetIp)
            .affectedFeature(affectedFeature)
            .errorMessage(errorMessage)
            .httpStatus(httpStatus)
            .durationMs(durationMs);

        request.metadata().forEach(builder::metadata);
        if (catalogAction != null && StringUtils.hasText(catalogAction.resourceType())) {
            builder.metadata("resourceType", catalogAction.resourceType());
        }
        if (businessCatalogMiss) {
            builder.metadata("classificationReason", "NO_CATALOG_MATCH");
        }
        request.attributes().forEach(builder::extraAttribute);

        for (AuditActionRequest.AuditTarget target : request.targets()) {
            builder.target(target.table(), target.id(), target.label());
        }
        if (!allowEmptyTargets) {
            // builder currently enforces emptiness unless allowEmptyTargets
        }

        List<AuditActionRequest.AuditDetail> normalizedDetails = normalizeDetails(request);
        for (AuditActionRequest.AuditDetail detail : normalizedDetails) {
            builder.detail(detail.key(), detail.value());
        }

        if (!allowEmptyTargets) {
            // Ensure at least one target for non-query operations
            if (operationKind != AuditOperationKind.QUERY && request.targets().isEmpty()) {
                throw new IllegalStateException("Targets required for button " + request.buttonCode());
            }
        }

        return builder.emit();
    }

    private String resolveSummary(
        AuditActionRequest request,
        AuditActionCatalogService.ResolvedAction catalogAction,
        AuditButtonMetadata metadata
    ) {
        String requestSummary = request.summary();
        String catalogOperationName = catalogAction != null ? catalogAction.operationName() : null;
        if (
            StringUtils.hasText(catalogOperationName) &&
            isRawActionToken(requestSummary, request.buttonCode(), request.operationCodeOverride())
        ) {
            return catalogOperationName.trim();
        }
        return firstNonBlank(requestSummary, catalogOperationName, metadata != null ? metadata.operationName() : null);
    }

    private String resolveTargetIp(AuditActionRequest request) {
        return firstNonBlank(
            request.targetIp(),
            asString(request.metadata().get("targetIp")),
            asString(request.metadata().get("target_ip")),
            asString(request.metadata().get("serverIp")),
            asString(request.metadata().get("localAddr")),
            asString(request.attributes().get("targetIp")),
            asString(request.attributes().get("target_ip")),
            resolveCurrentRequestLocalAddr(),
            "127.0.0.1"
        );
    }

    private String resolveCurrentRequestLocalAddr() {
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            String localAddr = servlet.getRequest().getLocalAddr();
            if (StringUtils.hasText(localAddr)) {
                return localAddr.trim();
            }
        }
        return null;
    }

    private String resolveAffectedFeature(
        AuditActionRequest request,
        String moduleName,
        String moduleKey,
        String operationName,
        String operationCode
    ) {
        String explicit = firstNonBlank(
            request.affectedFeature(),
            asString(request.metadata().get("affectedFeature")),
            asString(request.metadata().get("affected_feature")),
            asString(request.attributes().get("affectedFeature")),
            asString(request.attributes().get("affected_feature"))
        );
        if (StringUtils.hasText(explicit)) {
            return explicit;
        }
        String moduleLabel = firstNonBlank(moduleName, moduleKey);
        String operationLabel = firstNonBlank(operationName, operationCode);
        if (StringUtils.hasText(moduleLabel) && StringUtils.hasText(operationLabel)) {
            return moduleLabel.equalsIgnoreCase(operationLabel) ? moduleLabel : moduleLabel + " / " + operationLabel;
        }
        return firstNonBlank(moduleLabel, operationLabel);
    }

    private String resolveErrorMessage(AuditActionRequest request, AuditResultStatus effectiveResult, String summary) {
        if (StringUtils.hasText(request.errorMessage())) {
            return request.errorMessage().trim();
        }
        if (effectiveResult == AuditResultStatus.SUCCESS) {
            return null;
        }
        String fromContext = firstNonBlank(
            asString(request.metadata().get("errorReason")),
            asString(request.metadata().get("error_reason")),
            asString(request.metadata().get("errorMessage")),
            asString(request.metadata().get("error_message")),
            asString(request.metadata().get("failureReason")),
            asString(request.metadata().get("reason")),
            asString(request.metadata().get("error")),
            asString(request.metadata().get("errorCode")),
            asString(request.attributes().get("errorReason")),
            asString(request.attributes().get("error_reason")),
            asString(request.attributes().get("errorMessage")),
            asString(request.attributes().get("error_message")),
            asString(request.attributes().get("failureReason")),
            asString(request.attributes().get("reason")),
            asString(request.attributes().get("error")),
            extractErrorFromDetails(request.details())
        );
        if (StringUtils.hasText(fromContext)) {
            return fromContext;
        }
        return firstNonBlank(summary, "操作" + effectiveResult.displayName());
    }

    private String extractErrorFromDetails(List<AuditActionRequest.AuditDetail> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        for (AuditActionRequest.AuditDetail detail : details) {
            if (detail == null || !StringUtils.hasText(detail.key()) || detail.value() == null) {
                continue;
            }
            String key = detail.key().trim();
            if (
                "errorReason".equals(key) ||
                "error_reason".equals(key) ||
                "errorMessage".equals(key) ||
                "error_message".equals(key) ||
                "failureReason".equals(key) ||
                "reason".equals(key) ||
                "error".equals(key)
            ) {
                String value = asString(detail.value());
                if (StringUtils.hasText(value)) {
                    return value;
                }
            }
            if (detail.value() instanceof Map<?, ?> map) {
                String nested = firstNonBlank(
                    asString(map.get("errorReason")),
                    asString(map.get("error_reason")),
                    asString(map.get("errorMessage")),
                    asString(map.get("error_message")),
                    asString(map.get("failureReason")),
                    asString(map.get("reason")),
                    asString(map.get("error")),
                    asString(map.get("errorCode"))
                );
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
        }
        return null;
    }

    private Integer resolveHttpStatus(AuditActionRequest request) {
        if (request.httpStatus() != null) {
            return request.httpStatus();
        }
        return firstPositiveInt(
            request.metadata().get("httpStatus"),
            request.metadata().get("http_status"),
            request.metadata().get("statusCode"),
            request.attributes().get("httpStatus"),
            request.attributes().get("http_status")
        );
    }

    private Long resolveDurationMs(AuditActionRequest request) {
        if (request.durationMs() != null) {
            return request.durationMs();
        }
        return firstNonNegativeLong(
            request.metadata().get("durationMs"),
            request.metadata().get("duration_ms"),
            request.metadata().get("elapsedMs"),
            request.attributes().get("durationMs"),
            request.attributes().get("duration_ms")
        );
    }

    private Integer firstPositiveInt(Object... candidates) {
        if (candidates == null) {
            return null;
        }
        for (Object candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (candidate instanceof Number num) {
                int val = num.intValue();
                if (val > 0) {
                    return val;
                }
            } else if (candidate instanceof CharSequence text) {
                String trimmed = text.toString().trim();
                if (!trimmed.isEmpty()) {
                    try {
                        int val = Integer.parseInt(trimmed);
                        if (val > 0) {
                            return val;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    private Long firstNonNegativeLong(Object... candidates) {
        if (candidates == null) {
            return null;
        }
        for (Object candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (candidate instanceof Number num) {
                long val = num.longValue();
                if (val >= 0L) {
                    return val;
                }
            } else if (candidate instanceof CharSequence text) {
                String trimmed = text.toString().trim();
                if (!trimmed.isEmpty()) {
                    try {
                        long val = Long.parseLong(trimmed);
                        if (val >= 0L) {
                            return val;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    private boolean isRawActionToken(String value, String... references) {
        if (!StringUtils.hasText(value)) {
            return false;
        }
        String normalized = value.trim();
        if (references != null) {
            for (String reference : references) {
                if (StringUtils.hasText(reference) && normalized.equalsIgnoreCase(reference.trim())) {
                    return true;
                }
            }
        }
        return normalized.matches("[A-Z][A-Z0-9_:.\\-]{2,}");
    }

    private List<AuditActionRequest.AuditDetail> normalizeDetails(AuditActionRequest request) {
        List<AuditActionRequest.AuditDetail> normalized = new ArrayList<>();
        if (request == null) {
            return normalized;
        }
        List<AuditActionRequest.AuditDetail> original = request.details() == null ? List.of() : request.details();
        ChangeSnapshot snapshot = request.changeSnapshot();
        Map<String, Object> before = null;
        Map<String, Object> after = null;
        Object summaryValue = null;

        for (AuditActionRequest.AuditDetail detail : original) {
            if (detail == null || !StringUtils.hasText(detail.key())) {
                continue;
            }
            String key = detail.key();
            Object value = detail.value();
            if ("changeSnapshot".equals(key)) {
                snapshot = preferSnapshot(snapshot, value);
                continue;
            }
            if ("changeSummary".equals(key)) {
                summaryValue = value;
                continue;
            }
            if ("before".equals(key)) {
                Map<String, Object> map = toStringKeyMap(value);
                if (!map.isEmpty()) {
                    before = map;
                    value = map;
                }
            } else if ("after".equals(key)) {
                Map<String, Object> map = toStringKeyMap(value);
                if (!map.isEmpty()) {
                    after = map;
                    value = map;
                }
            }
            normalized.add(new AuditActionRequest.AuditDetail(key, value));
        }

        if (snapshot == null && (before != null || after != null)) {
            snapshot = ChangeSnapshot.of(before != null ? before : Map.of(), after != null ? after : Map.of());
        } else if (snapshot != null && !snapshotHasContent(snapshot) && (before != null || after != null)) {
            ChangeSnapshot candidate = ChangeSnapshot.of(
                before != null ? before : snapshot.getBefore(),
                after != null ? after : snapshot.getAfter()
            );
            if (snapshotHasContent(candidate)) {
                snapshot = candidate;
            }
        }

        String resourceType = resolveResourceType(request);
        if (snapshot != null && snapshotHasContent(snapshot)) {
            Map<String, Object> snapshotMap = snapshot.toMap();
            normalized.add(new AuditActionRequest.AuditDetail("changeSnapshot", snapshotMap));
            List<Map<String, String>> summaryList = changeSnapshotFormatter != null
                ? changeSnapshotFormatter.format(snapshot, resourceType)
                : List.of();
            if (!summaryList.isEmpty() && (summaryValue == null || isSummaryEmpty(summaryValue))) {
                summaryValue = summaryList;
            }
        }

        if (summaryValue != null && !isSummaryEmpty(summaryValue)) {
            normalized.add(new AuditActionRequest.AuditDetail("changeSummary", summaryValue));
        }

        return normalized;
    }

    private ChangeSnapshot preferSnapshot(ChangeSnapshot current, Object candidate) {
        ChangeSnapshot extracted = extractSnapshot(candidate);
        if (extracted == null) {
            return current;
        }
        if (current == null) {
            return extracted;
        }
        if (!snapshotHasContent(current) && snapshotHasContent(extracted)) {
            return extracted;
        }
        return current;
    }

    private ChangeSnapshot extractSnapshot(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof ChangeSnapshot snapshot) {
            return snapshot;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> normalized = toStringKeyMap(map);
            if (!normalized.isEmpty()) {
                return ChangeSnapshot.fromMap(normalized);
            }
            return null;
        }
        if (value instanceof CharSequence text) {
            String json = text.toString().trim();
            if (json.isEmpty()) {
                return null;
            }
            if (objectMapper != null) {
                try {
                    Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
                    return ChangeSnapshot.fromMap(parsed);
                } catch (Exception ignored) {}
            }
            return null;
        }
        return null;
    }

    private boolean snapshotHasContent(ChangeSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        return snapshot.hasChanges() || !snapshot.getBefore().isEmpty() || !snapshot.getAfter().isEmpty();
    }

    private Map<String, Object> toStringKeyMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (value instanceof ChangeSnapshot snapshot) {
            return snapshot.toMap();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                if (k != null) {
                    result.put(String.valueOf(k), v);
                }
            });
            return result;
        }
        if (value instanceof CharSequence text) {
            return readJsonMap(text.toString());
        }
        return Map.of();
    }

    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank() || objectMapper == null) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private boolean isSummaryEmpty(Object summary) {
        if (summary == null) {
            return true;
        }
        if (summary instanceof CharSequence text) {
            return text.toString().trim().isEmpty();
        }
        if (summary instanceof List<?> list) {
            if (list.isEmpty()) {
                return true;
            }
            return list.stream().allMatch(this::isSummaryEmpty);
        }
        if (summary instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }

    private String resolveResourceType(AuditActionRequest request) {
        if (request == null) {
            return null;
        }
        String candidate = firstNonBlank(
            request.changeResourceType(),
            asString(request.metadata().get("resourceType")),
            asString(request.metadata().get("resource_type")),
            asString(request.attributes().get("resourceType")),
            asString(request.attributes().get("resource_type"))
        );
        if (!StringUtils.hasText(candidate)) {
            candidate = deriveResourceTypeFromButtonCode(request.buttonCode());
        }
        candidate = canonicalizeResourceType(candidate);
        return candidate;
    }

    private String asString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        return value.toString();
    }

    private String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (StringUtils.hasText(candidate)) {
                return candidate.trim();
            }
        }
        return null;
    }

    private String normalizeSourceSystem(String sourceSystem) {
        return StringUtils.hasText(sourceSystem) ? sourceSystem.trim().toLowerCase(Locale.ROOT) : "admin";
    }

    private boolean isBusinessSource(String sourceSystem) {
        return (
            "platform".equalsIgnoreCase(sourceSystem) ||
            "analytics".equalsIgnoreCase(sourceSystem) ||
            "ingestion".equalsIgnoreCase(sourceSystem)
        );
    }

    private String unclassifiedModuleKey(String sourceSystem) {
        if ("analytics".equalsIgnoreCase(sourceSystem)) {
            return "analytics.unclassified";
        }
        if ("ingestion".equalsIgnoreCase(sourceSystem)) {
            return "ingestion.unclassified";
        }
        return "platform.unclassified";
    }

    private String unclassifiedModuleName(String sourceSystem) {
        if ("analytics".equalsIgnoreCase(sourceSystem)) {
            return "未分类分析操作";
        }
        if ("ingestion".equalsIgnoreCase(sourceSystem)) {
            return "未分类接入操作";
        }
        return "未分类业务操作";
    }

    private String deriveResourceTypeFromButtonCode(String buttonCode) {
        if (!StringUtils.hasText(buttonCode)) {
            return null;
        }
        String normalized = buttonCode.trim().toUpperCase(Locale.ROOT);
        String[] parts = normalized.split("_");
        if (parts.length < 2) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) {
            String part = parts[i];
            if (part == null || part.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('_');
            }
            sb.append(part);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String canonicalizeResourceType(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (KNOWN_RESOURCE_TYPES.contains(normalized)) {
            return normalized;
        }
        String direct = RESOURCE_TYPE_ALIASES.get(normalized);
        if (direct != null) {
            return direct;
        }
        if (normalized.contains("ROLE_ASSIGN")) {
            return "ROLE_ASSIGNMENT";
        }
        if (normalized.contains("CUSTOM_ROLE")) {
            return "CUSTOM_ROLE";
        }
        if (normalized.contains("PORTAL_MENU") || normalized.endsWith("_MENU") || normalized.contains("MENU_")) {
            return "PORTAL_MENU";
        }
        if (normalized.contains("MENU") && !normalized.contains("PERMISSION")) {
            return "PORTAL_MENU";
        }
        if (normalized.contains("ROLE")) {
            return "ROLE";
        }
        if (normalized.contains("USER")) {
            return "USER";
        }
        if (normalized.contains("GROUP")) {
            return "GROUP";
        }
        if (normalized.contains("ORGANIZATION") || normalized.contains("ORG")) {
            return "ORG";
        }
        if (normalized.contains("DATA_SOURCE") || normalized.contains("DATASOURCE")) {
            return "INFRA_DATA_SOURCE";
        }
        if (normalized.contains("SYSTEM_CONFIG") || normalized.contains("SYS_CONFIG")) {
            return "SYSTEM_CONFIG";
        }
        if (normalized.contains("DATASET")) {
            return "CATALOG_DATASET";
        }
        if (normalized.contains("CHANGE_REQUEST")) {
            return "CHANGE_REQUEST";
        }
        if (normalized.contains("APPROVAL")) {
            return "APPROVAL";
        }
        if (normalized.contains("PERMISSION")) {
            return "PERMISSION";
        }
        return normalized;
    }

    private static final Map<String, String> RESOURCE_TYPE_ALIASES = Map.ofEntries(
        Map.entry("ADMIN_USER", "USER"),
        Map.entry("ADMIN_USER_MANAGEMENT", "USER"),
        Map.entry("AUTH_USER", "USER"),
        Map.entry("ADMIN_ROLE", "ROLE"),
        Map.entry("ADMIN_ROLE_MANAGEMENT", "ROLE"),
        Map.entry("PLATFORM_ROLE", "ROLE"),
        Map.entry("ADMIN_CUSTOM_ROLE", "CUSTOM_ROLE"),
        Map.entry("ADMIN_ROLE_ASSIGNMENT", "ROLE_ASSIGNMENT"),
        Map.entry("ADMIN_PORTAL_MENU", "PORTAL_MENU"),
        Map.entry("ADMIN_MENU", "PORTAL_MENU"),
        Map.entry("MENU_MANAGEMENT", "PORTAL_MENU"),
        Map.entry("ADMIN_GROUP", "GROUP"),
        Map.entry("ADMIN_ORG", "ORG"),
        Map.entry("ADMIN_ORGANIZATION", "ORG"),
        Map.entry("ADMIN_DATA_SOURCE", "INFRA_DATA_SOURCE"),
        Map.entry("ADMIN_DATASET", "CATALOG_DATASET"),
        Map.entry("ADMIN_SYSTEM_CONFIG", "SYSTEM_CONFIG"),
        Map.entry("ADMIN_CHANGE_REQUEST", "CHANGE_REQUEST"),
        Map.entry("ADMIN_APPROVAL", "APPROVAL")
    );

    private static final Set<String> KNOWN_RESOURCE_TYPES = Set.of(
        "USER",
        "ROLE",
        "CUSTOM_ROLE",
        "ROLE_ASSIGNMENT",
        "PORTAL_MENU",
        "MENU",
        "GROUP",
        "ORG",
        "INFRA_DATA_SOURCE",
        "SYSTEM_CONFIG",
        "CATALOG_DATASET",
        "CHANGE_REQUEST",
        "APPROVAL",
        "PERMISSION"
    );
}
