package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService;
import com.yuzhi.dts.platform.service.permission.AssetAccessRegistrationService;
import com.yuzhi.dts.platform.service.permission.AssetAccessRegistrationService.RegistrationCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.AccessibleAssetsResult;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.AssetRef;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.GrantCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.PermissionCheckCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.PermissionDecision;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.PermissionResult;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.ScreenScopeCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.ScreenScopeDecision;
import com.yuzhi.dts.platform.service.permission.dto.AssetGrantDto;
import com.yuzhi.dts.platform.service.permission.AssetPermissionAuditService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.lang.Nullable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/internal/asset-permission")
public class AssetPermissionInternalResource {

    private static final Logger log = LoggerFactory.getLogger(AssetPermissionInternalResource.class);
    private static final int MAX_BATCH_SIZE = 200;

    private final AssetPermissionService permissionService;
    private final AssetPermissionAuditService auditService;
    private final CatalogDatasetRepository datasetRepository;
    private final CatalogRowFilterRuleRepository rowFilterRuleRepository;
    private final CatalogMaskingRuleRepository maskingRuleRepository;
    private final MeterRegistry meterRegistry;
    private final AssetAccessRegistrationService registrationService;
    private final PortalSessionRegistry sessionRegistry;
    private final DatasetRowColumnPolicyEvaluator policyEvaluator;

    public AssetPermissionInternalResource(
        AssetPermissionService permissionService,
        AssetPermissionAuditService auditService,
        CatalogDatasetRepository datasetRepository,
        CatalogRowFilterRuleRepository rowFilterRuleRepository,
        CatalogMaskingRuleRepository maskingRuleRepository,
        MeterRegistry meterRegistry
    ) {
        this(
            permissionService,
            auditService,
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            meterRegistry,
            null,
            null,
            null
        );
    }

    public AssetPermissionInternalResource(
        AssetPermissionService permissionService,
        AssetPermissionAuditService auditService,
        CatalogDatasetRepository datasetRepository,
        CatalogRowFilterRuleRepository rowFilterRuleRepository,
        CatalogMaskingRuleRepository maskingRuleRepository,
        MeterRegistry meterRegistry,
        AssetAccessRegistrationService registrationService
    ) {
        this(
            permissionService,
            auditService,
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            meterRegistry,
            registrationService,
            null,
            null
        );
    }

    public AssetPermissionInternalResource(
        AssetPermissionService permissionService,
        AssetPermissionAuditService auditService,
        CatalogDatasetRepository datasetRepository,
        CatalogRowFilterRuleRepository rowFilterRuleRepository,
        CatalogMaskingRuleRepository maskingRuleRepository,
        MeterRegistry meterRegistry,
        @Nullable AssetAccessRegistrationService registrationService,
        @Nullable PortalSessionRegistry sessionRegistry
    ) {
        this(
            permissionService,
            auditService,
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            meterRegistry,
            registrationService,
            sessionRegistry,
            null
        );
    }

    @Autowired
    public AssetPermissionInternalResource(
        AssetPermissionService permissionService,
        AssetPermissionAuditService auditService,
        CatalogDatasetRepository datasetRepository,
        CatalogRowFilterRuleRepository rowFilterRuleRepository,
        CatalogMaskingRuleRepository maskingRuleRepository,
        MeterRegistry meterRegistry,
        @Nullable AssetAccessRegistrationService registrationService,
        @Nullable PortalSessionRegistry sessionRegistry,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator
    ) {
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.datasetRepository = datasetRepository;
        this.rowFilterRuleRepository = rowFilterRuleRepository;
        this.maskingRuleRepository = maskingRuleRepository;
        this.meterRegistry = meterRegistry;
        this.registrationService = registrationService;
        this.sessionRegistry = sessionRegistry;
        this.policyEvaluator = policyEvaluator;
    }

