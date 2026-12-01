package com.yuzhi.dts.platform.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.modeling.FrozenDbtView;
import com.yuzhi.dts.platform.service.modeling.PlanningViewMember;
import com.yuzhi.dts.platform.service.modeling.ManagedDbtDependencyProxy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

@Service
public class DbtScopedProjectService {

    private static final Logger LOG = LoggerFactory.getLogger(DbtScopedProjectService.class);

    private static final Pattern REF_PATTERN = Pattern.compile(
        "ref\\s*\\(\\s*(?:['\"]([^'\"]+)['\"]\\s*,\\s*)?['\"]([^'\"]+)['\"]\\s*\\)",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SOURCE_PATTERN = Pattern.compile(
        "source\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*,\\s*['\"]([^'\"]+)['\"]\\s*\\)",
        Pattern.CASE_INSENSITIVE
    );
    private static final String SCOPED_ROOT_DIR = ".dts-scoped-runs";
    private static final String STRUCTURE_PROOF = "dts_structure_build";
    private static final String ACTIVE_MARKER = ".dts-active";
    private static final String DEPLOYMENT_MARKER = ".dts-deployment";
    private static final Duration MAX_SCOPED_AGE = Duration.ofHours(24);
    private static final int MAX_SCOPED_DIRS = 30;
    private static final int MAX_CANDIDATE_ENTRIES = 100;
    private static final long MAX_ARTIFACT_BYTES = 5L * 1024L * 1024L;
    private static final long MAX_BUNDLE_BYTES = 100L * 1024L * 1024L;
    private static final Pattern SHA_256 = Pattern.compile("^[0-9a-f]{64}$");
    /** Vendored by builds/dts-dbt/vendor-dbt-packages.sh; the lock uses sha256sum's format relative to the directory. */
    private static final String VENDORED_PACKAGES_DIR = "dbt_packages";
    private static final String VENDORED_PACKAGES_LOCK = "dbt_packages.sha256";
    private static final Pattern VENDORED_LOCK_ENTRY = Pattern.compile("^([0-9a-f]{64})  ([A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)+)$");
    private static final Pattern DBT_UNIQUE_ID = Pattern.compile(
        "^model\\.[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*$"
    );

    /** dbt materialization names are plain identifiers; anything else is a corrupt model record, not a value to run. */
    private static final Pattern MATERIALIZATION_NAME = Pattern.compile("^[a-z_][a-z0-9_]*$");
    private static final Set<String> MATERIALIZED_NODE_KINDS = Set.of("MODEL", "STG", "EPHEMERAL");
    private static final Pattern INCREMENTAL_KEY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Pattern INCREMENTAL_STRATEGY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(?:\\+[A-Za-z_][A-Za-z0-9_]*)*$");
    private static final ObjectMapper CONFIG_JSON = new ObjectMapper();

    private final DbtConfigService dbtConfigService;
    private final DbtProperties dbtProperties;
    private com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository odsTemplateRepository;
    private String odsTemplateTenantId = "default";

    public DbtScopedProjectService(DbtConfigService dbtConfigService, DbtProperties dbtProperties) {
        this.dbtConfigService = dbtConfigService;
        this.dbtProperties = dbtProperties;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOdsTemplateRepository(
        com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository odsTemplateRepository
    ) {
        this.odsTemplateRepository = odsTemplateRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOdsTemplateTenantId(
        @org.springframework.beans.factory.annotation.Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        if (StringUtils.hasText(tenantId)) {
            this.odsTemplateTenantId = tenantId.trim();
        }
    }

    /**
     * Builds one immutable candidate-scoped dbt project from lifecycle artifacts without creating
     * or updating legacy SQL-model rows. Workspace sources, macros and referenced nodes remain
     * dependencies; the candidate artifacts are the only overlay owner.
     */
    public ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries) {
        return prepareCandidate(entries, CandidateOrigin.BATCH_WORKBENCH);
    }

    public ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries, CandidateOrigin origin) {
        return prepareCandidate(entries, origin, null);
    }

    /** Rebuild runtime overlays only from the dependency bundle captured by explicit deployment. */
    public ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries, CandidateOrigin origin,
        String dependencyBundleChecksum) {
        return prepareCandidate(entries, origin, dependencyBundleChecksum, false);
    }

    /** Captures a paused task's code; source readiness is checked when a run is prepared. */
    public ScopedCandidateProject prepareDeployment(List<CandidateArtifactEntry> entries) {
        return prepareCandidate(entries, CandidateOrigin.BATCH_WORKBENCH, null, true);
    }

    public ScopedCandidateProject prepareDeployment(List<CandidateArtifactEntry> entries,
        List<com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin> upstreams) {
        return prepareDeployment(entries, upstreams, List.of());
    }

    public ScopedCandidateProject prepareDeployment(List<CandidateArtifactEntry> entries,
        List<com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin> upstreams, List<FrozenDbtView> views) {
        return prepareDeployment(entries, upstreams, views, List.of());
    }

    public ScopedCandidateProject prepareDeployment(List<CandidateArtifactEntry> entries,
        List<com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin> upstreams, List<FrozenDbtView> views,
        List<PlanningViewMember> members) {
        if (upstreams.isEmpty() && views.isEmpty() && members.isEmpty()) return prepareDeployment(entries);
        entries = FrozenDbtView.attach(entries, views);
        var placeholders = com.yuzhi.dts.platform.service.modeling.GeneratedModelDependencyPins.deploymentPlaceholders(upstreams);
        var scope = com.yuzhi.dts.platform.service.modeling.GeneratedModelDependencyPins.attachDeploymentPlaceholders(entries, placeholders);
        Set<String> captured = placeholders.stream().map(CandidateArtifact::path).collect(java.util.stream.Collectors.toSet());
        for (var view : views) captured.add(FrozenDbtView.path(view.pin().dbtUniqueId()));
        return prepareCandidate(scope, CandidateOrigin.BATCH_WORKBENCH, null, true, Set.of(), captured, upstreams, views, members);
    }

