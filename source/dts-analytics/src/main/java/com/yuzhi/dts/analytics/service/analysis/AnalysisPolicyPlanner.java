package com.yuzhi.dts.analytics.service.analysis;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public class AnalysisPolicyPlanner {

    private final PlatformPermissionClient permissionClient;
    private final boolean platformSourceEnabled;

    public AnalysisPolicyPlanner() {
        this(null, false);
    }

    @Autowired
    public AnalysisPolicyPlanner(
        @Nullable PlatformPermissionClient permissionClient,
        @Value("${dts.analytics.screen-permission.platform-source-enabled:true}") boolean platformSourceEnabled
    ) {
        this.permissionClient = permissionClient;
        this.platformSourceEnabled = platformSourceEnabled;
    }

    public PolicyPlan plan(
        AnalyticsUser actor,
        AnalysisRequestContext requestContext,
        GovernedAnalysisDatasetContract contract
    ) {
        if (actor == null || actor.getId() == null || !actor.isActive()) {
            throw new AnalysisForbiddenException("authenticated active actor is required");
        }
        AnalysisRequestContext context = requestContext == null
            ? new AnalysisRequestContext(null, null, null, null, null, null)
            : requestContext;
        // D-F5-06: Data classification is an optional governance label and never blocks or filters data rows.

        List<AnalysisSqlCompiler.RowPredicate> predicates = new ArrayList<>();
        for (String policyRef : contract == null || contract.policyRefs() == null ? List.<String>of() : contract.policyRefs()) {
            if (policyRef == null || !policyRef.startsWith("rls:department:")) continue;
            String field = policyRef.substring("rls:department:".length()).trim();
            List<String> depts = parseDepartments(context.department());
            if (field.isEmpty() || depts.isEmpty()) {
                throw new AnalysisForbiddenException("department context required by dataset row policy");
            }
            String operator = depts.size() == 1 ? "EQ" : "IN";
            predicates.add(new AnalysisSqlCompiler.RowPredicate(field, operator, List.<Object>copyOf(depts)));
        }

        List<String> sqlPredicates = new ArrayList<>();
        PlatformPermissionClient.SourcePolicy sourcePolicy = pullPlatformPolicy(actor, context, contract);
        if (sourcePolicy != null) {
            if ("DENIED".equals(sourcePolicy.status()) || (platformSourceEnabled && !sourcePolicy.authorized())) {
                throw new AnalysisForbiddenException(
                    "platform dataset policy denied read access (status=" + sourcePolicy.status() + ")"
                );
            }
            if (sourcePolicy.authorized() && !sourcePolicy.bypassed() && sourcePolicy.applyRls()) {
                for (String predicate : sourcePolicy.predicates()) {
                    if (predicate == null || predicate.isBlank()) {
                        continue;
                    }
                    String safe = sanitizePredicate(predicate);
                    if (safe == null) {
                        throw new AnalysisForbiddenException("unsafe platform dataset RLS predicate rejected");
                    }
                    sqlPredicates.add(safe);
                }
            }
        }

        String hashInput = actor.getId()
            + "|" + text(context.department())
            + "|" + text(context.roles())
            + "|" + String.join(",", contract == null || contract.policyRefs() == null ? List.of() : contract.policyRefs())
            + "|" + platformPolicyHashSegment(sourcePolicy);
        return new PolicyPlan(List.copyOf(predicates), List.copyOf(sqlPredicates), sourcePolicy, sha256(hashInput));
    }

    private PlatformPermissionClient.SourcePolicy pullPlatformPolicy(
        AnalyticsUser actor,
        AnalysisRequestContext context,
        GovernedAnalysisDatasetContract contract
    ) {
        if (!platformSourceEnabled) {
            return null;
        }
        if (permissionClient == null) {
            throw new AnalysisForbiddenException("platform dataset policy client is unavailable");
        }
        if (contract == null || contract.datasetId() == null) {
            throw new AnalysisForbiddenException("dataset identity is required for platform policy evaluation");
        }
        String username = resolveUsername(actor);
        if (username.isEmpty()) {
            throw new AnalysisForbiddenException("authenticated platform user identity is required");
        }
        PlatformPermissionClient.SourcePolicy policy = permissionClient.sourceReadPolicy(
            username,
            context.roles(),
            context.department(),
            context.classification(),
            contract.datasetId().toString(),
            contract.classification()
        );
        if (policy == null || !policy.authorized()) {
            throw new AnalysisForbiddenException(
                "platform dataset policy denied or unavailable (status="
                    + (policy == null ? "NULL" : policy.status()) + ")"
            );
        }
        return policy;
    }

    private String resolveUsername(AnalyticsUser actor) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            String headerUser = text(attrs.getRequest().getHeader("X-DTS-User"));
            if (!headerUser.isEmpty()) {
                return headerUser;
            }
        }
        String username = text(actor.getPlatformUsername());
        if (!username.isEmpty()) {
            return username;
        }
        return text(actor.getEmail());
    }

    private String platformPolicyHashSegment(PlatformPermissionClient.SourcePolicy policy) {
        if (policy == null || !policy.authorized()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(policy.bypassed()).append(':')
            .append(policy.applyRls()).append(':')
            .append(String.join(";", policy.predicates())).append(':')
            .append(String.join(",", policy.maskedColumns())).append(':');
        for (Map.Entry<String, String> entry : policy.maskingStrategies().entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append(',');
        }
        return sb.toString();
    }

    private String sanitizePredicate(String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            return null;
        }
        return trimmed;
    }

    private List<String> parseDepartments(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            if (part != null && !part.isBlank()) {
                String trimmed = part.trim();
                if (!out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        return List.copyOf(out);
    }

    public String legacyPolicyHash(AnalyticsUser actor, AnalysisRequestContext requestContext) {
        AnalysisRequestContext context = requestContext == null
            ? new AnalysisRequestContext(null, null, null, null, null, null)
            : requestContext;
        String actorId = actor == null || actor.getId() == null ? "anonymous" : String.valueOf(actor.getId());
        return sha256(actorId + "|" + text(context.department()) + "|" + text(context.classification()) + "|" + text(context.roles()));
    }

    /**
     * Rank a classification on the canonical ladder from {@link SecurityLevelCatalog}
     * (PUBLIC 0 &lt; INTERNAL 1 &lt; SECRET 2 &lt; CONFIDENTIAL 3). SENSITIVE resolves to SECRET
     * there, matching what this method used to hard-code.
     *
     * <p>An absent value stays 0. An unrecognized dataset ("contract") value still fails closed;
     * an unrecognized actor value still degrades to 0, as before.
     */
    private int classificationLevel(String value, boolean contractValue) {
        if (text(value).isEmpty()) {
            return 0;
        }
        Integer rank = SecurityLevelCatalog.dataRankOrNull(value);
        if (rank != null) {
            return rank;
        }
        if (contractValue) throw new AnalysisForbiddenException("dataset classification is not recognized");
        return 0;
    }

    private String sha256(String value) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
                .substring(0, 32);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record PolicyPlan(
        List<AnalysisSqlCompiler.RowPredicate> rowPredicates,
        List<String> sqlPredicates,
        @Nullable PlatformPermissionClient.SourcePolicy sourcePolicy,
        String policyContextHash
    ) {
        public PolicyPlan(List<AnalysisSqlCompiler.RowPredicate> rowPredicates, String policyContextHash) {
            this(rowPredicates, List.of(), null, policyContextHash);
        }
    }
}