    @PostMapping("/check")
    public ResponseEntity<CheckResponse> check(@RequestBody CheckRequest request) {
        PermissionCheckCommand command = new PermissionCheckCommand(
            request.username(),
            request.userRoles(),
            request.userDeptCode(),
            request.userClassification(),
            request.asset() != null ? request.asset().type() : null,
            request.asset() != null ? request.asset().id() : null,
            request.asset() != null ? request.asset().key() : null,
            request.action(),
            request.assetClassification()
        );
        PermissionDecision result = isAnalyticsAssetAuthorization(request)
            ? permissionService.checkAuthorization(command)
            : permissionService.checkAction(command);
        auditService.recordDecision(result, request.username(), currentActor());
        return ResponseEntity.ok(
            new CheckResponse(
                result.allowed(),
                result.permission(),
                result.reason(),
                result.requiredPermission(),
                result.action(),
                result.assetType(),
                result.assetId(),
                result.assetKey(),
                result.classificationDecision(),
                result.grantSource(),
                result.reasonCode(),
                result.reasonDetail(),
                result.suggestedRemediation(),
                result.deniedAt()
            )
        );
    }

    @PostMapping("/policy")
    public ResponseEntity<PolicyResponse> policy(@RequestBody CheckRequest request) {
        return policyInternal(request, false);
    }

    public ResponseEntity<PolicyResponse> policyV1(@RequestBody CheckRequest request) {
        return policyInternal(request, true);
    }

    ResponseEntity<PolicyResponse> policyInternal(CheckRequest request, boolean forbiddenOnDenied) {
        Optional<CatalogDataset> dataset = resolveDataset(request.asset());
        AssetRefDto permissionAsset = dataset
            .map(value -> new AssetRefDto("DATASET", value.getId().toString(),
                firstText(request.asset().key(), request.asset().id())))
            .orElse(request.asset());
        PermissionCheckCommand policyCommand = new PermissionCheckCommand(
            request.username(),
            request.userRoles(),
            request.userDeptCode(),
            request.userClassification(),
            permissionAsset != null ? permissionAsset.type() : null,
            permissionAsset != null ? permissionAsset.id() : null,
            permissionAsset != null ? permissionAsset.key() : null,
            request.action(),
            SecurityLevelCatalog.maxDataCode(dataset.map(CatalogDataset::getClassification).orElse(null), request.assetClassification())
        );
        PermissionDecision decision = isAnalyticsPolicyAuthorizationOnly(request)
            ? permissionService.checkAuthorization(policyCommand)
            : permissionService.checkAction(policyCommand);
        auditService.recordDecision(decision, request.username(), currentActor());
        if (!decision.allowed()) {
            if (forbiddenOnDenied) {
                return ResponseEntity
                    .status(HttpStatus.FORBIDDEN)
                    .body(new PolicyResponse(false, List.of(), List.of(), firstText(decision.reason(), "permission_denied")));
            }
            return ResponseEntity.ok(new PolicyResponse(true, List.of("1 = 0"), List.of(), decision.reason()));
        }
        List<String> predicates = new ArrayList<>();
        List<String> maskedColumns = new ArrayList<>();
        Map<String, String> maskingStrategies = new LinkedHashMap<>();
        boolean bypassed = DatasetRowColumnPolicyEvaluator.isPrivilegedBypass(request.userRoles());
        if (dataset.isPresent()) {
            CatalogDataset resolvedDataset = dataset.orElseThrow();
            if (policyEvaluator != null) {
                DatasetRowColumnPolicyEvaluator.PolicySnapshot snapshot = policyEvaluator.evaluate(
                    resolvedDataset,
                    request.userRoles(),
                    request.userDeptCode(),
                    request.userClassification()
                );
                bypassed = snapshot.bypassed();
                predicates.addAll(snapshot.rowPredicates());
                for (Map.Entry<String, String> entry : snapshot.maskingStrategies().entrySet()) {
                    String column = trimToNull(entry.getKey());
                    if (column != null && safeIdentifier(column)) {
                        maskedColumns.add(column);
                        maskingStrategies.put(column, entry.getValue());
                    }
                }
            } else if (!bypassed) {
                for (CatalogRowFilterRule rule : rowFilterRuleRepository.findByDataset(resolvedDataset)) {
                    if (!rolesMatch(rule.getRoles(), request.userRoles())) {
                        continue;
                    }
                    String expression = safePredicate(rule.getExpression());
                    if (expression != null) {
                        predicates.add(expression);
                    }
                }
                for (CatalogMaskingRule rule : maskingRuleRepository.findByDataset(resolvedDataset)) {
                    String column = rule != null ? trimToNull(rule.getColumn()) : null;
                    if (column != null && safeIdentifier(column)) {
                        maskedColumns.add(column);
                        maskingStrategies.put(
                            column,
                            DatasetRowColumnPolicyEvaluator.normalizeRuleFunction(rule.getFunction())
                        );
                    }
                }
            }
        } else if (isDatasetAsset(request.asset())) {
            recordDatasetMiss(request);
            if (forbiddenOnDenied) {
                return ResponseEntity
                    .status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(new PolicyResponse(false, List.of(), List.of(), "dataset_not_resolved"));
            }
        }
        String source = policySource(predicates, maskedColumns);
        auditService.recordPolicyInjection(
            new AssetPermissionAuditService.PolicyInjectionAuditEvent(
                request.username(),
                request.asset() != null ? request.asset().type() : decision.assetType(),
                firstText(
                    request.asset() != null ? request.asset().id() : null,
                    request.asset() != null ? request.asset().key() : null,
                    decision.assetId(),
                    decision.assetKey()
                ),
                request.action(),
                List.copyOf(predicates),
                List.copyOf(maskedColumns),
                source,
                null,
                "PROVIDER",
                null
            )
        );
        return ResponseEntity.ok(
            new PolicyResponse(
                true,
                List.copyOf(predicates),
                List.copyOf(maskedColumns),
                source,
                Collections.unmodifiableMap(maskingStrategies),
                bypassed
            )
        );
    }

