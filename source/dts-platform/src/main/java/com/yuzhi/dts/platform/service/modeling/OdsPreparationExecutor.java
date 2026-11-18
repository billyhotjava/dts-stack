package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A durable preparation step of the existing candidate dispatch, before the Airflow side effect.
 */
@Service
public class OdsPreparationExecutor {
    private final ModelReleaseCandidateRepository candidates;
    private final ModelImplementationDependencyService dependencies;
    private final OdsPreparationService preparation;
    private final OdsPreparationRepository registry;
    private final OdsTargetSchemaInspector schemas;
    private final OdsNativeStructureCreator creator;

    public OdsPreparationExecutor(
            ModelReleaseCandidateRepository candidates,
            ModelImplementationDependencyService dependencies,
            OdsPreparationService preparation,
            OdsPreparationRepository registry,
            OdsTargetSchemaInspector schemas,
            OdsNativeStructureCreator creator) {
        this.candidates = candidates;
        this.dependencies = dependencies;
        this.preparation = preparation;
        this.registry = registry;
        this.schemas = schemas;
        this.creator = creator;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.repository.modeling.OdsRebuildRepository rebuilds;

    public void prepare(CandidateBuildScope scope, Runnable heartbeat) {
        heartbeat.run();
        var candidate =
                candidates
                        .find(scope.tenantId(), scope.candidateId())
                        .orElseThrow(() -> fail("ODS_CANDIDATE_NOT_FOUND"));
        var resolution =
                dependencies.resolvePlan(
                        scope.tenantId(),
                        candidate.planId(),
                        scope.entries().stream().map(e -> e.modelSpecId()).toList());
        if (rebuilds != null
                && resolution.models().keySet().stream()
                        .anyMatch(id -> rebuilds.active(scope.tenantId(), id)))
            throw fail("ODS_TARGET_REBUILDING");
        for (var entry : scope.entries()) {
            var node = resolution.models().get(entry.modelSpecId());
            if (node == null
                    || entry.modelRevision() != node.model().revision()
                    || !Objects.equals(entry.modelChecksum(), node.model().checksum())
                    || entry.implementationRevision()
                            != node.implementation().implementationRevision()
                    || !Objects.equals(
                            entry.implementationChecksum(),
                            node.implementation().implementationChecksum()))
                throw fail("ODS_MODEL_PREVIEW_STALE");
        }
        var views =
                preparation.preview(
                        scope.tenantId(),
                        resolution.models().values().stream()
                                .sorted(java.util.Comparator.comparing(node -> node.model().id()))
                                .toList());
        heartbeat.run();
        if (views.isEmpty()) return;
        var byModel =
                views.stream()
                        .collect(
                                Collectors.toMap(
                                        OdsPreparationService.Preparation::modelSpecId, p -> p));
        Set<UUID> scopeIds =
                scope.entries().stream().map(e -> e.modelSpecId()).collect(Collectors.toSet());
        boolean structureOnly =
                candidate.origin()
                        == ModelReleaseCandidateContract.CandidateOrigin.STRUCTURE_BUILD;
        for (var entry : scope.entries()) {
            if (structureOnly) break;
            if (!byModel.containsKey(entry.modelSpecId())
                    && pending(
                            entry.modelSpecId(), resolution, byModel, new java.util.HashSet<>())) {
                throw fail("ODS_UPSTREAM_DATA_NOT_READY");
            }
        }
        var approvals =
                registry.approvals(scope.tenantId(), scope.candidateId()).stream()
                        .collect(
                                Collectors.toMap(
                                        OdsPreparationRepository.Approval::modelId, a -> a));
        // Apply the one selected definition first, then verify every compatible consumer against its result.
        var ordered = new java.util.ArrayList<>(views);
        ordered.sort(java.util.Comparator.comparing(p -> {
            var a = approvals.get(p.modelSpecId());
            return a != null && preparation.followsSelectedMaintainer(a);
        }));
        for (var plan : ordered) {
            if (!scopeIds.contains(plan.modelSpecId())) continue;
            heartbeat.run();
            var approved = approvals.get(plan.modelSpecId());
            if (structureOnly && approved != null && preparation.executeReviewed(scope.tenantId(),
                    resolution.models().get(plan.modelSpecId()), approved)) continue;
            if (!plan.blockers().isEmpty()) throw fail("ODS_PREPARATION_BLOCKED");
            if (approved == null) {
                // Legacy clients retain CREATE/REUSE, but never authorize ALTER merely by starting
                // an old candidate.
                if (plan.action() == OdsSchemaDiff.Action.MIGRATE)
                    throw fail("ODS_MIGRATION_PREVIEW_REQUIRED");
                preparation.approve(
                        scope.tenantId(),
                        scope.candidateId(),
                        List.of(plan),
                        com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id());
                approved =
                        registry.approvals(scope.tenantId(), scope.candidateId()).stream()
                                .filter(a -> a.modelId().equals(plan.modelSpecId()))
                                .findFirst()
                                .orElseThrow(() -> fail("ODS_APPROVAL_UNAVAILABLE"));
            }
            if (!Objects.equals(approved.definitionChecksum(), plan.definitionChecksum()))
                throw fail("ODS_DEFINITION_PREVIEW_STALE");
            if ("SUCCEEDED".equals(approved.state())
                    && Objects.equals(approved.resultFingerprint(), plan.fingerprint())) continue;
            if (!Objects.equals(approved.fingerprint(), plan.fingerprint())) {
                boolean recoverableState =
                        Set.of("RUNNING", "FAILED").contains(approved.state())
                                || ("APPROVED".equals(approved.state())
                                        && "CREATE".equals(approved.action()));
                boolean recoverable =
                        recoverableState
                                && plan.action() == OdsSchemaDiff.Action.REUSE
                                && ("CREATE".equals(approved.action())
                                        ? creator.createdBy(plan, approved.id())
                                        : Objects.equals(
                                                approved.originalObjectId(), plan.objectId()));
                if (!recoverable) throw fail("ODS_SCHEMA_PREVIEW_STALE");
                if (!registry.begin(approved.id(), approved.fingerprint()))
                    throw new OdsPreparationFailure("ODS_PREPARATION_BUSY", true);
                remember(
                        scope,
                        plan,
                        schemas.inspect(List.of(plan.tableName())).get(plan.tableName()),
                        approved.id());
                continue;
            }
            if (!registry.begin(approved.id(), approved.fingerprint()))
                throw new OdsPreparationFailure("ODS_PREPARATION_BUSY", true);
            try {
                OdsTargetSchemaInspector.Observation result;
                switch (plan.action()) {
                    case CREATE -> {
                        if (!registry.claim(
                                scope.tenantId(),
                                plan.modelSpecId(),
                                plan.dataSourceId(),
                                plan.executionTargetKey(),
                                plan.databaseName(),
                                plan.schemaName(),
                                plan.tableName(),
                                null,
                                plan.fingerprint(),
                                com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current()
                                        .id(),
                                "WAITING_INGESTION")) {
                            throw fail("ODS_TARGET_ALREADY_OWNED");
                        }
                        result = creator.create(plan, approved.id());
                    }
                    case MIGRATE ->
                            result =
                                    schemas.migrate(
                                            plan.tableName(),
                                            plan.declaredColumns(),
                                            plan.fingerprint());
                    case REUSE ->
                            result =
                                    schemas.inspect(List.of(plan.tableName()))
                                            .get(plan.tableName());
                    default -> throw fail("ODS_PREPARATION_BLOCKED");
                }
                if (OdsSchemaDiff.plan(plan.declaredColumns(), result.structure(), true).action()
                        != OdsSchemaDiff.Action.REUSE) {
                    throw fail("ODS_SCHEMA_VERIFICATION_FAILED");
                }
                remember(scope, plan, result, approved.id());
                heartbeat.run();
            } catch (RuntimeException failure) {
                var classified = OdsPreparationFailure.from(failure);
                if (!classified.claimLost()) registry.fail(approved.id(), classified.code());
                throw classified;
            }
        }
    }

    private void remember(
            CandidateBuildScope scope,
            OdsPreparationService.Preparation plan,
            OdsTargetSchemaInspector.Observation result,
            UUID approvalId) {
        if (result == null
                || OdsSchemaDiff.plan(plan.declaredColumns(), result.structure(), true).action()
                        != OdsSchemaDiff.Action.REUSE) {
            throw fail("ODS_PREPARATION_RESULT_STALE");
        }
        if (!registry.claim(
                scope.tenantId(),
                plan.modelSpecId(),
                plan.dataSourceId(),
                plan.executionTargetKey(),
                plan.databaseName(),
                plan.schemaName(),
                plan.tableName(),
                result.structure().objectId(),
                result.ingestionFingerprint(),
                "CANDIDATE_PREPARATION",
                plan.dataState())) throw fail("ODS_TARGET_ALREADY_OWNED");
        registry.complete(approvalId, result.fingerprint());
    }

    private static boolean pending(
            UUID id,
            ModelImplementationDependencyService.PlanResolution resolution,
            Map<UUID, OdsPreparationService.Preparation> views,
            Set<UUID> visited) {
        return OdsDataReadiness.pending(id, resolution, views, visited);
    }

    private static ModelReleaseCandidateException fail(String code) {
        return new ModelReleaseCandidateException(
                code,
                "ODS准备未完成，请在构建检查中核对目标、差异和数据状态后重试",
                ModelReleaseCandidateException.Kind.CONFLICT);
    }
}
