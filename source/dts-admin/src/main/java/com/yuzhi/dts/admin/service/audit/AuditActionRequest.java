package com.yuzhi.dts.admin.service.audit;

import com.yuzhi.dts.common.audit.ChangeSnapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.util.StringUtils;

public record AuditActionRequest(
    Instant occurredAt,
    String sourceSystem,
    String actorId,
    String actorName,
    List<String> actorRoles,
    String buttonCode,
    String moduleKeyOverride,
    String moduleNameOverride,
    String operationCodeOverride,
    String operationNameOverride,
    AuditOperationKind operationKindOverride,
    AuditResultStatus result,
    String summary,
    String changeRequestRef,
    String clientIp,
    String clientAgent,
    String requestUri,
    String httpMethod,
    Map<String, Object> metadata,
    Map<String, Object> attributes,
    List<AuditTarget> targets,
    List<AuditDetail> details,
    boolean allowSystemActor,
    boolean allowEmptyTargets,
    ChangeSnapshot changeSnapshot,
    String changeResourceType,
    String targetIp,
    String affectedFeature,
    String errorMessage,
    Integer httpStatus,
    Long durationMs
) {
    public AuditActionRequest {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(buttonCode, "buttonCode");
        actorRoles = actorRoles == null ? List.of() : List.copyOf(actorRoles);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        targets = targets == null ? List.of() : List.copyOf(targets);
        details = details == null ? List.of() : List.copyOf(details);
        if (changeResourceType != null && !changeResourceType.isBlank()) {
            changeResourceType = changeResourceType.trim();
        } else {
            changeResourceType = null;
        }
        targetIp = StringUtils.hasText(targetIp) ? targetIp.trim() : null;
        affectedFeature = StringUtils.hasText(affectedFeature) ? affectedFeature.trim() : null;
        errorMessage = StringUtils.hasText(errorMessage) ? errorMessage.trim() : null;
    }

    public AuditActionRequest(
        Instant occurredAt,
        String sourceSystem,
        String actorId,
        String actorName,
        List<String> actorRoles,
        String buttonCode,
        String moduleKeyOverride,
        String moduleNameOverride,
        String operationCodeOverride,
        String operationNameOverride,
        AuditOperationKind operationKindOverride,
        AuditResultStatus result,
        String summary,
        String changeRequestRef,
        String clientIp,
        String clientAgent,
        String requestUri,
        String httpMethod,
        Map<String, Object> metadata,
        Map<String, Object> attributes,
        List<AuditTarget> targets,
        List<AuditDetail> details,
        boolean allowSystemActor,
        boolean allowEmptyTargets,
        ChangeSnapshot changeSnapshot,
        String changeResourceType
    ) {
        this(
            occurredAt,
            sourceSystem,
            actorId,
            actorName,
            actorRoles,
            buttonCode,
            moduleKeyOverride,
            moduleNameOverride,
            operationCodeOverride,
            operationNameOverride,
            operationKindOverride,
            result,
            summary,
            changeRequestRef,
            clientIp,
            clientAgent,
            requestUri,
            httpMethod,
            metadata,
            attributes,
            targets,
            details,
            allowSystemActor,
            allowEmptyTargets,
            changeSnapshot,
            changeResourceType,
            null,
            null,
            null,
            null,
            null
        );
    }

    public static Builder builder(String actorId, String buttonCode) {
        return new Builder(actorId, buttonCode);
    }

    public record AuditTarget(String table, Object id, String label) {}

    public record AuditDetail(String key, Object value) {}

    public static final class Builder {

        private Instant occurredAt;
        private String sourceSystem;
        private final String actorId;
        private final String buttonCode;
        private String actorName;
        private final Set<String> actorRoles = new LinkedHashSet<>();
        private String moduleKeyOverride;
        private String moduleNameOverride;
        private String operationCodeOverride;
        private String operationNameOverride;
        private AuditOperationKind operationKindOverride;
        private AuditResultStatus result = AuditResultStatus.SUCCESS;
        private String summary;
        private String changeRequestRef;
        private String clientIp;
        private String clientAgent;
        private String requestUri;
        private String httpMethod;
        private final Map<String, Object> metadata = new LinkedHashMap<>();
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private final List<AuditTarget> targets = new ArrayList<>();
        private final List<AuditDetail> details = new ArrayList<>();
        private boolean allowSystemActor;
        private boolean allowEmptyTargets;
        private ChangeSnapshot changeSnapshot;
        private String changeResourceType;
        private String targetIp;
        private String affectedFeature;
        private String errorMessage;
        private Integer httpStatus;
        private Long durationMs;

        private Builder(String actorId, String buttonCode) {
            if (!StringUtils.hasText(actorId)) {
                throw new IllegalArgumentException("actorId must not be blank");
            }
            if (!StringUtils.hasText(buttonCode)) {
                throw new IllegalArgumentException("buttonCode must not be blank");
            }
            this.actorId = actorId.trim();
            this.buttonCode = buttonCode.trim().toUpperCase();
        }

        public Builder occurredAt(Instant occurredAt) {
            this.occurredAt = occurredAt;
            return this;
        }

        public Builder sourceSystem(String sourceSystem) {
            this.sourceSystem = sourceSystem;
            return this;
        }

        public Builder actorName(String actorName) {
            this.actorName = actorName;
            return this;
        }

        public Builder actorRoles(Collection<String> roles) {
            if (roles != null) {
                roles.stream().filter(StringUtils::hasText).map(r -> r.trim().toUpperCase()).forEach(actorRoles::add);
            }
            return this;
        }

        public Builder moduleOverride(String moduleKey, String moduleName) {
            this.moduleKeyOverride = moduleKey;
            this.moduleNameOverride = moduleName;
            return this;
        }

        public Builder operationOverride(String code, String name, AuditOperationKind kind) {
            this.operationCodeOverride = code;
            this.operationNameOverride = name;
            this.operationKindOverride = kind;
            return this;
        }

        public Builder result(AuditResultStatus result) {
            if (result != null) {
                this.result = result;
            }
            return this;
        }

        public Builder summary(String summary) {
            this.summary = summary;
            return this;
        }

        public Builder changeRequestRef(String changeRequestRef) {
            this.changeRequestRef = changeRequestRef;
            return this;
        }

        public Builder client(String ip, String agent) {
            this.clientIp = ip;
            this.clientAgent = agent;
            return this;
        }

        public Builder request(String uri, String method) {
            this.requestUri = uri;
            this.httpMethod = method;
            return this;
        }

        public Builder metadata(String key, Object value) {
            if (StringUtils.hasText(key) && value != null) {
                metadata.put(key.trim(), value);
            }
            return this;
        }

        public Builder attribute(String key, Object value) {
            if (StringUtils.hasText(key) && value != null) {
                attributes.put(key.trim(), value);
            }
            return this;
        }

        public Builder target(String table, Object id, String label) {
            if (StringUtils.hasText(table) && id != null) {
                targets.add(new AuditTarget(table.trim(), id, label));
            }
            return this;
        }

        public Builder detail(String key, Object value) {
            if (StringUtils.hasText(key) && value != null) {
                details.add(new AuditDetail(key.trim(), value));
            }
            return this;
        }

        public Builder allowEmptyTargets() {
            this.allowEmptyTargets = true;
            return this;
        }

        public Builder allowSystemActor() {
            this.allowSystemActor = true;
            return this;
        }

        public Builder resourceType(String resourceType) {
            if (StringUtils.hasText(resourceType)) {
                this.changeResourceType = resourceType.trim();
            }
            return this;
        }

        public Builder changeSnapshot(ChangeSnapshot snapshot) {
            if (snapshot != null) {
                this.changeSnapshot = snapshot;
            }
            return this;
        }

        public Builder changeSnapshot(Map<String, Object> before, Map<String, Object> after) {
            Map<String, Object> safeBefore = before == null ? Map.of() : before;
            Map<String, Object> safeAfter = after == null ? Map.of() : after;
            this.changeSnapshot = ChangeSnapshot.of(safeBefore, safeAfter);
            return this;
        }

        public Builder changeSnapshot(Map<String, Object> before, Map<String, Object> after, String resourceType) {
            changeSnapshot(before, after);
            resourceType(resourceType);
            return this;
        }

        public Builder changeSnapshot(ChangeSnapshot snapshot, String resourceType) {
            changeSnapshot(snapshot);
            resourceType(resourceType);
            return this;
        }

        public Builder targetIp(String targetIp) {
            if (StringUtils.hasText(targetIp)) {
                this.targetIp = targetIp.trim();
            }
            return this;
        }

        public Builder affectedFeature(String affectedFeature) {
            if (StringUtils.hasText(affectedFeature)) {
                this.affectedFeature = affectedFeature.trim();
            }
            return this;
        }

        public Builder errorMessage(String errorMessage) {
            if (StringUtils.hasText(errorMessage)) {
                this.errorMessage = errorMessage.trim();
            }
            return this;
        }

        public Builder httpStatus(Integer httpStatus) {
            if (httpStatus != null) {
                this.httpStatus = httpStatus;
            }
            return this;
        }

        public Builder durationMs(Long durationMs) {
            if (durationMs != null) {
                this.durationMs = durationMs;
            }
            return this;
        }

        public AuditActionRequest build() {
            return new AuditActionRequest(
                occurredAt,
                sourceSystem,
                actorId,
                actorName,
                List.copyOf(actorRoles),
                buttonCode,
                moduleKeyOverride,
                moduleNameOverride,
                operationCodeOverride,
                operationNameOverride,
                operationKindOverride,
                result,
                summary,
                changeRequestRef,
                clientIp,
                clientAgent,
                requestUri,
                httpMethod,
                Map.copyOf(metadata),
                Map.copyOf(attributes),
                List.copyOf(targets),
                List.copyOf(details),
                allowSystemActor,
                allowEmptyTargets,
                changeSnapshot,
                changeResourceType,
                targetIp,
                affectedFeature,
                errorMessage,
                httpStatus,
                durationMs
            );
        }
    }
}