    @PostMapping("/batch-check")
    public ResponseEntity<?> batchCheck(@RequestBody BatchCheckRequest request) {
        if (request.assets() == null || request.assets().size() > MAX_BATCH_SIZE) {
            return ResponseEntity.badRequest().body(
                Map.of("error", "assets size must be between 1 and " + MAX_BATCH_SIZE)
            );
        }

        List<AssetRef> refs = request.assets().stream()
            .map(a -> new AssetRef(a.type(), a.id()))
            .toList();

        Map<String, PermissionResult> results = permissionService.batchCheck(
            request.username(), request.userRoles(), request.userDeptCode(), refs, request.userClassification()
        );

        Map<String, CheckResponse> responseMap = new java.util.LinkedHashMap<>();
        results.forEach((key, pr) -> responseMap.put(key,
            new CheckResponse(
                pr.allowed(),
                pr.permission(),
                pr.reason(),
                null,
                null,
                null,
                null,
                null,
                null,
                pr.reason(),
                pr.allowed() ? "ALLOWED" : null,
                pr.reason(),
                null,
                null
            )));

        return ResponseEntity.ok(Map.of("results", responseMap));
    }

    @PostMapping("/accessible-ids")
    public ResponseEntity<AccessibleIdsResponse> accessibleIds(@RequestBody AccessibleIdsRequest request) {
        int page = request.page() != null ? request.page() : 0;
        int size = request.size() != null ? request.size() : 100;

        AccessibleAssetsResult result = permissionService.listAccessibleAssetIds(
            request.username(), request.userRoles(), request.userDeptCode(),
            request.assetType(), PageRequest.of(page, size), request.userClassification()
        );

        return ResponseEntity.ok(new AccessibleIdsResponse(
            result.assetIds(), result.total(), result.scope()
        ));
    }

    @GetMapping("/grants")
    public ResponseEntity<List<AssetGrantDto>> grants(
        @RequestParam String assetType,
        @RequestParam String assetId
    ) {
        return ResponseEntity.ok(permissionService.listGrants(assetType, assetId).stream().map(AssetGrantDto::from).toList());
    }