    private ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries, CandidateOrigin origin,
        String dependencyBundleChecksum, boolean deferManagedDependencies) {
        return prepareCandidate(entries,origin,dependencyBundleChecksum,deferManagedDependencies,Set.of());
    }

    /** The base is verified first; only its selected SQL can receive the server-generated plan overlay. */
    public ScopedCandidateProject preparePlannedRun(ScopedCandidateProject base,List<CandidateArtifactEntry> plannedEntries) {
        Path frozen=verifyCandidateProject(base.bundleChecksum());
        PlatformDbtMacros.requireDeploymentBundle(frozen);
        validateCandidateOverlay(frozen,base.entries(),CandidateOrigin.BATCH_WORKBENCH,true,false);
        var allowed=base.entries().stream().flatMap(entry -> entry.artifacts().stream()).map(CandidateArtifact::path)
            .filter(path -> path.endsWith(".sql")).collect(java.util.stream.Collectors.toSet());
        var expected=base.entries().stream().map(entry -> List.of(entry.modelSpecId(),entry.modelRevision(),entry.modelChecksum(),
            entry.implementationRevision(),entry.implementationChecksum(),entry.dbtUniqueId())).toList();
        var actual=plannedEntries.stream().map(entry -> List.of(entry.modelSpecId(),entry.modelRevision(),entry.modelChecksum(),
            entry.implementationRevision(),entry.implementationChecksum(),entry.dbtUniqueId())).toList();
        if(!expected.equals(actual)) throw new ScopedProjectException("MODEL_RUN_PLAN_SCOPE_CHANGED","受控运行不得替换任务中的模型或版本");
        return prepareCandidate(plannedEntries,CandidateOrigin.BATCH_WORKBENCH,base.bundleChecksum(),false,allowed);
    }

    private ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries, CandidateOrigin origin,
        String dependencyBundleChecksum, boolean deferManagedDependencies,Set<String> plannedSqlPaths) {
        return prepareCandidate(entries, origin, dependencyBundleChecksum, deferManagedDependencies, plannedSqlPaths, Set.of(), List.of(), List.of(), List.of());
    }

    private ScopedCandidateProject prepareCandidate(List<CandidateArtifactEntry> entries, CandidateOrigin origin,
        String dependencyBundleChecksum, boolean deferManagedDependencies, Set<String> plannedSqlPaths, Set<String> deploymentProxyPaths,
        List<com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin> deploymentUpstreams, List<FrozenDbtView> views, List<PlanningViewMember> members) {
        java.util.Objects.requireNonNull(origin, "candidate origin is required");
        Path workspaceDir = resolveWorkspaceDir();
        Path dependencyDir = dependencyBundleChecksum == null
            ? workspaceDir : verifyCandidateProject(dependencyBundleChecksum);
        Path scopedRoot = workspaceDir.resolve(SCOPED_ROOT_DIR);
        cleanupScopedRuns(scopedRoot);
        if (dependencyBundleChecksum == null) {
            PlatformDbtMacros.requireWorkspace(dependencyDir);
        } else {
            PlatformDbtMacros.requireDeploymentBundle(dependencyDir);
        }
        CandidateOverlay overlay = validateCandidateOverlay(dependencyDir, entries, origin,
            dependencyBundleChecksum != null, deferManagedDependencies,plannedSqlPaths, deploymentProxyPaths);
        Path temporary = scopedRoot.resolve(".candidate-" + UUID.randomUUID());
        try {
            Files.createDirectories(temporary);
            copyRootFiles(dependencyDir, temporary);
            if (!plannedSqlPaths.isEmpty()) writePlannedProjectConfiguration(temporary);
            copyDirectoryIfExists(dependencyDir.resolve("macros"), temporary.resolve("macros"));
            copyVendoredPackages(dependencyDir, temporary);
            copyDirectoryIfExists(dependencyDir.resolve("packages"), temporary.resolve("packages"));
            copyCandidateDependencies(dependencyDir, temporary, overlay, dependencyBundleChecksum != null);
            writeCandidateArtifacts(temporary, overlay, origin);
            com.yuzhi.dts.platform.service.modeling.GeneratedModelDependencyPins.writeDeployment(temporary, deploymentUpstreams);
            FrozenDbtView.write(temporary, views);
            PlanningViewMember.write(temporary, members);
            if (origin == CandidateOrigin.STRUCTURE_BUILD) writeStructureProof(temporary);
            BundleDigest digest = digestDirectory(temporary);
            Path stableProject = scopedRoot.resolve("candidate-" + digest.checksum());
            promoteCandidateProject(temporary, stableProject, digest.checksum());
            touchActiveMarker(stableProject);
            return new ScopedCandidateProject(
                toExternalProjectDir(workspaceDir, stableProject),
                String.join(" ", overlay.selectors()),
                digest.checksum(),
                overlay.entries()
            );
        } catch (IOException failure) {
            deleteRecursively(temporary);
            throw new ScopedProjectException(
                "MATERIALIZATION_BUNDLE_WRITE_FAILED",
                "Unable to construct the candidate dbt project",
                failure
            );
        } catch (RuntimeException failure) {
            deleteRecursively(temporary);
            throw failure;
        }
    }

    /** Recovered runs retain the physical relations already written into their immutable package. */
    public void requirePinnedDependencyArtifacts(String bundleChecksum, List<CandidateArtifact> dependencies) {
        Path project = verifyCandidateProject(bundleChecksum);
        for (CandidateArtifact dependency : dependencies) {
            try {
                String path = candidateArtifactPath(dependency.path());
                String expected = artifactContent(dependency, null, CandidateOrigin.BATCH_WORKBENCH);
                if (!Files.readString(project.resolve(path), StandardCharsets.UTF_8).equals(expected)) {
                    throw new ScopedProjectException("MATERIALIZATION_PINNED_INPUT_DRIFT",
                        "已准备运行的上游物理目标发生变化，请创建新的运行");
                }
            } catch (IOException failure) {
                throw new ScopedProjectException("MATERIALIZATION_PINNED_INPUT_DRIFT",
                    "无法读取已准备运行的固定上游物理目标", failure);
            }
        }
    }

    /** Mutable execution evidence has a run identity, never the immutable input bundle's identity. */
    public Path resolveRunArtifactDirectory(UUID groupId) {
        Objects.requireNonNull(groupId, "run group is required");
        Path workspace = resolveWorkspaceDir();
        Path root = workspace.resolve(".dts-run-artifacts").normalize();
        Path run = root.resolve(groupId.toString()).normalize();
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(run)) {
            throw new ScopedProjectException("MATERIALIZATION_RUN_ARTIFACT_PATH_INVALID", "Run artifact path is invalid");
        }
        ensureInside(root, run);
        return run;
    }

    /** Normalized {@code source.table} identities that the deployed dbt workspace defines. */
    public Set<String> workspaceSourceDefinitions() {
        return sourceDefinitions(null);
    }

    public Set<String> sourceDefinitions(String bundleChecksum) {
        Path workspaceDir = bundleChecksum == null ? resolveWorkspaceDir() : verifyCandidateProject(bundleChecksum);
        Set<String> definitions = new java.util.TreeSet<>();
        try {
            for (Path modelsDir : modelRoots(workspaceDir, bundleChecksum != null)) {
                if (!Files.isDirectory(modelsDir)) continue;
                try (var walk = Files.walk(modelsDir)) {
                    for (Path file : walk.filter(Files::isRegularFile).toList()) {
                        String lower = file.toString().toLowerCase(Locale.ROOT);
                        if (!(lower.endsWith(".yml") || lower.endsWith(".yaml"))) continue;
                        extractSourceDefinitions(Files.readString(file, StandardCharsets.UTF_8))
                            .forEach(source -> definitions.add(source.sourceName() + "." + source.tableName()));
                    }
                }
            }
        } catch (IOException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_WORKSPACE_READ_FAILED",
                "Unable to read workspace dbt source definitions",
                failure
            );
        }
        return Set.copyOf(definitions);
    }

    /** Deployment references survive normal run completion and age/count cleanup. */
    public void retainDeploymentProject(String bundleChecksum) {
        Path project = verifyCandidateProject(bundleChecksum);
        try {
            Files.write(project.resolveSibling(project.getFileName() + DEPLOYMENT_MARKER), new byte[0]);
        } catch (IOException failure) {
            throw new ScopedProjectException("MODEL_DEPLOYMENT_BUNDLE_RETAIN_FAILED",
                "Unable to retain the deployed dbt dependency bundle", failure);
        }
    }

    /** Whether a dbt workspace is configured on this node at all; nodes without dbt have nothing to prepare. */
    public boolean hasWorkspace() {
        String projectDir = dbtConfigService.resolveProjectDir();
        return StringUtils.hasText(projectDir) && Files.isRegularFile(Path.of(projectDir).resolve("dbt_project.yml"));
    }

    /** Problems of the live workspace's platform macros; empty when deployed bundles can be regenerated from it. */
    public List<String> workspacePlatformMacroProblems() {
        return PlatformDbtMacros.problems(resolveWorkspaceDir());
    }

    /** Whether a deployed bundle still carries platform macros other than the ones this platform runs with. */
    public boolean deploymentBundleNeedsPlatformMacros(String bundleChecksum) {
        Path bundle = verifyCandidateProject(bundleChecksum);
        if (!PlatformDbtMacros.problems(bundle).isEmpty()) return true;
        Path installedMacros = resolveWorkspaceDir().resolve(PlatformDbtMacros.DIRECTORY);
        Path frozenMacros = bundle.resolve(PlatformDbtMacros.DIRECTORY);
        try {
            for (String file : PlatformDbtMacros.FILES) {
                if (Files.mismatch(installedMacros.resolve(file), frozenMacros.resolve(file)) != -1) return true;
            }
            return false;
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_READ_FAILED",
                "无法核对已部署任务与当前平台宏文件", failure);
        }
    }

    /**
     * Regenerates a deployed bundle with the workspace's platform macros. Every other file stays as deployed, so the
     * task keeps its models, business macros, packages and sources. The new bundle is retained like a deployment.
     */
    public String refreshDeploymentPlatformMacros(String bundleChecksum) {
        Path workspaceDir = resolveWorkspaceDir();
        PlatformDbtMacros.requireWorkspace(workspaceDir);
        Path source = verifyCandidateProject(bundleChecksum);
        Path scopedRoot = workspaceDir.resolve(SCOPED_ROOT_DIR);
        Path temporary = scopedRoot.resolve(".candidate-" + UUID.randomUUID());
        try {
            copyBundleInputs(source, temporary);
            PlatformDbtMacros.replaceInBundle(temporary, workspaceDir);
            PlatformDbtMacros.requireDeploymentBundle(temporary);
            BundleDigest digest = digestDirectory(temporary);
            Path stableProject = scopedRoot.resolve("candidate-" + digest.checksum());
            promoteCandidateProject(temporary, stableProject, digest.checksum());
            retainDeploymentProject(digest.checksum());
            return digest.checksum();
        } catch (IOException failure) {
            deleteRecursively(temporary);
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_WRITE_FAILED",
                "Unable to regenerate the deployed dbt bundle", failure);
        } catch (RuntimeException failure) {
            deleteRecursively(temporary);
            throw failure;
        }
    }

    /** Copies the verified input files and preserves the model roots declared in the project. */
    private void copyBundleInputs(Path bundle, Path target) throws IOException {
        List<Path> inputs;
        try (var walk = Files.walk(bundle)) {
            inputs = walk.filter(Files::isRegularFile)
                .filter(path -> !ACTIVE_MARKER.equals(path.getFileName().toString()))
                .filter(path -> !isDbtRuntimeOutput(bundle, path))
                .toList();
        }
        Files.createDirectories(target);
        for (Path modelRoot : modelRoots(bundle, true)) {
            Files.createDirectories(target.resolve(bundle.relativize(modelRoot)));
        }
        for (Path input : inputs) {
            Path copy = target.resolve(bundle.relativize(input).toString()).normalize();
            ensureInside(target, copy);
            Files.createDirectories(copy.getParent());
            Files.copy(input, copy);
        }
    }

    /** Marks a deterministic candidate bundle eligible for normal age/count cleanup. */
    public void releaseCandidateProject(String bundleChecksum) {
        if (bundleChecksum == null || !SHA_256.matcher(bundleChecksum).matches()) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_INVALID", "Invalid candidate bundle checksum");
        }
        Path workspaceDir = resolveWorkspaceDir();
        Path project = workspaceDir.resolve(SCOPED_ROOT_DIR).resolve("candidate-" + bundleChecksum).normalize();
        ensureInside(workspaceDir.resolve(SCOPED_ROOT_DIR), project);
        try {
            Files.deleteIfExists(project.resolve(ACTIVE_MARKER));
        } catch (IOException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_BUNDLE_RELEASE_FAILED",
                "Unable to release the candidate dbt project",
                failure
            );
        }
    }

    /**
     * Views a deployed bundle lists for its task. A bundle directory that no longer exists lists none, so syncing or
     * auto-following the task can still write a new bundle; a bundle that exists but fails verification still fails.
     */
    public List<PlanningViewMember> planningViews(String bundleChecksum) {
        if (bundleChecksum == null) return List.of();
        if (SHA_256.matcher(bundleChecksum).matches()) {
            Path project = resolveWorkspaceDir().resolve(SCOPED_ROOT_DIR).normalize().resolve("candidate-" + bundleChecksum);
            if (Files.notExists(project, LinkOption.NOFOLLOW_LINKS)) return List.of();
        }
        return PlanningViewMember.read(verifyCandidateProject(bundleChecksum));
    }

    /**
     * Resolves a deterministic candidate project for artifact synchronization and verifies that
     * dbt did not mutate any immutable input. Runtime-owned target/log output is deliberately
     * excluded from the original bundle digest.
     */
    public Path verifyCandidateProject(String bundleChecksum) {
        if (bundleChecksum == null || !SHA_256.matcher(bundleChecksum).matches()) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_INVALID", "Invalid candidate bundle checksum");
        }
        Path workspaceDir = resolveWorkspaceDir();
        Path scopedRoot = workspaceDir.resolve(SCOPED_ROOT_DIR).normalize();
        Path project = scopedRoot.resolve("candidate-" + bundleChecksum).normalize();
        ensureInside(scopedRoot, project);
        if (
            Files.isSymbolicLink(project) ||
            !Files.isDirectory(project, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw new ScopedProjectException(
                "MATERIALIZATION_BUNDLE_MISSING",
                "Candidate dbt project is unavailable"
            );
        }
        try (var walk = Files.walk(project)) {
            if (walk.anyMatch(Files::isSymbolicLink)) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_BUNDLE_CONFLICT",
                    "Candidate dbt project contains a symbolic link"
                );
            }
        } catch (IOException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_BUNDLE_READ_FAILED",
                "Unable to inspect the candidate dbt project",
                failure
            );
        }
        try {
            if (!bundleChecksum.equals(digestDirectory(project).checksum())) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_BUNDLE_CONFLICT",
                    "Candidate dbt project input does not match its bundle checksum"
                );
            }
            return project;
        } catch (IOException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_BUNDLE_READ_FAILED",
                "Unable to verify the candidate dbt project",
                failure
            );
        }
    }

    /** Compares verified deployment inputs, ignoring only the generated identity suffix on the exact root models. */
    public boolean sameScheduledProject(String earlierChecksum, List<CandidateArtifactEntry> earlierRoots,
        String laterChecksum, List<CandidateArtifactEntry> laterRoots) {
        if (earlierChecksum.equals(laterChecksum)) return true;
        Path earlier = verifyCandidateProject(earlierChecksum);
        Path later = verifyCandidateProject(laterChecksum);
        Map<String, CandidateArtifactEntry> oldSelectors = new LinkedHashMap<>();
        Map<String, CandidateArtifactEntry> newSelectors = new LinkedHashMap<>();
        for (var root : earlierRoots) oldSelectors.put(dbtSelector(root.dbtUniqueId()), root);
        for (var root : laterRoots) newSelectors.put(dbtSelector(root.dbtUniqueId()), root);
        if (!oldSelectors.keySet().equals(newSelectors.keySet())) return false;
        try {
            List<Path> oldFiles = scheduledProjectFiles(earlier);
            if (!oldFiles.equals(scheduledProjectFiles(later))) return false;
            for (Path relative : oldFiles) {
                Path before = earlier.resolve(relative);
                Path after = later.resolve(relative);
                if (Files.mismatch(before, after) == -1) continue;
                String selector = sqlNodeName(relative.toString().replace('\\', '/'));
                var oldIdentity = oldSelectors.get(selector);
                var newIdentity = newSelectors.get(selector);
                if (oldIdentity == null || newIdentity == null) return false;
                String oldContent = Files.readString(before, StandardCharsets.UTF_8);
                String newContent = Files.readString(after, StandardCharsets.UTF_8);
                String oldSuffix = releaseIdentityConfig(oldIdentity);
                String newSuffix = releaseIdentityConfig(newIdentity);
                if (!oldContent.endsWith(oldSuffix) || !newContent.endsWith(newSuffix)
                    || !oldContent.substring(0, oldContent.length() - oldSuffix.length())
                        .equals(newContent.substring(0, newContent.length() - newSuffix.length()))) return false;
            }
            return true;
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_READ_FAILED",
                "无法核对定时任务前后版本的固定工程", failure);
        }
    }

    private static List<Path> scheduledProjectFiles(Path project) throws IOException {
        try (var files = Files.walk(project)) {
            return files.filter(Files::isRegularFile)
                .filter(path -> !ACTIVE_MARKER.equals(path.getFileName().toString()) && !isDbtRuntimeOutput(project, path))
                .map(project::relativize).sorted().toList();
        }
    }

    /** Old bundles remain immutable and are ineligible for another structure execution. */
    public boolean isCreateOnlyStructureProject(String bundleChecksum) {
        Path project = verifyCandidateProject(bundleChecksum);
        try {
            Object variables = readProjectConfiguration(project).get("vars");
            Object rawProof = variables instanceof Map<?, ?> values ? values.get(STRUCTURE_PROOF) : null;
            return rawProof instanceof Map<?, ?> proof &&
                "STRUCTURE_BUILD".equals(proof.get("purpose")) &&
                Integer.valueOf(1).equals(proof.get("schemaVersion")) &&
                "CREATE_ONLY".equals(proof.get("mode"));
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_READ_FAILED",
                "无法读取建表运行项目的安全证明", failure);
        }
    }

    private void writePlannedProjectConfiguration(Path project) throws IOException {
        Map<Object,Object> configuration=readProjectConfiguration(project);
        Object start=configuration.get("on-run-start");
        if (start!=null && !List.of().equals(start) && !"".equals(start)
            && !List.of("{{ ensure_date_helpers() }}").equals(start)) {
            throw new ScopedProjectException("MODEL_RUN_PROJECT_HOOK_UNSUPPORTED",
                "工程包含额外的运行前操作，请改为独立受控任务后再生成数据运行计划");
        }
        Object end=configuration.get("on-run-end");
        if (end!=null && !List.of().equals(end) && !"".equals(end)) {
            throw new ScopedProjectException("MODEL_RUN_PROJECT_HOOK_UNSUPPORTED",
                "工程包含额外的运行后操作，请改为独立受控任务后再生成数据运行计划");
        }
        requireNoProjectModelHooks(configuration.get("models"));
        // Date helper installation belongs to structure deployment, which precedes data-only writes.
        configuration.remove("on-run-start");
        configuration.remove("on-run-end");
        Files.writeString(project.resolve("dbt_project.yml"),new Yaml().dump(configuration),StandardCharsets.UTF_8);
    }

    private static void requireNoProjectModelHooks(Object value) {
        if (!(value instanceof Map<?,?> mapping)) return;
        for (var item:mapping.entrySet()) {
            String key=String.valueOf(item.getKey()).replaceFirst("^\\+", "");
            if (Set.of("pre-hook","pre_hook","post-hook","post_hook","grants").contains(key)
                && item.getValue()!=null && !List.of().equals(item.getValue()) && !Map.of().equals(item.getValue()) && !"".equals(item.getValue())) {
                throw new ScopedProjectException("MODEL_RUN_PROJECT_HOOK_UNSUPPORTED",
                    "工程模型配置包含额外执行或授权操作，不能纳入当前数据运行预算");
            }
            requireNoProjectModelHooks(item.getValue());
        }
    }

    private void writeStructureProof(Path project) throws IOException {
        Map<Object, Object> configuration = readProjectConfiguration(project);
        Object original = configuration.get("vars");
        if (original != null && !(original instanceof Map<?, ?>)) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_INVALID", "dbt project vars must be a mapping");
        }
        Map<Object, Object> variables = original instanceof Map<?, ?> values
            ? new LinkedHashMap<>(values) : new LinkedHashMap<>();
        Map<String, Object> proof = new LinkedHashMap<>();
        proof.put("purpose", "STRUCTURE_BUILD");
        proof.put("schemaVersion", 1);
        proof.put("mode", "CREATE_ONLY");
        variables.put(STRUCTURE_PROOF, proof);
        configuration.put("vars", variables);
        Files.writeString(project.resolve("dbt_project.yml"), new Yaml().dump(configuration), StandardCharsets.UTF_8);
    }

    private Map<Object, Object> readProjectConfiguration(Path project) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(16);
        options.setCodePointLimit(256 * 1024);
        Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(options)).load(
                Files.readString(project.resolve("dbt_project.yml"), StandardCharsets.UTF_8));
        } catch (org.yaml.snakeyaml.error.YAMLException invalid) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_INVALID", "dbt project configuration is invalid", invalid);
        }
        if (!(loaded instanceof Map<?, ?> values)) {
            throw new ScopedProjectException("MATERIALIZATION_BUNDLE_INVALID", "dbt project configuration must be a mapping");
        }
        return new LinkedHashMap<>(values);
    }

    private CandidateOverlay validateCandidateOverlay(
        Path workspaceDir,
        List<CandidateArtifactEntry> requestedEntries,
        CandidateOrigin origin,
        boolean frozenDependencies,
        boolean deferManagedDependencies
    ) {
        return validateCandidateOverlay(workspaceDir,requestedEntries,origin,frozenDependencies,deferManagedDependencies,Set.of());
    }

    private CandidateOverlay validateCandidateOverlay(
        Path workspaceDir,List<CandidateArtifactEntry> requestedEntries,CandidateOrigin origin,
        boolean frozenDependencies,boolean deferManagedDependencies,Set<String> plannedSqlPaths
    ) {
        return validateCandidateOverlay(workspaceDir, requestedEntries, origin, frozenDependencies, deferManagedDependencies,
            plannedSqlPaths, Set.of());
    }

    private CandidateOverlay validateCandidateOverlay(
        Path workspaceDir,List<CandidateArtifactEntry> requestedEntries,CandidateOrigin origin,
        boolean frozenDependencies,boolean deferManagedDependencies,Set<String> plannedSqlPaths,Set<String> deploymentProxyPaths
    ) {
        if (requestedEntries == null || requestedEntries.isEmpty()) {
            throw new ScopedProjectException("MATERIALIZATION_SCOPE_EMPTY", "Candidate artifact scope is empty");
        }
        if (requestedEntries.size() > MAX_CANDIDATE_ENTRIES) {
            throw new ScopedProjectException("MATERIALIZATION_SCOPE_TOO_LARGE", "Candidate artifact scope exceeds 100 entries");
        }
        requestedEntries.forEach(this::validateCandidateEntry);
        List<CandidateArtifactEntry> entries = requestedEntries
            .stream()
            .sorted(Comparator.comparing(entry -> entry.modelSpecId().toString()))
            .toList();
        Set<UUID> modelIds = new LinkedHashSet<>();
        Map<String, CandidateArtifact> artifactsByPath = new LinkedHashMap<>();
        Map<String, CandidateArtifact> artifactsByNode = new LinkedHashMap<>();
        Set<String> selectors = new LinkedHashSet<>();
        long candidateBytes = 0;
        for (CandidateArtifactEntry entry : entries) {
            if (!modelIds.add(entry.modelSpecId())) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_SCOPE_DUPLICATE",
                    "Candidate scope contains the same ModelSpec more than once"
                );
            }
            String selector = dbtSelector(entry.dbtUniqueId());
            if (!selectors.add(selector)) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_SCOPE_DUPLICATE",
                    "Candidate scope contains the same dbt selector more than once"
                );
            }
            for (CandidateArtifact artifact : entry.artifacts()) {
                String normalizedPath = candidateArtifactPath(artifact.path(),!plannedSqlPaths.isEmpty());
                CandidateArtifact normalized = new CandidateArtifact(
                    normalizedPath,
                    artifact.contentChecksum(),
                    artifact.content(),
                    StringUtils.hasText(artifact.nodeKind()) ? artifact.nodeKind().trim().toUpperCase(Locale.ROOT) : null,
                    StringUtils.hasText(artifact.materialization()) ? artifact.materialization().trim().toLowerCase(Locale.ROOT) : null,
                    normalizeExecutionSettings(artifact.executionSettings())
                );
                // Partial runs carry the same technical file on each consumer. Count its verified declaration once.
                if (("STG".equals(normalized.nodeKind()) || "EPHEMERAL".equals(normalized.nodeKind()))
                    && normalized.equals(artifactsByPath.get(normalizedPath))) {
                    continue;
                }
                byte[] bytes = artifact.content().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_ARTIFACT_BYTES) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_ARTIFACT_TOO_LARGE",
                        "Candidate artifact exceeds 5 MiB: " + normalizedPath
                    );
                }
                candidateBytes += bytes.length;
                if (candidateBytes > MAX_BUNDLE_BYTES) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_BUNDLE_TOO_LARGE",
                        "Candidate artifact bundle exceeds 100 MiB"
                    );
                }
                String actualChecksum = sha256(bytes);
                if (!actualChecksum.equals(artifact.contentChecksum())) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_ARTIFACT_STALE",
                        "Candidate artifact checksum does not match content: " + normalizedPath
                    );
                }
                // Package copies of platform macros and dbt manifest fragments are never written: the checked
                // macros/dts_platform directory provides them.
                if (com.yuzhi.dts.platform.service.modeling.RuntimeProvidedDbtMacros.contains(normalizedPath, artifact.content())
                    || isPackageCopyOfPlatformMacro(workspaceDir, normalizedPath, artifact.content())) {
                    continue;
                }
                String node = sqlNodeName(normalizedPath);
                CandidateArtifact existingPath = artifactsByPath.get(normalizedPath);
                if (existingPath != null && (!existingPath.contentChecksum().equals(normalized.contentChecksum()) ||
                    !sameRuntimeDeclaration(existingPath, normalized))) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_NODE_CONFLICT",
                        "Candidate artifacts disagree on path: " + normalizedPath
                    );
                }
                if (existingPath != null) {
                    CandidateArtifact preferred = preferModelDeclaration(existingPath, normalized);
                    artifactsByPath.put(normalizedPath, preferred);
                    if (node != null) artifactsByNode.put(node, preferred);
                    continue;
                }
                if (node != null) {
                    CandidateArtifact existingNode = artifactsByNode.get(node);
                    if (
                        existingNode != null &&
                        (!existingNode.contentChecksum().equals(normalized.contentChecksum()) ||
                            !sameRuntimeDeclaration(existingNode, normalized))
                    ) {
                        throw new ScopedProjectException(
                            "MATERIALIZATION_NODE_CONFLICT",
                            "Candidate artifacts disagree on dbt node: " + node
                        );
                    }
                    if (existingNode != null) {
                        CandidateArtifact preferred = preferModelDeclaration(existingNode, normalized);
                        artifactsByPath.remove(existingNode.path());
                        artifactsByPath.put(preferred.path(), preferred);
                        artifactsByNode.put(node, preferred);
                        continue;
                    }
                    artifactsByNode.put(node, normalized);
                }
                artifactsByPath.put(normalizedPath, normalized);
            }
            if (!artifactsByNode.containsKey(selector)) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_ARTIFACT_MISSING",
                    "Candidate does not contain its selected dbt SQL node: " + selector
                );
            }
        }
        Map<String, Path> workspaceNodes = indexResourceFiles(
            workspaceDir.resolve("models"),
            Set.of(".sql")
        );
        validateCandidateMacros(workspaceDir, artifactsByPath.values());
        for (Map.Entry<String, CandidateArtifact> node : artifactsByNode.entrySet()) {
            Path workspaceNode = workspaceNodes.get(node.getKey());
            if (workspaceNode == null) continue;
            CandidateArtifact artifact = node.getValue();
            if (deploymentProxyPaths.contains(artifact.path())) continue;
            if(frozenDependencies && plannedSqlPaths.contains(artifact.path())) continue;
            if (frozenDependencies && (artifact.path().startsWith("models/.dts-pinned-dependencies/")
                || com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.isBridgePath(artifact.path()))
                && "EPHEMERAL".equals(artifact.nodeKind()) && "ephemeral".equals(artifact.materialization())) continue;
            try {
                String workspaceContent = Files.readString(workspaceNode, StandardCharsets.UTF_8);
                String workspaceChecksum = sha256(workspaceContent.getBytes(StandardCharsets.UTF_8));
                CandidateArtifactEntry identity = entries.stream()
                    .filter(entry -> dbtSelector(entry.dbtUniqueId()).equals(node.getKey())).findFirst().orElse(null);
                boolean exactFrozenArtifact = false;
                if (frozenDependencies) {
                    String rendered = artifactContent(artifact, identity, origin);
                    exactFrozenArtifact = workspaceContent.equals(rendered);
                    var managed = ManagedDbtDependencyProxy.target(artifact.path(), artifact.content());
                    if (!exactFrozenArtifact && managed != null && workspaceDir.resolve(artifact.path()).equals(workspaceNode)) {
                        exactFrozenArtifact = workspaceContent.equals(managed.boundSql(rendered));
                    }
                }
                if (!workspaceChecksum.equals(artifact.contentChecksum()) && !exactFrozenArtifact) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_NODE_CONFLICT",
                        "Candidate node conflicts with the dbt workspace: " + node.getKey()
                    );
                }
            } catch (IOException failure) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_WORKSPACE_READ_FAILED",
                    "Unable to inspect workspace node: " + node.getKey(),
                    failure
                );
            }
        }
        bindManagedDependencyProxies(artifactsByPath, artifactsByNode, deferManagedDependencies);
        validateCandidateDependencyGraph(artifactsByNode);
        return new CandidateOverlay(
            List.copyOf(entries),
            List.copyOf(selectors),
            Map.copyOf(artifactsByPath),
            Set.copyOf(artifactsByNode.keySet())
        );
    }

    private static boolean sameRuntimeDeclaration(CandidateArtifact left, CandidateArtifact right) {
        if (!left.path().startsWith("models/") || !left.path().endsWith(".sql")) return true;
        return MATERIALIZED_NODE_KINDS.contains(Objects.toString(left.nodeKind(), "")) ==
            MATERIALIZED_NODE_KINDS.contains(Objects.toString(right.nodeKind(), "")) &&
            Objects.equals(left.materialization(), right.materialization()) &&
            left.executionSettings().equals(right.executionSettings());
    }

    private static CandidateArtifact preferModelDeclaration(CandidateArtifact first, CandidateArtifact duplicate) {
        if (!first.path().startsWith("models/") || !first.path().endsWith(".sql") ||
            "MODEL".equals(first.nodeKind()) || !"MODEL".equals(duplicate.nodeKind())) return first;
        return duplicate;
    }

    /** These newly restored values become SQL identifiers and macro names inside dbt. */
    private static Map<String, Object> normalizeExecutionSettings(Map<String, Object> requested) {
        Map<String, Object> settings = new LinkedHashMap<>();
        Object key = requested.get("unique_key");
        if (key != null) {
            if (key instanceof String name && INCREMENTAL_KEY.matcher(name).matches()) {
                settings.put("unique_key", name);
            } else if (key instanceof List<?> names && names.stream().allMatch(
                name -> name instanceof String text && INCREMENTAL_KEY.matcher(text).matches())) {
                settings.put("unique_key", List.copyOf(names));
            } else {
                throw new ScopedProjectException("MATERIALIZATION_EXECUTION_SETTING_INVALID",
                    "增量配置 unique_key 只能使用字段名或字段名数组，请核对导入模型的增量配置");
            }
        }
        Object strategy = requested.get("incremental_strategy");
        if (strategy != null) {
            if (!(strategy instanceof String name) || !INCREMENTAL_STRATEGY.matcher(name).matches()) {
                throw new ScopedProjectException("MATERIALIZATION_EXECUTION_SETTING_INVALID",
                    "增量配置 incremental_strategy 必须使用策略名称，请核对导入模型的增量配置");
            }
            settings.put("incremental_strategy", strategy);
        }
        return Collections.unmodifiableMap(settings);
    }

    /** Bind only the exact authoring placeholder to a node in the immutable runtime scope.
     * The target is either a selected BUILD model or a revision-verified REUSE proxy.
     * Never fall back to a mutable workspace table or execute the placeholder as data.
     */
    private void bindManagedDependencyProxies(
        Map<String, CandidateArtifact> artifactsByPath,
        Map<String, CandidateArtifact> artifactsByNode,
        boolean deferBinding
    ) {
        for (CandidateArtifact artifact : List.copyOf(artifactsByPath.values())) {
            if (!ManagedDbtDependencyProxy.isOwnedPath(artifact.path())) continue;
            var target = ManagedDbtDependencyProxy.target(artifact.path(), artifact.content());
            if (target == null) {
                throw new ScopedProjectException("MODEL_DBT_DEPENDENCY_PROXY_INVALID",
                    "Managed upstream placeholder was modified: " + artifact.path());
            }
            if (deferBinding) continue;
            String selector = target.selector();
            String proxy = sqlNodeName(artifact.path());
            if (selector.equals(proxy) || !artifactsByNode.containsKey(selector)) {
                throw new ScopedProjectException("MODEL_DBT_DEPENDENCY_PROXY_UNBOUND",
                    "Managed upstream has no pinned runtime model: " + target.dbtUniqueId());
            }
            String sql = target.boundSql(artifact.content());
            CandidateArtifact bound = new CandidateArtifact(
                artifact.path(), sha256(sql.getBytes(StandardCharsets.UTF_8)), sql, "EPHEMERAL", "ephemeral",
                artifact.executionSettings()
            );
            artifactsByPath.put(artifact.path(), bound);
            artifactsByNode.put(proxy, bound);
        }
    }

    private void validateCandidateDependencyGraph(Map<String, CandidateArtifact> artifactsByNode) {
        Set<String> visited = new LinkedHashSet<>();
        Set<String> active = new LinkedHashSet<>();
        ArrayDeque<String> path = new ArrayDeque<>();
        artifactsByNode
            .keySet()
            .stream()
            .sorted()
            .forEach(node -> visitCandidateDependency(node, artifactsByNode, visited, active, path));
    }

    private void visitCandidateDependency(
        String node,
        Map<String, CandidateArtifact> artifactsByNode,
        Set<String> visited,
        Set<String> active,
        ArrayDeque<String> path
    ) {
        if (visited.contains(node)) return;
        active.add(node);
        path.addLast(node);
        List<String> dependencies = extractRefs(artifactsByNode.get(node).content())
            .stream()
            .map(this::normalizeName)
            .filter(artifactsByNode::containsKey)
            .distinct()
            .sorted()
            .toList();
        for (String dependency : dependencies) {
            if (active.contains(dependency)) {
                List<String> cycle = new ArrayList<>(path);
                cycle.add(dependency);
                throw new ScopedProjectException(
                    "MATERIALIZATION_DEPENDENCY_CYCLE",
                    "Candidate dbt dependency cycle detected: " + String.join(" -> ", cycle)
                );
            }
            visitCandidateDependency(dependency, artifactsByNode, visited, active, path);
        }
        path.removeLast();
        active.remove(node);
        visited.add(node);
    }

    private void validateCandidateEntry(CandidateArtifactEntry entry) {
        if (
            entry == null ||
            entry.modelSpecId() == null ||
            entry.modelRevision() < 1 ||
            entry.implementationRevision() < 1 ||
            entry.modelChecksum() == null ||
            !SHA_256.matcher(entry.modelChecksum()).matches() ||
            entry.implementationChecksum() == null ||
            !SHA_256.matcher(entry.implementationChecksum()).matches() ||
            entry.dbtUniqueId() == null ||
            !DBT_UNIQUE_ID.matcher(entry.dbtUniqueId()).matches() ||
            entry.artifacts() == null ||
            entry.artifacts().isEmpty() ||
            entry.artifacts().stream().anyMatch(artifact ->
                artifact == null ||
                artifact.path() == null ||
                artifact.contentChecksum() == null ||
                !SHA_256.matcher(artifact.contentChecksum()).matches() ||
                artifact.content() == null
            )
        ) {
            throw new ScopedProjectException(
                "MATERIALIZATION_ARTIFACT_INVALID",
                "Candidate artifact entry is incomplete or invalid"
            );
        }
    }

    private String candidateArtifactPath(String rawPath) {
        return candidateArtifactPath(rawPath,false);
    }

    private String candidateArtifactPath(String rawPath,boolean managedPlan) {
        if (!StringUtils.hasText(rawPath)) {
            throw new ScopedProjectException("MATERIALIZATION_ARTIFACT_INVALID", "Candidate artifact path is required");
        }
        Path path;
        try {
            path = Path.of(rawPath.replace('\\', '/')).normalize();
        } catch (RuntimeException failure) {
            throw new ScopedProjectException("MATERIALIZATION_ARTIFACT_INVALID", "Candidate artifact path is invalid");
        }
        String normalized = path.toString().replace('\\', '/');
        if (
            path.isAbsolute() ||
            normalized.equals("..") ||
            normalized.startsWith("../") ||
            !(
                (normalized.startsWith("models/") &&
                    (normalized.endsWith(".sql") || normalized.endsWith(".yml") || normalized.endsWith(".yaml"))) ||
                (isMacroPath(normalized) && normalized.endsWith(".sql")) || (managedPlan && isManagedPlanFile(normalized))
            )
        ) {
            throw new ScopedProjectException(
                "MATERIALIZATION_ARTIFACT_INVALID",
                "Candidate artifact must be a SQL/YAML file below models/ or a SQL macro below macros/"
            );
        }
        return normalized;
    }

    private void copyCandidateDependencies(
        Path workspaceDir,
        Path scopedProjectDir,
        CandidateOverlay overlay,
        boolean verifiedBundle
    ) throws IOException {
        Map<String, Path> workspaceNodes = new LinkedHashMap<>();
        List<Path> roots = modelRoots(workspaceDir, verifiedBundle);
        for (Path modelRoot : roots) {
            Path relativeRoot = workspaceDir.relativize(modelRoot);
            Path scopedModelRoot = scopedProjectDir.resolve(relativeRoot).normalize();
            ensureInside(scopedProjectDir, scopedModelRoot);
            Files.createDirectories(scopedModelRoot);
            indexResourceFiles(modelRoot, Set.of(".sql")).forEach(workspaceNodes::putIfAbsent);
        }
        Map<String, Path> seedsByName = indexResourceFiles(
            workspaceDir.resolve("seeds"),
            Set.of(".csv", ".tsv")
        );
        Map<String, Path> snapshotsByName = indexResourceFiles(
            workspaceDir.resolve("snapshots"),
            Set.of(".sql")
        );
        Set<SourceReference> requiredSources = new LinkedHashSet<>();
        Set<String> visitedWorkspaceNodes = new LinkedHashSet<>();
        ArrayDeque<String> pendingRefs = new ArrayDeque<>();
        for (CandidateArtifact artifact : overlay.artifactsByPath().values()) {
            if(isManagedPlanFile(artifact.path())) continue;
            requiredSources.addAll(extractSources(artifact.content()));
            pendingRefs.addAll(extractRefs(artifact.content()));
        }
        while (!pendingRefs.isEmpty()) {
            String reference = normalizeName(pendingRefs.removeFirst());
            if (!StringUtils.hasText(reference) || overlay.overlayNodes().contains(reference)) continue;
            if (seedsByName.containsKey(reference)) {
                copyResourceWithCompanions(workspaceDir, scopedProjectDir, seedsByName.get(reference));
                continue;
            }
            if (snapshotsByName.containsKey(reference)) {
                copyResourceWithCompanions(workspaceDir, scopedProjectDir, snapshotsByName.get(reference));
                continue;
            }
            com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.BridgeTarget odsBridge =
                resolveOdsTemplateBridge(reference);
            if (odsBridge != null) {
                if (!visitedWorkspaceNodes.add(reference)) continue;
                writeOdsBridgeFile(scopedProjectDir, odsBridge);
                continue;
            }
            Path workspaceNode = workspaceNodes.get(reference);
            if (workspaceNode == null) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_DEPENDENCY_MISSING",
                    "Candidate dbt dependency is unavailable: " + reference
                );
            }
            if (!visitedWorkspaceNodes.add(reference)) continue;
            String dependencyText = readWorkspaceModelDependencyText(workspaceNode);
            requiredSources.addAll(extractSources(dependencyText));
            pendingRefs.addAll(extractRefs(dependencyText));
            copyResourceWithCompanions(workspaceDir, scopedProjectDir, workspaceNode);
        }
        Set<SourceReference> candidateSources = overlay
            .artifactsByPath()
            .values()
            .stream()
            .filter(artifact -> artifact.path().endsWith(".yml") || artifact.path().endsWith(".yaml"))
            .flatMap(artifact -> extractSourceDefinitions(artifact.content()).stream())
            .collect(LinkedHashSet::new, Set::add, Set::addAll);
        requiredSources.removeAll(candidateSources);
        copyRelevantSourceFiles(workspaceDir, scopedProjectDir, requiredSources, roots);
    }

    private static boolean isManagedPlanFile(String path) {
        return ".dts-runtime/run-plan.json".equals(path) || path.matches("\\.dts-runtime/trial/[0-9a-f-]{36}\\.json");
    }

    private com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.BridgeTarget resolveOdsTemplateBridge(
        String reference
    ) {
        if (odsTemplateRepository == null || !StringUtils.hasText(reference)) {
            return null;
        }
        var stored = odsTemplateRepository.findByCodeOrTableName(odsTemplateTenantId, reference);
        if (stored.isEmpty()) {
            return null;
        }
        var view = stored.orElseThrow().view();
        if (!reference.equalsIgnoreCase(view.tableName())) {
            return null;
        }
        String schema = resolveRuntimeTargetSchema(view.schemaName());
        return new com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.BridgeTarget(
            schema,
            view.tableName()
        );
    }

    private String resolveRuntimeTargetSchema(String templateSchemaFallback) {
        if (dbtConfigService != null) {
            try {
                var runtime = dbtConfigService.loadRuntimeConfig();
                if (runtime != null && StringUtils.hasText(runtime.schema())) {
                    return runtime.schema().trim().toLowerCase(Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        if (StringUtils.hasText(templateSchemaFallback)) {
            return templateSchemaFallback.trim().toLowerCase(Locale.ROOT);
        }
        return "public";
    }

    private void writeOdsBridgeFile(
        Path scopedProjectDir,
        com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.BridgeTarget target
    ) throws IOException {
        String relativePath = com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.bridgePath(target.tableName());
        Path file = scopedProjectDir.resolve(relativePath).normalize();
        ensureInside(scopedProjectDir, file);
        Files.createDirectories(file.getParent());
        Files.writeString(
            file,
            com.yuzhi.dts.platform.service.modeling.OdsPhysicalReferenceBridge.renderSql(target.schemaName(), target.tableName()),
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING
        );
    }

    private void writeCandidateArtifacts(
        Path scopedProjectDir, CandidateOverlay overlay, CandidateOrigin origin
    ) throws IOException {
        Map<String, CandidateArtifactEntry> entriesBySelector = new LinkedHashMap<>();
        for (CandidateArtifactEntry entry : overlay.entries()) {
            entriesBySelector.put(dbtSelector(entry.dbtUniqueId()), entry);
        }
        for (CandidateArtifact artifact : overlay.artifactsByPath().values()) {
            Path target = scopedProjectDir.resolve(artifact.path()).normalize();
            ensureInside(scopedProjectDir, target);
            Files.createDirectories(target.getParent());
            CandidateArtifactEntry identity = entriesBySelector.get(
                sqlNodeName(artifact.path())
            );
            String content = artifactContent(artifact, identity, origin);
            Files.writeString(
                target,
                content,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            );
        }
    }

    private String artifactContent(CandidateArtifact artifact, CandidateArtifactEntry identity,
        CandidateOrigin origin) throws JsonProcessingException {
        String content = modelMaterializationConfig(artifact) + (identity == null ? artifact.content()
            : artifact.content() + (artifact.content().endsWith("\n") ? "" : "\n") + releaseIdentityConfig(identity));
        if (origin == CandidateOrigin.STRUCTURE_BUILD && sqlNodeName(artifact.path()) != null) {
            content += (content.endsWith("\n") ? "" : "\n") + structureConfig(artifact, identity);
        }
        return content;
    }

    /**
     * How a node lands is the model's decision: the materialization recorded for it when it was imported or
     * compiled (for a package, what its own dbt_project.yml folder config resolved to). It goes first, so a
     * config() written in the SQL itself still wins, the same order dbt applies to folder and in-file config.
     * Only a node that declares nothing falls back to the workspace project default.
     */
    private static String modelMaterializationConfig(CandidateArtifact artifact) throws JsonProcessingException {
        if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql") ||
            !StringUtils.hasText(artifact.nodeKind()) ||
            !MATERIALIZED_NODE_KINDS.contains(artifact.nodeKind())) {
            return "";
        }
        String prefix = "";
        if (StringUtils.hasText(artifact.materialization())) {
            String materialization = artifact.materialization();
            if (!MATERIALIZATION_NAME.matcher(materialization).matches()) {
                throw new ScopedProjectException("MATERIALIZATION_DECLARATION_INVALID",
                    "模型记录的物化方式无效，请核对模型配置后重新导入或编译");
            }
            prefix = "{{ config(materialized='" + materialization + "') }}\n";
        }
        if (!artifact.executionSettings().isEmpty()) {
            String json = CONFIG_JSON.writeValueAsString(artifact.executionSettings());
            prefix += "{{ config(**fromjson(" + CONFIG_JSON.writeValueAsString(json) + ")) }}\n";
        }
        return prefix;
    }

    private static String structureConfig(CandidateArtifact artifact, CandidateArtifactEntry identity) throws JsonProcessingException {
        if (!StringUtils.hasText(artifact.nodeKind()) || !StringUtils.hasText(artifact.materialization())) {
            throw new ScopedProjectException("MATERIALIZATION_STRUCTURE_DESCRIPTOR_REQUIRED",
                "建表节点缺少物化描述，请重新编译或导入模型后再构建");
        }
        String kind = artifact.nodeKind().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MODEL", "STG", "EPHEMERAL").contains(kind) || identity != null && !"MODEL".equals(kind)) {
            throw new ScopedProjectException("MATERIALIZATION_STRUCTURE_DESCRIPTOR_REQUIRED",
                "建表节点的角色与所选模型不一致，请重新编译或导入模型后再构建");
        }
        String materialization;
        if (identity == null) {
            // Technical and pinned dependency nodes participate in compilation without replacing warehouse views.
            materialization = "ephemeral";
        } else {
            materialization = switch (artifact.materialization().trim().toLowerCase(Locale.ROOT)) {
                case "table", "incremental" -> "dts_structure_table";
                case "view" -> "dts_structure_view";
                case "dts_schema_only" -> "";
                default -> throw new ScopedProjectException("MATERIALIZATION_STRUCTURE_MATERIALIZATION_UNSUPPORTED",
                    "该模型的物化方式不支持仅建结构，请先核对模型配置");
            };
        }
        String reuse = "";
        if (identity != null && identity.reviewedTable() != null) {
            if (!Set.of("dts_structure_table","").contains(materialization))
                throw new ScopedProjectException("MODEL_TABLE_REUSE_INVALID","本次确认仅适用于物理表");
            String value = CONFIG_JSON.writeValueAsString(identity.reviewedTable());
            if (identity.reviewedTable().recreate()) {
                materialization = "dts_structure_recreate";
                reuse = "dts_reviewed_table=fromjson(" + CONFIG_JSON.writeValueAsString(value) + "), ";
            } else {
                materialization = "dts_structure_reuse";
                reuse = "dts_reuse_existing=True, dts_reviewed_table=fromjson(" + CONFIG_JSON.writeValueAsString(value) + "), ";
            }
        }
        return "{{ config(" + reuse + (materialization.isEmpty() ? "" : "materialized='" + materialization + "', ") +
            "dts_build_purpose='STRUCTURE_BUILD') }}\n";
    }

    private static String releaseIdentityConfig(
        CandidateArtifactEntry entry
    ) {
        return (
            "{{ config(meta={'modelSpecId': '%s', 'modelRevision': %d, " +
            "'modelChecksum': '%s', 'implementationRevision': %d, " +
            "'implementationChecksum': '%s'}) }}\n"
        ).formatted(
            entry.modelSpecId(),
            entry.modelRevision(),
            entry.modelChecksum(),
            entry.implementationRevision(),
            entry.implementationChecksum()
        );
    }

    private BundleDigest digestDirectory(Path directory) throws IOException {
        MessageDigest digest = messageDigest();
        long totalBytes = 0;
        try (var walk = Files.walk(directory)) {
            List<Path> files = walk
                .filter(Files::isRegularFile)
                .filter(path -> !ACTIVE_MARKER.equals(path.getFileName().toString()))
                .filter(path -> !isDbtRuntimeOutput(directory, path))
                .sorted(Comparator.comparing(path -> directory.relativize(path).toString()))
                .toList();
            for (Path file : files) {
                byte[] content = Files.readAllBytes(file);
                if (content.length > MAX_ARTIFACT_BYTES) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_ARTIFACT_TOO_LARGE",
                        "Scoped project file exceeds 5 MiB: " + directory.relativize(file)
                    );
                }
                totalBytes += content.length;
                if (totalBytes > MAX_BUNDLE_BYTES) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_BUNDLE_TOO_LARGE",
                        "Scoped project exceeds 100 MiB"
                    );
                }
                digest.update(directory.relativize(file).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(content);
                digest.update((byte) 0);
            }
        }
        return new BundleDigest(HexFormat.of().formatHex(digest.digest()), totalBytes);
    }

    private static boolean isDbtRuntimeOutput(Path directory, Path path) {
        Path relative = directory.relativize(path);
        if (relative.getNameCount() == 0) {
            return false;
        }
        String root = relative.getName(0).toString();
        return "target".equals(root) || "logs".equals(root);
    }

    private void promoteCandidateProject(
        Path temporary,
        Path stableProject,
        String expectedChecksum
    ) throws IOException {
        if (Files.isDirectory(stableProject)) {
            if (!expectedChecksum.equals(digestDirectory(stableProject).checksum())) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_BUNDLE_CONFLICT",
                    "Existing candidate project does not match its bundle checksum"
                );
            }
            restoreMissingModelRoots(stableProject, expectedChecksum);
            deleteRecursively(temporary);
            return;
        }
        Files.createDirectories(stableProject.getParent());
        try {
            Files.move(temporary, stableProject, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, stableProject);
        } catch (java.nio.file.FileAlreadyExistsException concurrent) {
            if (
                !Files.isDirectory(stableProject) ||
                !expectedChecksum.equals(digestDirectory(stableProject).checksum())
            ) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_BUNDLE_CONFLICT",
                    "Concurrent candidate project preparation did not converge",
                    concurrent
                );
            }
            restoreMissingModelRoots(stableProject, expectedChecksum);
            deleteRecursively(temporary);
        }
    }

    private void restoreMissingModelRoots(Path project, String checksum) throws IOException {
        List<Path> missingRoots = modelRoots(project, true).stream()
            .filter(root -> Files.notExists(root, LinkOption.NOFOLLOW_LINKS))
            .toList();
        if (missingRoots.isEmpty()) return;

        // A file-identical bundle can be reused after restoring its empty roots.
        verifyCandidateProject(checksum);
        for (Path root : missingRoots) {
            Files.createDirectories(root);
        }
    }

    private void touchActiveMarker(Path stableProject) throws IOException {
        Files.writeString(
            stableProject.resolve(ACTIVE_MARKER),
            Instant.now().toString(),
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING
        );
        Files.setLastModifiedTime(stableProject, FileTime.from(Instant.now()));
    }

    private String dbtSelector(String uniqueId) {
        String[] parts = uniqueId.split("\\.", -1);
        return parts[2];
    }

    /** dbt or the platform runtime invokes these without a model call site, so packages must never redefine them. */
    private static final Pattern PLATFORM_INVOKED_MACRO = Pattern.compile(
        "generate_[a-z_]*_name|.*__.*|materialization_.*|test_.*|ensure_date_helpers|truncate_relation|"
            +"run_hooks|statement|noop_statement|run_query|make_temp_relation|get_create_table_as_sql|get_quoted_csv|"
            +"load_relation|load_result|should_full_refresh|is_incremental|dts_data_run_abort|"
            +"dts_structure_require_config|dts_structure_verify_existing|"
            +"dts_create_declared_table|dts_validate_declared_columns|dts_schema_physical_type|"
            +"dts_schema_existing_type_matches|dts_schema_existing_default_matches|dts_empty_relation"
    );
    private static final Pattern MACRO_DEFINITION = Pattern.compile("\\{%-?\\s*macro\\s+([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern MATERIALIZATION_DEFINITION = Pattern.compile("\\{%-?\\s*materialization\\b");
    private static final Pattern DEFINITION = Pattern.compile("\\{%-?\\s*(macro|test|materialization)\\s+([A-Za-z_][A-Za-z0-9_]*)");
    /** Materializations only macros/dts_platform may define. */
    private static final Pattern MANAGED_MATERIALIZATION = Pattern.compile(
        "\\{%-?\\s*materialization\\s+(?:dts_data_run|dts_schema_only|dts_structure_(?:table|view|reuse|recreate))\\b"
    );

    /**
     * Package macros may replace an ordinary workspace macro at the same path, so the macro the read-set guard expanded
     * is the one dbt runs. Workspace files that back hooks, run-operations or materializations stay authoritative, and a
     * macro name already defined by another workspace file is rejected because dbt would see it twice.
     */
    private static void validateCandidateMacros(Path workspaceDir, java.util.Collection<CandidateArtifact> artifacts) {
        Map<String, String> workspaceOwners = new LinkedHashMap<>();
        Map<String, String> workspaceContent = new LinkedHashMap<>();
        Path macrosDir = workspaceDir.resolve("macros");
        if (Files.isDirectory(macrosDir)) {
            try (var files = Files.walk(macrosDir)) {
                for (Path file : files.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".sql")).sorted().toList()) {
                    String relative = workspaceDir.relativize(file).toString().replace('\\', '/');
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    if (!PlatformDbtMacros.isPlatformPath(relative) && redefinesManagedMaterialization(content)) {
                        throw macroConflict("Workspace business macro redefines a platform materialization: " + relative);
                    }
                    workspaceContent.put(relative, content);
                    macroNames(content).forEach(name -> workspaceOwners.putIfAbsent(name, relative));
                }
            } catch (IOException failure) {
                throw new ScopedProjectException("MATERIALIZATION_WORKSPACE_READ_FAILED", "Unable to inspect workspace macros", failure);
            }
        }
        for (CandidateArtifact macro : artifacts) {
            if (!isMacroPath(macro.path())) continue;
            if (PlatformDbtMacros.isPlatformPath(macro.path())) {
                throw macroConflict("Candidate macro is placed in the platform macro directory: " + macro.path());
            }
            if (redefinesManagedMaterialization(macro.content())) {
                throw macroConflict("Candidate business macro redefines a platform materialization");
            }
            for (String name : macroNames(macro.content())) {
                if (PLATFORM_INVOKED_MACRO.matcher(name).matches()) {
                    throw macroConflict("Candidate macro redefines a platform-invoked macro: " + name);
                }
                String owner = workspaceOwners.get(name);
                if (owner != null && !owner.equals(macro.path())) {
                    throw macroConflict("Candidate macro " + name + " is already defined by workspace file " + owner);
                }
            }
            String existing = workspaceContent.get(macro.path());
            if (existing == null || sha256(existing.getBytes(StandardCharsets.UTF_8)).equals(macro.contentChecksum())) continue;
            if (MATERIALIZATION_DEFINITION.matcher(existing).find() || macroNames(existing).stream().anyMatch(name -> PLATFORM_INVOKED_MACRO.matcher(name).matches())) {
                throw macroConflict("Candidate macro conflicts with a platform workspace macro: " + macro.path());
            }
        }
    }

    /**
     * Older packages ship their own copy of a public platform macro at its old flat path (macros/nullif_placeholder.sql
     * and the like). dbt runs the platform copy in macros/dts_platform, so the package copy is left out; a file there
     * that also defines something else would lose it, and is rejected instead.
     */
    private static boolean isPackageCopyOfPlatformMacro(Path workspaceDir, String path, String content) {
        if (!PlatformDbtMacros.isLegacyPlatformPath(path)) return false;
        Path platformFile = workspaceDir.resolve(PlatformDbtMacros.DIRECTORY).resolve(path.substring("macros/".length()));
        String platformContent;
        try {
            platformContent = Files.readString(platformFile, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new ScopedProjectException("MATERIALIZATION_WORKSPACE_READ_FAILED", "Unable to read platform macro " + platformFile, failure);
        }
        Set<String> extra = new java.util.TreeSet<>(definitions(content));
        extra.removeAll(definitions(platformContent));
        if (!extra.isEmpty()) {
            throw macroConflict("包内 " + path + " 是平台宏的旧位置，运行时由平台版本替代，但它还定义了 "
                + String.join("、", extra) + "，请把这些定义移到其它宏文件");
        }
        return true;
    }

    private static Set<String> definitions(String content) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = DEFINITION.matcher(content == null ? "" : content);
        while (matcher.find()) names.add(matcher.group(1) + " " + matcher.group(2));
        return names;
    }

    private static boolean redefinesManagedMaterialization(String content) {
        return MANAGED_MATERIALIZATION.matcher(content).find() || macroNames(content).contains("dts_data_run_abort");
    }

    private static Set<String> macroNames(String content) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = MACRO_DEFINITION.matcher(content == null ? "" : content);
        while (matcher.find()) names.add(matcher.group(1));
        return names;
    }

    private static ScopedProjectException macroConflict(String message) {
        return new ScopedProjectException("MATERIALIZATION_NODE_CONFLICT", message);
    }

    private static boolean isMacroPath(String path) {
        return path != null && path.startsWith("macros/");
    }

    /** Package macros are not dbt nodes; they only carry the pure macros the read-set guard already expanded. */
    private String sqlNodeName(String path) {
        return path != null && path.endsWith(".sql") && !isMacroPath(path)
            ? normalizeName(stripExtension(Path.of(path).getFileName().toString()))
            : null;
    }

    private static String sha256(byte[] value) {
        MessageDigest digest = messageDigest();
        return HexFormat.of().formatHex(digest.digest(value));
    }

    private static MessageDigest messageDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    /**
     * Translate a scoped-project path from the container view ({@code workspaceDir}) to the host view
     * ({@code hostProjectDir}). Used so that paths handed to Airflow as {@code docker -v HOST:CONTAINER}
     * bind-mount sources resolve to the same physical directory the backend wrote to. When no host
     * mapping is configured, returns the path unchanged — correct for deployments where the backend is
     * not containerized or container and host paths are identical.
     */
    private String toExternalProjectDir(Path workspaceDir, Path scopedProjectDir) {
        String hostProjectDir = dbtProperties == null ? null : dbtProperties.getHostProjectDir();
        String scopedPath = scopedProjectDir.toString();
        if (!StringUtils.hasText(hostProjectDir)) {
            return scopedPath;
        }
        String workspacePath = workspaceDir.toString();
        String normalizedHost = Path.of(hostProjectDir).normalize().toString();
        if (workspacePath.equals(normalizedHost)) {
            return scopedPath;
        }
        if (!scopedPath.startsWith(workspacePath)) {
            LOG.warn(
                "[dbt-scoped] scoped path {} does not start with workspace path {}; returning container view",
                scopedPath,
                workspacePath
            );
            return scopedPath;
        }
        return normalizedHost + scopedPath.substring(workspacePath.length());
    }

    private Path resolveWorkspaceDir() {
        String projectDir = dbtConfigService.resolveProjectDir();
        if (!StringUtils.hasText(projectDir)) {
            throw new IllegalStateException("dbt projectDir 未配置，无法构造临时项目");
        }
        Path workspaceDir = Path.of(projectDir).normalize();
        if (!Files.isDirectory(workspaceDir)) {
            throw new IllegalStateException("dbt projectDir 不存在: " + workspaceDir);
        }
        // 关键前置校验：dbt_project.yml 必须存在
        // 若缺失，后续 copyRootFiles 会静默跳过，生成的 scoped 目录无法被 dbt 识别，
        // 容器里才报 "No dbt_project.yml found at /opt/dbt/dbt_project.yml"，
        // 该错误指向容器挂载路径而非实际 workspace，排查非常困难。
        Path dbtProjectYml = workspaceDir.resolve("dbt_project.yml");
        if (!Files.isRegularFile(dbtProjectYml)) {
            throw new IllegalStateException(
                "dbt workspace 不完整：缺少 " + dbtProjectYml
                + "。请确认已将完整 dbt 项目部署到 " + workspaceDir
                + "（或在平台的 dbt 配置中将 projectDir 指向实际项目根目录）。"
            );
        }
        return workspaceDir;
    }

    private Map<String, Path> indexResourceFiles(Path rootDir, Set<String> extensions) {
        if (rootDir == null || extensions == null || extensions.isEmpty() || !Files.isDirectory(rootDir)) {
            return Map.of();
        }
        Map<String, Path> indexed = new LinkedHashMap<>();
        try (var walk = Files.walk(rootDir)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String fileName = file.getFileName() == null ? null : file.getFileName().toString();
                if (!StringUtils.hasText(fileName)) {
                    continue;
                }
                String lower = fileName.toLowerCase(Locale.ROOT);
                boolean matched = extensions.stream().anyMatch(lower::endsWith);
                if (!matched) {
                    continue;
                }
                String stem = stripExtension(fileName);
                String normalizedStem = normalizeName(stem);
                if (StringUtils.hasText(normalizedStem)) {
                    indexed.putIfAbsent(normalizedStem, file);
                }
            }
        } catch (IOException ex) {
            LOG.warn("[dbt-scoped] failed to index {}: {}", rootDir, ex.getMessage());
        }
        return indexed;
    }

    private List<Path> modelRoots(Path workspaceDir, boolean verifiedBundle) {
        Path projectFile = workspaceDir.resolve("dbt_project.yml");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(16);
        options.setCodePointLimit(256 * 1024);
        try {
            Object loaded = new Yaml(new SafeConstructor(options)).load(
                Files.readString(projectFile, StandardCharsets.UTF_8)
            );
            Object configured = loaded instanceof Map<?, ?> root
                ? root.get("model-paths")
                : null;
            List<?> values = configured instanceof List<?> list
                ? list
                : List.of("models");
            List<Path> roots = new ArrayList<>();
            for (Object value : values) {
                if (!(value instanceof String raw) || !StringUtils.hasText(raw)) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_WORKSPACE_INVALID",
                        "dbt model-paths must contain relative text paths"
                    );
                }
                Path relative = Path.of(raw.trim()).normalize();
                String normalized = relative.toString().replace('\\', '/');
                if (
                    relative.isAbsolute() ||
                    normalized.equals("..") ||
                    normalized.startsWith("../")
                ) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_WORKSPACE_INVALID",
                        "dbt model-paths cannot leave the project workspace"
                    );
                }
                Path root = workspaceDir.resolve(relative).normalize();
                ensureInside(workspaceDir, root);
                // Empty directories are not part of a deployed bundle's verified file checksum.
                if (!Files.isDirectory(root) && !(verifiedBundle && Files.notExists(root, LinkOption.NOFOLLOW_LINKS))) {
                    throw new ScopedProjectException(
                        "MATERIALIZATION_WORKSPACE_INVALID",
                        "Configured dbt model path is unavailable: " + normalized
                    );
                }
                roots.add(root);
            }
            if (roots.isEmpty()) {
                throw new ScopedProjectException(
                    "MATERIALIZATION_WORKSPACE_INVALID",
                    "dbt model-paths cannot be empty"
                );
            }
            return List.copyOf(roots);
        } catch (ScopedProjectException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_WORKSPACE_INVALID",
                "Unable to read dbt model-paths",
                failure
            );
        }
    }

    /**
     * Build the ref()/source() dependency text for a workspace model that is not registered in the
     * logical modeling DB (e.g. STG-layer views). Appends adjacent .yml/.yaml companion files so
     * sources referenced via schema files are still discovered.
     */
    private String readWorkspaceModelDependencyText(Path modelFile) {
        StringBuilder builder = new StringBuilder();
        if (modelFile != null && Files.isRegularFile(modelFile)) {
            try {
                builder.append(Files.readString(modelFile, StandardCharsets.UTF_8)).append('\n');
            } catch (IOException ex) {
                LOG.warn("[dbt-scoped] failed to read workspace model file {}: {}", modelFile, ex.getMessage());
            }
            appendIfPresent(builder, resolveCompanionPath(modelFile, ".yml"));
            appendIfPresent(builder, resolveCompanionPath(modelFile, ".yaml"));
        }
        return builder.toString();
    }

    private void appendIfPresent(StringBuilder builder, Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return;
        }
        try {
            builder.append(Files.readString(path, StandardCharsets.UTF_8)).append('\n');
        } catch (IOException ex) {
            LOG.warn("[dbt-scoped] failed to read companion file {}: {}", path, ex.getMessage());
        }
    }

    private Set<String> extractRefs(String text) {
        if (!StringUtils.hasText(text)) {
            return Set.of();
        }
        Set<String> refs = new LinkedHashSet<>();
        Matcher matcher = REF_PATTERN.matcher(text);
        while (matcher.find()) {
            String packageName = normalizeName(matcher.group(1));
            String refName = normalizeName(matcher.group(2));
            if (!StringUtils.hasText(refName)) {
                continue;
            }
            if (StringUtils.hasText(packageName) && !isLocalPackageReference(packageName)) {
                continue;
            }
            refs.add(refName);
        }
        return refs;
    }

    private boolean isLocalPackageReference(String packageName) {
        // Two-arg ref(package, model) is treated as external by default.
        // Scoped projects only include local workspace resources.
        return false;
    }

    private Set<SourceReference> extractSources(String text) {
        if (!StringUtils.hasText(text)) {
            return Set.of();
        }
        Set<SourceReference> sources = new LinkedHashSet<>();
        Matcher matcher = SOURCE_PATTERN.matcher(text);
        while (matcher.find()) {
            String sourceName = normalizeName(matcher.group(1));
            String tableName = normalizeName(matcher.group(2));
            if (StringUtils.hasText(sourceName) && StringUtils.hasText(tableName)) {
                sources.add(new SourceReference(sourceName, tableName));
            }
        }
        return sources;
    }

    private void copyRootFiles(Path workspaceDir, Path scopedProjectDir) throws IOException {
        copyRootFileIfExists(workspaceDir, scopedProjectDir, "dbt_project.yml");
        copyRootFileIfExists(workspaceDir, scopedProjectDir, "packages.yml");
        copyRootFileIfExists(workspaceDir, scopedProjectDir, "dependencies.yml");
        copyRootFileIfExists(workspaceDir, scopedProjectDir, "package-lock.yml");
        copyRootFileIfExists(workspaceDir, scopedProjectDir, ".gitignore");
    }

    private void copyRootFileIfExists(Path workspaceDir, Path scopedProjectDir, String relativePath) throws IOException {
        Path source = workspaceDir.resolve(relativePath).normalize();
        if (!Files.isRegularFile(source)) {
            return;
        }
        Path target = scopedProjectDir.resolve(relativePath).normalize();
        ensureInside(scopedProjectDir, target);
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private void copyDirectoryIfExists(Path sourceDir, Path targetDir) throws IOException {
        if (sourceDir == null || targetDir == null || !Files.isDirectory(sourceDir)) {
            return;
        }
        try (var walk = Files.walk(sourceDir)) {
            for (Path source : walk.toList()) {
                Path relative = sourceDir.relativize(source);
                Path target = targetDir.resolve(relative).normalize();
                ensureInside(targetDir, target);
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(source)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /**
     * Platform dbt packages ship vendored with the release and sites never run dbt deps. When the release lock is
     * present only the files it lists are copied, after their digests match, so a partial upgrade, a stray dbt deps or
     * a file left behind by an older package version cannot change what dbt loads. Workspaces deployed before the lock
     * existed keep copying their dbt_packages directory as is.
     */
    private void copyVendoredPackages(Path workspaceDir, Path scopedProjectDir) throws IOException {
        Path sourceRoot = workspaceDir.resolve(VENDORED_PACKAGES_DIR);
        Path targetRoot = scopedProjectDir.resolve(VENDORED_PACKAGES_DIR);
        Path lock = workspaceDir.resolve(VENDORED_PACKAGES_LOCK);
        if (!Files.exists(lock, LinkOption.NOFOLLOW_LINKS)) {
            copyDirectoryIfExists(sourceRoot, targetRoot);
            return;
        }
        if (!Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS)) throw vendoredPackagesInvalid(VENDORED_PACKAGES_LOCK);
        Path realRoot;
        try {
            realRoot = sourceRoot.toRealPath();
        } catch (IOException missing) {
            throw vendoredPackagesInvalid(VENDORED_PACKAGES_DIR + "/");
        }
        Set<String> listed = new LinkedHashSet<>();
        for (String line : Files.readAllLines(lock, StandardCharsets.UTF_8)) {
            Matcher entry = VENDORED_LOCK_ENTRY.matcher(line);
            if (!entry.matches() || !listed.add(entry.group(2))) throw vendoredPackagesInvalid(VENDORED_PACKAGES_LOCK);
            // Segments cannot start with a dot, so an entry never leaves the directory or names a hidden file.
            String relative = entry.group(2);
            Path source = sourceRoot.resolve(relative);
            byte[] content;
            try {
                if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || !source.toRealPath().startsWith(realRoot)) {
                    throw vendoredPackagesInvalid(relative);
                }
                content = Files.readAllBytes(source);
            } catch (IOException unreadable) {
                throw vendoredPackagesInvalid(relative);
            }
            if (!sha256(content).equals(entry.group(1))) throw vendoredPackagesInvalid(relative);
            Path target = targetRoot.resolve(relative).normalize();
            ensureInside(targetRoot, target);
            Files.createDirectories(target.getParent());
            Files.write(target, content, StandardOpenOption.CREATE_NEW);
        }
        if (listed.isEmpty()) throw vendoredPackagesInvalid(VENDORED_PACKAGES_LOCK);
    }

    private static ScopedProjectException vendoredPackagesInvalid(String path) {
        LOG.warn("[dbt-scoped] vendored dbt package file is missing or modified: {}", path);
        return new ScopedProjectException(
            "MATERIALIZATION_DBT_PACKAGES_INVALID",
            "Platform dbt package file is missing or modified: " + path + "; redeploy services/dts-dbt from the release package"
        );
    }

    private void copyResourceWithCompanions(Path workspaceDir, Path scopedProjectDir, Path source) throws IOException {
        if (source == null || !Files.isRegularFile(source)) {
            return;
        }
        copyRelativeFile(workspaceDir, scopedProjectDir, source);
        copyCompanionFiles(workspaceDir, scopedProjectDir, source);
    }

    private void copyRelativeFile(Path workspaceDir, Path scopedProjectDir, Path source) throws IOException {
        Path normalizedSource = source.normalize();
        ensureInside(workspaceDir, normalizedSource);
        Path relative = workspaceDir.relativize(normalizedSource);
        Path target = scopedProjectDir.resolve(relative).normalize();
        ensureInside(scopedProjectDir, target);
        Files.createDirectories(target.getParent());
        Files.copy(normalizedSource, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private void copyCompanionFiles(Path workspaceDir, Path scopedProjectDir, Path source) throws IOException {
        for (String extension : List.of(".yml", ".yaml", ".csv")) {
            Path companion = resolveCompanionPath(source, extension);
            if (companion != null && Files.isRegularFile(companion)) {
                copyRelativeFile(workspaceDir, scopedProjectDir, companion);
            }
        }
    }

    private Path resolveCompanionPath(Path source, String extension) {
        if (source == null || !StringUtils.hasText(extension) || source.getFileName() == null) {
            return null;
        }
        String fileName = source.getFileName().toString();
        String stem = stripExtension(fileName);
        return source.resolveSibling(stem + extension);
    }

    private void copyRelevantSourceFiles(
        Path workspaceDir,
        Path scopedProjectDir,
        Set<SourceReference> requiredSources,
        List<Path> roots
    ) throws IOException {
        if (requiredSources == null || requiredSources.isEmpty()) {
            return;
        }
        Set<SourceReference> remainingSources = new LinkedHashSet<>(requiredSources);
        for (Path modelsDir : roots) {
            if (Files.notExists(modelsDir, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var walk = Files.walk(modelsDir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    String lower = file.toString().toLowerCase(Locale.ROOT);
                    if (!(lower.endsWith(".yml") || lower.endsWith(".yaml"))) {
                        continue;
                    }
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    Set<SourceReference> definitions = extractSourceDefinitions(content);
                    if (definitions.stream().noneMatch(remainingSources::contains)) {
                        continue;
                    }
                    copyRelativeFile(workspaceDir, scopedProjectDir, file);
                    remainingSources.removeAll(definitions);
                    if (remainingSources.isEmpty()) return;
                }
            }
        }
        if (!remainingSources.isEmpty()) {
            String missing = remainingSources
                .stream()
                .sorted(Comparator.comparing(SourceReference::sourceName).thenComparing(SourceReference::tableName))
                .map(source -> source.sourceName() + "." + source.tableName())
                .collect(java.util.stream.Collectors.joining(", "));
            throw new ScopedProjectException(
                "MATERIALIZATION_SOURCE_MISSING",
                "Candidate dbt source definitions are unavailable: " + missing
            );
        }
    }

    private Set<SourceReference> extractSourceDefinitions(String content) {
        if (!StringUtils.hasText(content) || !content.toLowerCase(Locale.ROOT).contains("sources:")) {
            return Set.of();
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(16);
        options.setCodePointLimit(256 * 1024);
        try {
            Object loaded = new Yaml(new SafeConstructor(options)).load(content);
            if (!(loaded instanceof Map<?, ?> root) || !(root.get("sources") instanceof List<?> sources)) {
                return Set.of();
            }
            Set<SourceReference> definitions = new LinkedHashSet<>();
            for (Object sourceValue : sources) {
                if (!(sourceValue instanceof Map<?, ?> source)) continue;
                Object rawSourceName = source.get("name");
                String sourceName = rawSourceName == null
                    ? null
                    : normalizeName(String.valueOf(rawSourceName));
                if (!StringUtils.hasText(sourceName) || !(source.get("tables") instanceof List<?> tables)) continue;
                for (Object tableValue : tables) {
                    Object rawName = tableValue instanceof Map<?, ?> table ? table.get("name") : tableValue;
                    String tableName = rawName == null ? null : normalizeName(String.valueOf(rawName));
                    if (StringUtils.hasText(tableName)) {
                        definitions.add(new SourceReference(sourceName, tableName));
                    }
                }
            }
            return Set.copyOf(definitions);
        } catch (RuntimeException failure) {
            throw new ScopedProjectException(
                "MATERIALIZATION_SOURCE_DEFINITION_INVALID",
                "Unable to parse a dbt source definition",
                failure
            );
        }
    }

    private void ensureInside(Path root, Path candidate) {
        if (root == null || candidate == null || !candidate.normalize().startsWith(root.normalize())) {
            throw new IllegalStateException("非法路径访问: " + candidate);
        }
    }

    private void cleanupScopedRuns(Path scopedRoot) {
        if (scopedRoot == null || !Files.isDirectory(scopedRoot)) {
            return;
        }
        try (var children = Files.list(scopedRoot)) {
            List<Path> directories = children.filter(Files::isDirectory).sorted(Comparator.comparing(this::lastModified).reversed()).toList();
            Instant cutoff = Instant.now().minus(MAX_SCOPED_AGE);
            for (int i = 0; i < directories.size(); i++) {
                Path directory = directories.get(i);
                if (Files.isRegularFile(directory.resolveSibling(directory.getFileName() + DEPLOYMENT_MARKER))) {
                    continue;
                }
                FileTime modified = lastModified(directory);
                boolean expired = modified.toInstant().isBefore(cutoff);
                boolean overflow = i >= MAX_SCOPED_DIRS;
                boolean active = Files.isRegularFile(directory.resolve(ACTIVE_MARKER));
                if (expired || (overflow && !active)) {
                    deleteRecursively(directory);
                }
            }
        } catch (IOException ex) {
            LOG.warn("[dbt-scoped] failed to cleanup scoped runs {}: {}", scopedRoot, ex.getMessage());
        }
    }

    private FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException ex) {
            return FileTime.from(Instant.EPOCH);
        }
    }

    private void deleteRecursively(Path directory) {
        try (var walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ex) {
            LOG.warn("[dbt-scoped] failed to delete {}: {}", directory, ex.getMessage());
        }
    }

    private String stripExtension(String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return fileName;
        }
        int index = fileName.lastIndexOf('.');
        return index < 0 ? fileName : fileName.substring(0, index);
    }

    private String normalizeName(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    public record CandidateArtifact(
        String path, String contentChecksum, String content, String nodeKind, String materialization,
        Map<String, Object> executionSettings
    ) {
        public CandidateArtifact {
            executionSettings = executionSettings == null ? Map.of() :
                Collections.unmodifiableMap(new LinkedHashMap<>(executionSettings));
        }
        public CandidateArtifact(String path, String contentChecksum, String content, String nodeKind, String materialization) {
            this(path, contentChecksum, content, nodeKind, materialization, Map.of());
        }
        public CandidateArtifact(String path, String contentChecksum, String content) {
            this(path, contentChecksum, content, null, null, Map.of());
        }
    }

    public record CandidateArtifactEntry(
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId,
        List<CandidateArtifact> artifacts,
        com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable reviewedTable
    ) {
        public CandidateArtifactEntry(UUID modelSpecId,int modelRevision,String modelChecksum,int implementationRevision,
                String implementationChecksum,String dbtUniqueId,List<CandidateArtifact> artifacts) {
            this(modelSpecId,modelRevision,modelChecksum,implementationRevision,implementationChecksum,dbtUniqueId,artifacts,null);
        }
        public CandidateArtifactEntry withReviewedTable(com.yuzhi.dts.platform.service.modeling.ReviewedDownstreamTable table) {
            return new CandidateArtifactEntry(modelSpecId,modelRevision,modelChecksum,implementationRevision,implementationChecksum,dbtUniqueId,artifacts,table);
        }
        public CandidateArtifactEntry {
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        }
    }

    public record ScopedCandidateProject(
        String projectDir,
        String selector,
        String bundleChecksum,
        List<CandidateArtifactEntry> entries
    ) {
        public ScopedCandidateProject {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    public static final class ScopedProjectException extends IllegalArgumentException {

        private final String code;

        public ScopedProjectException(String code, String message) {
            super(message);
            this.code = code;
        }

        public ScopedProjectException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private record CandidateOverlay(
        List<CandidateArtifactEntry> entries,
        List<String> selectors,
        Map<String, CandidateArtifact> artifactsByPath,
        Set<String> overlayNodes
    ) {}

    private record SourceReference(String sourceName, String tableName) {}

    private record BundleDigest(String checksum, long bytes) {}
}