    @PostMapping("/grants")
    public ResponseEntity<AssetGrantDto> upsertGrant(@RequestBody GrantRequest request) {
        AssetGrant grant = permissionService.upsertGrant(new GrantCommand(
            request.assetType(),
            request.assetId(),
            request.granteeType(),
            request.granteeId(),
            request.permission(),
            request.levelOverride(),
            request.validFrom(),
            request.validTo(),
            request.grantReason(),
            request.grantedBy(),
            request.extraDeptCodes(),
            request.mergeExtraDepts()
        ));
        return ResponseEntity.ok(AssetGrantDto.from(grant));
    }

    @DeleteMapping("/grants/{grantId}/depts/{deptCode}")
    public ResponseEntity<AssetGrantDto> removeGrantExtraDept(
        @PathVariable Long grantId,
        @PathVariable String deptCode,
        @RequestParam String assetType,
        @RequestParam String assetId
    ) {
        return permissionService.removeGrantExtraDept(assetType, assetId, grantId, deptCode)
            .map(AssetGrantDto::from)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/screen-scope")
    public ResponseEntity<ScreenScopeDecision> resolveScreenScope(@RequestBody ScreenScopeRequest request) {
        ScreenScopeDecision decision = permissionService.resolveScreenDataScope(new ScreenScopeCommand(
            request.username(),
            request.userRoles(),
            request.userDeptCode(),
            request.screenId(),
            request.creatorUsername(),
            request.fallbackCanRead(),
            request.localExtraDeptCodes()
        ));
        return ResponseEntity.ok(decision);
    }

    @PostMapping("/sessions/revoke-user")
    public ResponseEntity<Map<String, Object>> revokeUserSession(@RequestBody RevokeUserSessionRequest request) {
        String username = request != null ? trimToNull(request.username()) : null;
        if (username == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "username is required"));
        }
        permissionService.evictUserAuthSnapshot(username);
        boolean revoked = sessionRegistry != null && sessionRegistry.invalidateByUsername(username);
        return ResponseEntity.ok(Map.of("username", username, "revoked", revoked));
    }

    @DeleteMapping("/grants/{grantId}")
    public ResponseEntity<?> revokeGrant(
        @PathVariable Long grantId,
        @RequestParam String assetType,
        @RequestParam String assetId
    ) {
        boolean deleted = permissionService.revokeGrant(assetType, assetId, grantId);
        return deleted ? ResponseEntity.ok(Map.of("deleted", true)) : ResponseEntity.notFound().build();
    }

    @DeleteMapping("/grants/by-asset")
    public ResponseEntity<Map<String, Integer>> revokeByAsset(
        @RequestParam String assetType,
        @RequestParam String assetId
    ) {
        int deleted = permissionService.revokeAllGrants(assetType, assetId);
        return ResponseEntity.ok(Map.of("deleted", deleted));
    }

    @PostMapping("/ownership")
    public ResponseEntity<?> registerOwnership(@RequestBody OwnershipRegistrationRequest request) {
        if (!"service:dts-analytics".equalsIgnoreCase(currentActor()) || registrationService == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "analytics service required"));
        }
        String assetType = request != null ? request.assetType() : null;
        if (!"CARD".equalsIgnoreCase(assetType) && !"DASHBOARD".equalsIgnoreCase(assetType)) {
            return ResponseEntity.badRequest().body(Map.of("error", "CARD or DASHBOARD assetType required"));
        }
        var result = registrationService.register(
            new RegistrationCommand(
                request.assetType(),
                request.assetId(),
                request.ownerDeptCode(),
                request.ownerUsername(),
                request.assignedBy(),
                request.sourceId()
            )
        );
        return ResponseEntity.ok(
            new OwnershipRegistrationResponse(
                result.ownershipRegistered(),
                result.creatorGrantRegistered(),
                request.assetType().trim().toUpperCase(Locale.ROOT),
                request.assetId()
            )
        );
    }

    // --- Request/Response DTOs ---

    public record CheckRequest(
        String username,
        List<String> userRoles,
        String userDeptCode,
        String userClassification,
        String assetClassification,
        String action,
        AssetRefDto asset,
        Boolean authorizationOnly
    ) {
        public CheckRequest(
            String username,
            List<String> userRoles,
            String userDeptCode,
            String userClassification,
            String assetClassification,
            String action,
            AssetRefDto asset
        ) {
            this(username, userRoles, userDeptCode, userClassification, assetClassification, action, asset, false);
        }
    }
    public record BatchCheckRequest(
        String username,
        List<String> userRoles,
        String userDeptCode,
        String userClassification,
        List<AssetRefDto> assets
    ) {}
    public record AccessibleIdsRequest(String username, List<String> userRoles, String userDeptCode,
                                        String userClassification, String assetType, Integer page, Integer size) {}

    public record AssetRefDto(String type, String id, String key) {}
    public record CheckResponse(
        boolean allowed,
        String permission,
        String reason,
        String requiredPermission,
        String action,
        String assetType,
        String assetId,
        String assetKey,
        String classificationDecision,
        String grantSource,
        String reasonCode,
        String reasonDetail,
        String suggestedRemediation,
        Instant deniedAt
    ) {}
    public record PolicyResponse(
        boolean applyRls,
        List<String> predicates,
        List<String> maskedColumns,
        String policySource,
        Map<String, String> maskingStrategies,
        boolean bypassed
    ) {
        public PolicyResponse(
            boolean applyRls,
            List<String> predicates,
            List<String> maskedColumns,
            String policySource
        ) {
            this(applyRls, predicates, maskedColumns, policySource, Map.of(), false);
        }

        public PolicyResponse(
            boolean applyRls,
            List<String> predicates,
            List<String> maskedColumns,
            String policySource,
            Map<String, String> maskingStrategies
        ) {
            this(applyRls, predicates, maskedColumns, policySource, maskingStrategies, false);
        }
    }
    public record AccessibleIdsResponse(List<String> assetIds, long total, String scope) {}
    public record GrantRequest(
        String assetType,
        String assetId,
        String granteeType,
        String granteeId,
        String permission,
        Boolean levelOverride,
        java.time.Instant validFrom,
        java.time.Instant validTo,
        String grantReason,
        String grantedBy,
        List<String> extraDeptCodes,
        Boolean mergeExtraDepts
    ) {
        public GrantRequest(
            String assetType,
            String assetId,
            String granteeType,
            String granteeId,
            String permission,
            Boolean levelOverride,
            java.time.Instant validFrom,
            java.time.Instant validTo,
            String grantReason,
            String grantedBy
        ) {
            this(
                assetType,
                assetId,
                granteeType,
                granteeId,
                permission,
                levelOverride,
                validFrom,
                validTo,
                grantReason,
                grantedBy,
                null,
                false
            );
        }
    }
    public record ScreenScopeRequest(
        String username,
        List<String> userRoles,
        String userDeptCode,
        String screenId,
        String creatorUsername,
        Boolean fallbackCanRead,
        List<String> localExtraDeptCodes
    ) {}
    public record RevokeUserSessionRequest(String username) {}
    public record OwnershipRegistrationRequest(
        String assetType,
        String assetId,
        String ownerDeptCode,
        String ownerUsername,
        String assignedBy,
        String sourceId
    ) {}
    public record OwnershipRegistrationResponse(
        boolean ownershipRegistered,
        boolean creatorGrantRegistered,
        String assetType,
        String assetId
    ) {}

    private String currentActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication == null ? null : authentication.getName();
    }

    private boolean isAnalyticsAssetAuthorization(CheckRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.authorizationOnly()) || request.asset() == null) {
            return false;
        }
        String actor = currentActor();
        String type = request.asset().type();
        return "service:dts-analytics".equalsIgnoreCase(actor)
            && ("CARD".equalsIgnoreCase(type) || "DASHBOARD".equalsIgnoreCase(type));
    }

    private boolean isAnalyticsPolicyAuthorizationOnly(CheckRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.authorizationOnly())) {
            return false;
        }
        return "service:dts-analytics".equalsIgnoreCase(currentActor());
    }

    private Optional<CatalogDataset> resolveDataset(AssetRefDto asset) {
        if (asset == null || asset.type() == null || !"DATASET".equalsIgnoreCase(asset.type())) {
            return Optional.empty();
        }
        String id = firstText(asset.id(), asset.key());
        UUID uuid = parseUuid(id);
        if (uuid != null) {
            Optional<CatalogDataset> byId = datasetRepository.findById(uuid);
            if (byId.isPresent()) {
                return byId;
            }
        }
        if (id != null && id.toLowerCase(Locale.ROOT).startsWith("source:")) {
            var key = java.util.regex.Pattern
                .compile("^source:([^/]+)/schema:[^/]+/table:([^/]+)$").matcher(id);
            if (!key.matches()) return Optional.empty();
            UUID sourceId = parseUuid(key.group(1));
            if (sourceId == null) return Optional.empty();
            List<CatalogDataset> matches = datasetRepository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(sourceId, key.group(2))
                .stream()
                .filter(value -> id.equals(com.yuzhi.dts.platform.service.catalog.CatalogAssetKey.dataset(value)))
                .toList();
            return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
        }
        String table = tableNameFromRef(id);
        if (table == null) {
            return Optional.empty();
        }
        Optional<CatalogDataset> byHiveTable = datasetRepository.findFirstByHiveTableIgnoreCase(table);
        if (byHiveTable.isPresent()) {
            return byHiveTable;
        }
        return datasetRepository.findFirstByNameIgnoreCase(table);
    }

    private void recordDatasetMiss(CheckRequest request) {
        if (meterRegistry != null) {
            meterRegistry.counter("dts.platform.asset_permission.policy.dataset_miss").increment();
        }
        AssetRefDto asset = request != null ? request.asset() : null;
        log.warn(
            "event=asset_permission_policy_dataset_miss actor={} action={} assetType={} assetIdPresent={} assetKeyPresent={}",
            request != null ? request.username() : null,
            request != null ? request.action() : null,
            asset != null ? asset.type() : null,
            asset != null && trimToNull(asset.id()) != null,
            asset != null && trimToNull(asset.key()) != null
        );
    }

    private static boolean isDatasetAsset(AssetRefDto asset) {
        return asset != null && "DATASET".equalsIgnoreCase(asset.type());
    }

    private static boolean rolesMatch(String rolesCsv, List<String> userRoles) {
        if (rolesCsv == null || rolesCsv.isBlank()) {
            return true;
        }
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        List<String> normalizedRoles = userRoles.stream().filter(role -> role != null && !role.isBlank()).map(String::trim).map(role -> role.toUpperCase(Locale.ROOT)).toList();
        for (String part : rolesCsv.split(",")) {
            if (part == null || part.isBlank()) {
                continue;
            }
            String role = part.trim().toUpperCase(Locale.ROOT);
            if (!role.startsWith("ROLE_")) {
                role = "ROLE_" + role;
            }
            if (normalizedRoles.contains(role)) {
                return true;
            }
        }
        return false;
    }

    private static String safePredicate(String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*")) {
            return null;
        }
        return trimmed;
    }

    private static String policySource(List<String> predicates, List<String> maskedColumns) {
        boolean hasPredicates = predicates != null && !predicates.isEmpty();
        boolean hasMasking = maskedColumns != null && !maskedColumns.isEmpty();
        if (hasPredicates && hasMasking) {
            return "platform-row-filter+masking";
        }
        if (hasPredicates) {
            return "platform-row-filter";
        }
        if (hasMasking) {
            return "platform-masking";
        }
        return "platform-permission";
    }

    private static boolean safeIdentifier(String value) {
        return value != null && value.matches("[A-Za-z_][A-Za-z0-9_]*");
    }

    private static String tableNameFromRef(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        int table = text.toLowerCase(Locale.ROOT).lastIndexOf("/table:");
        if (table >= 0) {
            return text.substring(table + "/table:".length());
        }
        int model = text.toLowerCase(Locale.ROOT).lastIndexOf("/model:");
        if (model >= 0) {
            return text.substring(model + "/model:".length());
        }
        int slash = text.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < text.length()) {
            return text.substring(slash + 1);
        }
        int colon = text.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < text.length()) {
            return text.substring(colon + 1);
        }
        return text;
    }

    private static UUID parseUuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean equalsIgnoreCase(String expected, String value) {
        return expected != null && value != null && expected.equalsIgnoreCase(value.trim());
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
