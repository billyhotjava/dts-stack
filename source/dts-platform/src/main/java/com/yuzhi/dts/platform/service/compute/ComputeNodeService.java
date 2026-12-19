package com.yuzhi.dts.platform.service.compute;

import com.yuzhi.dts.platform.domain.compute.DevDcuAllocation;
import com.yuzhi.dts.platform.domain.compute.DevNotebookProfile;
import com.yuzhi.dts.platform.domain.compute.DevNotebookSession;
import com.yuzhi.dts.platform.domain.compute.InfraComputeAccelerator;
import com.yuzhi.dts.platform.domain.compute.InfraComputeNode;
import com.yuzhi.dts.platform.domain.compute.InfraNotebookHubConfig;
import com.yuzhi.dts.platform.repository.compute.DevDcuAllocationRepository;
import com.yuzhi.dts.platform.repository.compute.DevNotebookProfileRepository;
import com.yuzhi.dts.platform.repository.compute.DevNotebookSessionRepository;
import com.yuzhi.dts.platform.repository.compute.InfraComputeAcceleratorRepository;
import com.yuzhi.dts.platform.repository.compute.InfraComputeNodeRepository;
import com.yuzhi.dts.platform.repository.compute.InfraNotebookHubConfigRepository;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.CachedNodeMetrics;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.NodeProbeResult;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.ProbedAccelerator;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AcceleratorMetricSnapshot;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AcceleratorView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeAdminView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodePublicView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeUpsertRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.MaintenanceToggleRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NodeAgentAuthView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubConfigUpdateRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubConfigView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookHubTestResult;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookProfileUpsertRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookProfileView;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ComputeNodeService {

    public static final String DEFAULT_HUB_CONFIG_KEY = "default";
    public static final Set<String> ACTIVE_SESSION_STATUSES = Set.of("STARTING", "RUNNING", "STOPPING", "PENDING_RELEASE");
    private static final Set<String> VALID_NODE_ROLES = Set.of("DCU_TRAINING", "CPU_ANALYSIS", "STORAGE");
    private static final Set<String> VALID_DATA_DOMAINS = Set.of("DESIGN", "TEST", "OPERATION", "SHARED");
    private static final Set<String> VALID_ARCHS = Set.of("x86_64", "arm64");
    private static final Set<String> VALID_CATEGORIES = Set.of("CPU_LITE", "DCU_SINGLE", "DCU_MULTI", "DCU_FULL");

    private final InfraComputeNodeRepository nodeRepository;
    private final InfraComputeAcceleratorRepository acceleratorRepository;
    private final DevNotebookProfileRepository profileRepository;
    private final DevNotebookSessionRepository sessionRepository;
    private final DevDcuAllocationRepository allocationRepository;
    private final InfraNotebookHubConfigRepository hubConfigRepository;
    private final InfraSecretService secretService;
    private final ComputeNodeProbeAdapter probeAdapter;
    private final NotebookHubClient hubClient;

    public ComputeNodeService(
        InfraComputeNodeRepository nodeRepository,
        InfraComputeAcceleratorRepository acceleratorRepository,
        DevNotebookProfileRepository profileRepository,
        DevNotebookSessionRepository sessionRepository,
        DevDcuAllocationRepository allocationRepository,
        InfraNotebookHubConfigRepository hubConfigRepository,
        InfraSecretService secretService,
        ComputeNodeProbeAdapter probeAdapter,
        NotebookHubClient hubClient
    ) {
        this.nodeRepository = nodeRepository;
        this.acceleratorRepository = acceleratorRepository;
        this.profileRepository = profileRepository;
        this.sessionRepository = sessionRepository;
        this.allocationRepository = allocationRepository;
        this.hubConfigRepository = hubConfigRepository;
        this.secretService = secretService;
        this.probeAdapter = probeAdapter;
        this.hubClient = hubClient;
    }

    @Transactional(readOnly = true)
    public List<ComputeNodeAdminView> listAdminNodes() {
        List<InfraComputeNode> nodes = nodeRepository.findAllByOrderByNodeRoleAscNodeCodeAsc();
        return toAdminViews(nodes);
    }

    @Transactional(readOnly = true)
    public ComputeNodeAdminView getAdminNode(UUID nodeId) {
        InfraComputeNode node = requireNode(nodeId);
        return toAdminViews(List.of(node)).get(0);
    }

    @Transactional(readOnly = true)
    public List<ComputeNodePublicView> listSchedulablePublicNodes() {
        List<ComputeNodeAdminView> adminViews = toAdminViews(nodeRepository.findAllByOrderByNodeRoleAscNodeCodeAsc());
        return adminViews
            .stream()
            .filter(ComputeNodeAdminView::schedulable)
            .map(v ->
                new ComputeNodePublicView(
                    v.id(),
                    v.nodeCode(),
                    v.displayName(),
                    v.nodeRole(),
                    v.dataDomain(),
                    v.arch(),
                    v.cpuModel(),
                    v.cpuCoresTotal(),
                    v.memoryTotalGb(),
                    StringUtils.hasText(v.expectedDcuModel())
                        ? v.expectedDcuModel()
                        : v.accelerators().stream().map(AcceleratorView::model).filter(StringUtils::hasText).findFirst().orElse(null),
                    v.healthStatus(),
                    v.schedulable(),
                    v.totalDcuCount(),
                    v.healthyDcuCount(),
                    v.allocatedDcuCount(),
                    v.freeDcuCount(),
                    v.activeSessionCount(),
                    v.metricsCollectedAt(),
                    v.metricsStale()
                )
            )
            .toList();
    }

    @Transactional
    public ComputeNodeAdminView createNode(ComputeNodeUpsertRequest request) {
        validateNodeUpsert(request, true);
        String code = request.nodeCode().trim();
        if (nodeRepository.findByNodeCodeIgnoreCase(code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "节点编码已存在: " + code);
        }
        InfraComputeNode node = new InfraComputeNode();
        node.setNodeCode(code);
        node.setAdminStatus("ACTIVE");
        node.setHealthStatus("UNKNOWN");
        node.setConsecutiveProbeFailures(0);
        applyNodeFields(node, request);
        node = nodeRepository.save(node);
        ensureInitialAccelerators(node);
        return toAdminViews(List.of(node)).get(0);
    }

    @Transactional
    public ComputeNodeAdminView updateNode(UUID nodeId, ComputeNodeUpsertRequest request) {
        InfraComputeNode node = requireNode(nodeId);
        if ("RETIRED".equalsIgnoreCase(node.getAdminStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已退役节点不可编辑");
        }
        validateNodeUpsert(request, false);
        if (StringUtils.hasText(request.nodeCode()) && !request.nodeCode().trim().equalsIgnoreCase(node.getNodeCode())) {
            String nextCode = request.nodeCode().trim();
            nodeRepository
                .findByNodeCodeIgnoreCase(nextCode)
                .filter(existing -> !existing.getId().equals(nodeId))
                .ifPresent(existing -> {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "节点编码已存在: " + nextCode);
                });
            node.setNodeCode(nextCode);
        }
        applyNodeFields(node, request);
        node = nodeRepository.save(node);
        ensureInitialAccelerators(node);
        return toAdminViews(List.of(node)).get(0);
    }

    @Transactional
    public ComputeNodeAdminView setMaintenance(UUID nodeId, MaintenanceToggleRequest request) {
        InfraComputeNode node = requireNode(nodeId);
        if ("RETIRED".equalsIgnoreCase(node.getAdminStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已退役节点不可逆，无法切换维护状态");
        }
        boolean maintenance = request != null && request.maintenance();
        node.setAdminStatus(maintenance ? "MAINTENANCE" : "ACTIVE");
        if (request != null && StringUtils.hasText(request.reason())) {
            node.setRemark(request.reason().trim());
        }
        node = nodeRepository.save(node);
        return toAdminViews(List.of(node)).get(0);
    }

    @Transactional
    public ComputeNodeAdminView retireNode(UUID nodeId) {
        InfraComputeNode node = requireNode(nodeId);
        if ("RETIRED".equalsIgnoreCase(node.getAdminStatus())) {
            return toAdminViews(List.of(node)).get(0);
        }
        if (allocationRepository.existsByNodeIdAndReleasedAtIsNull(nodeId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "节点仍存在未释放的 DCU 卡位分配，请先停止相关会话再退役");
        }
        List<DevNotebookSession> activeSessions = sessionRepository.findByNodeIdAndStatusIn(nodeId, ACTIVE_SESSION_STATUSES);
        if (!activeSessions.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "节点仍有运行中或待回收的会话，无法退役");
        }
        node.setAdminStatus("RETIRED");
        node = nodeRepository.save(node);
        return toAdminViews(List.of(node)).get(0);
    }

    @Transactional
    public ComputeNodeAdminView probeNode(UUID nodeId) {
        InfraComputeNode node = requireNode(nodeId);
        if ("STORAGE".equalsIgnoreCase(node.getNodeRole())) {
            node.setLastProbeAt(Instant.now());
            node.setHealthStatus("UNKNOWN");
            node.setLastProbeError("存储节点仅作资产档案登记，不执行计算探活");
            node = nodeRepository.save(node);
            return toAdminViews(List.of(node)).get(0);
        }
        if (!StringUtils.hasText(node.getAgentUrl())) {
            node.setLastProbeAt(Instant.now());
            node.setHealthStatus("UNKNOWN");
            node.setLastProbeError("未配置节点 Agent 地址，当前为手工档案模式（请填写 Agent 地址与 Token 后再探活）");
            node = nodeRepository.save(node);
            return toAdminViews(List.of(node)).get(0);
        }

        InfraNotebookHubConfig hubCfg = getOrDefaultHubConfigEntity();
        int failureThreshold = Math.max(1, hubCfg.getProbeFailureThreshold() != null ? hubCfg.getProbeFailureThreshold() : 3);
        String decryptedToken = decryptSecretSilent(node.getAgentTokenEnc());
        NodeProbeResult probe = probeAdapter.probeNode(node, decryptedToken);
        applyProbeResult(node, probe, failureThreshold, Instant.now());
        node = nodeRepository.save(node);
        return toAdminViews(List.of(node)).get(0);
    }

    /**
     * Applies probe output while strictly enforcing field ownership:
     * probe NEVER mutates {@code adminStatus}, NEVER silently overwrites expected accelerator archive counts,
     * and transitions ONLINE -> OFFLINE only after reaching the failure threshold.
     */
    void applyProbeResult(InfraComputeNode node, NodeProbeResult probe, int failureThreshold, Instant now) {
        node.setLastProbeAt(now);
        if (probe == null || !probe.reachable()) {
            int failures = (node.getConsecutiveProbeFailures() == null ? 0 : node.getConsecutiveProbeFailures()) + 1;
            node.setConsecutiveProbeFailures(failures);
            node.setLastProbeError(probe != null ? probe.errorMessage() : "节点探活失败");
            if (failures >= failureThreshold) {
                node.setHealthStatus("OFFLINE");
            } else if ("ONLINE".equalsIgnoreCase(node.getHealthStatus())) {
                node.setHealthStatus("DEGRADED");
            } else if (!StringUtils.hasText(node.getHealthStatus()) || "UNKNOWN".equalsIgnoreCase(node.getHealthStatus())) {
                node.setHealthStatus(failures >= failureThreshold ? "OFFLINE" : "DEGRADED");
            }
            return;
        }

        node.setConsecutiveProbeFailures(0);
        node.setLastProbeOkAt(now);
        node.setLastProbeError(null);

        if (StringUtils.hasText(probe.arch()) && VALID_ARCHS.contains(probe.arch().trim().toLowerCase(Locale.ROOT))) {
            node.setArch(probe.arch().trim().toLowerCase(Locale.ROOT));
        }
        if (StringUtils.hasText(probe.cpuModel())) {
            node.setCpuModel(probe.cpuModel());
        }
        if (probe.cpuSockets() != null && probe.cpuSockets() > 0) {
            node.setCpuSockets(probe.cpuSockets());
        }
        if (probe.cpuCoresTotal() != null && probe.cpuCoresTotal() > 0) {
            node.setCpuCoresTotal(probe.cpuCoresTotal());
        }
        if (probe.memoryTotalGb() != null && probe.memoryTotalGb() > 0) {
            node.setMemoryTotalGb(probe.memoryTotalGb());
        }
        if (StringUtils.hasText(probe.osVersion())) {
            node.setOsVersion(probe.osVersion());
        }
        if (StringUtils.hasText(probe.dockerVersion())) {
            node.setDockerVersion(probe.dockerVersion());
        }
        if (StringUtils.hasText(probe.driverVersion())) {
            node.setDriverVersion(probe.driverVersion());
        }
        if (StringUtils.hasText(probe.dtkVersion())) {
            node.setDtkVersion(probe.dtkVersion());
        }
        if (StringUtils.hasText(probe.localStorageDesc())) {
            node.setLocalStorageDesc(probe.localStorageDesc());
        }
        if (StringUtils.hasText(probe.networkDesc())) {
            node.setNetworkDesc(probe.networkDesc());
        }

        List<String> degradeReasons = new ArrayList<>();
        if (StringUtils.hasText(node.getSharedMountPath()) && !probe.sharedMountOk()) {
            degradeReasons.add("共享存储挂载路径不可用 (" + node.getSharedMountPath() + ")");
        }

        List<ProbedAccelerator> probedAccs = probe.accelerators() == null ? List.of() : probe.accelerators();
        if (!probedAccs.isEmpty()) {
            syncProbedAccelerators(node, probedAccs, now);
            int expectedCount = node.getExpectedDcuCount() != null ? node.getExpectedDcuCount() : 0;
            if (expectedCount > 0 && probedAccs.size() != expectedCount) {
                degradeReasons.add("探活卡数(" + probedAccs.size() + ")与档案登记卡数(" + expectedCount + ")不一致");
            }
            if (StringUtils.hasText(node.getExpectedDcuModel())) {
                boolean modelMismatch = probedAccs
                    .stream()
                    .anyMatch(a -> StringUtils.hasText(a.model()) && !node.getExpectedDcuModel().equalsIgnoreCase(a.model()));
                if (modelMismatch) {
                    degradeReasons.add("探活加速卡型号与档案登记型号不一致");
                }
            }
            boolean hasFault = probedAccs.stream().anyMatch(a -> "FAULT".equalsIgnoreCase(a.healthStatus()));
            if (hasFault) {
                degradeReasons.add("存在故障加速卡");
            }
        } else {
            List<InfraComputeAccelerator> existing = acceleratorRepository.findByNodeIdOrderByDeviceIndexAsc(node.getId());
            if (existing.stream().anyMatch(a -> "FAULT".equalsIgnoreCase(a.getHealthStatus()))) {
                degradeReasons.add("存在故障加速卡");
            }
        }

        if (degradeReasons.isEmpty()) {
            node.setHealthStatus("ONLINE");
        } else {
            node.setHealthStatus("DEGRADED");
            node.setLastProbeError(String.join("；", degradeReasons));
        }
    }

    @Scheduled(fixedDelayString = "${dts.platform.compute.metrics-poll-ms:30000}")
    public void scheduledMetricsScrape() {
        try {
            List<InfraComputeNode> nodes = nodeRepository.findAllByOrderByNodeRoleAscNodeCodeAsc();
            for (InfraComputeNode node : nodes) {
                if ("RETIRED".equalsIgnoreCase(node.getAdminStatus())) {
                    continue;
                }
                if (StringUtils.hasText(node.getAgentUrl())) {
                    probeAdapter.scrapeAgentMetrics(node.getId(), node.getAgentUrl(), decryptNodeAgentToken(node));
                } else if (StringUtils.hasText(node.getDcuExporterUrl())) {
                    probeAdapter.scrapeExporter(node.getId(), node.getDcuExporterUrl());
                }
            }
        } catch (Exception ignored) {
            // Keep scheduler resilient when DB or node agents are unavailable
        }
    }

    @Transactional(readOnly = true)
    public List<NotebookProfileView> listProfiles(boolean onlyEnabled) {
        List<DevNotebookProfile> list = onlyEnabled
            ? profileRepository.findByEnabledTrueOrderBySortOrderAscProfileCodeAsc()
            : profileRepository.findAllByOrderBySortOrderAscProfileCodeAsc();
        return list.stream().map(this::toProfileView).toList();
    }

    @Transactional
    public NotebookProfileView createProfile(NotebookProfileUpsertRequest request) {
        validateProfileUpsert(request, true);
        String code = request.profileCode().trim();
        if (profileRepository.findByProfileCodeIgnoreCase(code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "规格编码已存在: " + code);
        }
        DevNotebookProfile profile = new DevNotebookProfile();
        profile.setProfileCode(code);
        applyProfileFields(profile, request);
        return toProfileView(profileRepository.save(profile));
    }

    @Transactional
    public NotebookProfileView updateProfile(UUID profileId, NotebookProfileUpsertRequest request) {
        DevNotebookProfile profile = profileRepository
            .findById(profileId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "规格不存在"));
        validateProfileUpsert(request, false);
        applyProfileFields(profile, request);
        return toProfileView(profileRepository.save(profile));
    }

    @Transactional(readOnly = true)
    public NotebookHubConfigView getHubConfig() {
        return toHubConfigView(getOrDefaultHubConfigEntity());
    }

    @Transactional
    public NotebookHubConfigView updateHubConfig(NotebookHubConfigUpdateRequest request) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "配置参数不能为空");
        }
        InfraNotebookHubConfig entity = hubConfigRepository
            .findByConfigKey(DEFAULT_HUB_CONFIG_KEY)
            .orElseGet(() -> {
                InfraNotebookHubConfig created = new InfraNotebookHubConfig();
                created.setConfigKey(DEFAULT_HUB_CONFIG_KEY);
                return created;
            });
        if (request.enabled() != null) {
            entity.setEnabled(request.enabled());
        }
        if (request.hubInternalUrl() != null) {
            entity.setHubInternalUrl(trimToNull(request.hubInternalUrl()));
        }
        if (StringUtils.hasText(request.hubPublicBasePath())) {
            String path = request.hubPublicBasePath().trim();
            entity.setHubPublicBasePath(path.startsWith("/") ? path : "/" + path);
        }
        if (StringUtils.hasText(request.apiToken()) && !"******".equals(request.apiToken().trim())) {
            entity.setApiTokenEnc(encryptSecret(request.apiToken().trim()));
        }
        int start = request.portRangeStart() != null ? request.portRangeStart() : entity.getPortRangeStart();
        int end = request.portRangeEnd() != null ? request.portRangeEnd() : entity.getPortRangeEnd();
        if (start < 1024 || end > 65535 || start > end) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单用户服务器端口段必须在 1024～65535 之间且起始不大于结束");
        }
        entity.setPortRangeStart(start);
        entity.setPortRangeEnd(end);
        if (request.defaultIdleTimeoutMinutes() != null) {
            entity.setDefaultIdleTimeoutMinutes(Math.max(5, request.defaultIdleTimeoutMinutes()));
        }
        if (request.dcuIdleTimeoutMinutes() != null) {
            entity.setDcuIdleTimeoutMinutes(Math.max(5, request.dcuIdleTimeoutMinutes()));
        }
        if (request.probeIntervalSeconds() != null) {
            entity.setProbeIntervalSeconds(Math.max(5, request.probeIntervalSeconds()));
        }
        if (request.probeFailureThreshold() != null) {
            entity.setProbeFailureThreshold(Math.max(1, request.probeFailureThreshold()));
        }
        if (request.allowCrossDomainScheduling() != null) {
            entity.setAllowCrossDomainScheduling(request.allowCrossDomainScheduling());
        }
        entity = hubConfigRepository.save(entity);
        return toHubConfigView(entity);
    }

    @Transactional(readOnly = true)
    public NotebookHubTestResult testHubConnection(NotebookHubConfigUpdateRequest overrideRequest) {
        InfraNotebookHubConfig stored = getOrDefaultHubConfigEntity();
        String url = overrideRequest != null && StringUtils.hasText(overrideRequest.hubInternalUrl())
            ? overrideRequest.hubInternalUrl().trim()
            : stored.getHubInternalUrl();
        String token;
        if (overrideRequest != null && StringUtils.hasText(overrideRequest.apiToken()) && !"******".equals(overrideRequest.apiToken().trim())) {
            token = overrideRequest.apiToken().trim();
        } else {
            token = decryptSecretSafe(stored.getApiTokenEnc());
        }
        return hubClient.testConnection(url, token);
    }

    public InfraNotebookHubConfig getOrDefaultHubConfigEntity() {
        return hubConfigRepository
            .findByConfigKey(DEFAULT_HUB_CONFIG_KEY)
            .orElseGet(() -> {
                InfraNotebookHubConfig defaults = new InfraNotebookHubConfig();
                defaults.setConfigKey(DEFAULT_HUB_CONFIG_KEY);
                defaults.setHubInternalUrl("http://dts-jupyterhub:8000");
                defaults.setHubPublicBasePath("/jupyter");
                return defaults;
            });
    }

    public String decryptHubApiToken(InfraNotebookHubConfig config) {
        return config == null ? null : decryptSecretSafe(config.getApiTokenEnc());
    }

    public String decryptNodeTls(InfraComputeNode node) {
        return node == null ? null : decryptSecretSilent(node.getTlsCredentialsEnc());
    }

    public String decryptNodeAgentToken(InfraComputeNode node) {
        return node == null ? null : decryptSecretSilent(node.getAgentTokenEnc());
    }

    @Transactional(readOnly = true)
    public NodeAgentAuthView getNodeAgentAuth(String nodeCode) {
        if (!StringUtils.hasText(nodeCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点编码不能为空");
        }
        InfraComputeNode node = nodeRepository
            .findByNodeCodeIgnoreCase(nodeCode.trim())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "计算节点不存在: " + nodeCode));
        return new NodeAgentAuthView(node.getNodeCode(), node.getAgentUrl(), decryptNodeAgentToken(node));
    }

    public boolean isNodeSchedulable(InfraComputeNode node) {
        if (node == null) {
            return false;
        }
        if ("STORAGE".equalsIgnoreCase(node.getNodeRole())) {
            return false;
        }
        if (!"ACTIVE".equalsIgnoreCase(node.getAdminStatus())) {
            return false;
        }
        return "ONLINE".equalsIgnoreCase(node.getHealthStatus()) || "DEGRADED".equalsIgnoreCase(node.getHealthStatus());
    }

    private List<ComputeNodeAdminView> toAdminViews(List<InfraComputeNode> nodes) {
        if (nodes.isEmpty()) {
            return List.of();
        }
        List<UUID> nodeIds = nodes.stream().map(InfraComputeNode::getId).toList();
        Map<UUID, List<InfraComputeAccelerator>> accByNode = acceleratorRepository
            .findByNodeIdInOrderByNodeIdAscDeviceIndexAsc(nodeIds)
            .stream()
            .collect(Collectors.groupingBy(InfraComputeAccelerator::getNodeId));

        List<DevDcuAllocation> activeAllocations = allocationRepository.findByReleasedAtIsNull();
        Map<UUID, DevDcuAllocation> allocByAccId = new LinkedHashMap<>();
        Map<UUID, Long> allocCountByNode = new LinkedHashMap<>();
        for (DevDcuAllocation alloc : activeAllocations) {
            allocByAccId.put(alloc.getAcceleratorId(), alloc);
            allocCountByNode.merge(alloc.getNodeId(), 1L, Long::sum);
        }

        List<DevNotebookSession> activeSessions = sessionRepository.findByStatusIn(ACTIVE_SESSION_STATUSES);
        Map<UUID, DevNotebookSession> sessionById = activeSessions
            .stream()
            .collect(Collectors.toMap(DevNotebookSession::getId, s -> s, (a, b) -> a));
        Map<UUID, Long> sessionCountByNode = activeSessions
            .stream()
            .collect(Collectors.groupingBy(DevNotebookSession::getNodeId, Collectors.counting()));

        InfraNotebookHubConfig hubCfg = getOrDefaultHubConfigEntity();
        int staleThresholdSec = Math.max(10, (hubCfg.getProbeIntervalSeconds() != null ? hubCfg.getProbeIntervalSeconds() : 30) * 2);
        Instant now = Instant.now();

        List<ComputeNodeAdminView> views = new ArrayList<>(nodes.size());
        for (InfraComputeNode node : nodes) {
            CachedNodeMetrics cached = probeAdapter.getCachedMetrics(node.getId());
            Instant collectedAt = cached != null ? cached.collectedAt() : null;
            boolean stale = collectedAt == null || Duration.between(collectedAt, now).getSeconds() > staleThresholdSec;

            List<InfraComputeAccelerator> accEntities = accByNode.getOrDefault(node.getId(), List.of());
            List<AcceleratorView> accViews = new ArrayList<>(accEntities.size());
            int healthyCount = 0;
            for (InfraComputeAccelerator acc : accEntities) {
                if (Boolean.TRUE.equals(acc.getEnabled()) && "HEALTHY".equalsIgnoreCase(acc.getHealthStatus()) && hasDeviceMapping(acc)) {
                    healthyCount++;
                }
                DevDcuAllocation alloc = allocByAccId.get(acc.getId());
                DevNotebookSession sess = alloc != null ? sessionById.get(alloc.getSessionId()) : null;
                AcceleratorMetricSnapshot metric = cached != null ? cached.byDeviceIndex().get(acc.getDeviceIndex()) : null;
                accViews.add(
                    new AcceleratorView(
                        acc.getId(),
                        acc.getDeviceIndex(),
                        acc.getBusId(),
                        acc.getCardDevice(),
                        acc.getRenderDevice(),
                        acc.getTopologyGroup(),
                        acc.getModel(),
                        acc.getVramTotalMb(),
                        Boolean.TRUE.equals(acc.getEnabled()),
                        acc.getHealthStatus(),
                        alloc != null,
                        alloc != null ? alloc.getSessionId() : null,
                        sess != null ? sess.getUsername() : null,
                        metric != null ? metric.vramUsedMb() : null,
                        metric != null ? metric.utilizationPct() : null,
                        metric != null ? metric.temperatureC() : null,
                        metric != null ? metric.powerWatts() : null,
                        collectedAt,
                        stale
                    )
                );
            }
            int allocatedCount = allocCountByNode.getOrDefault(node.getId(), 0L).intValue();
            int freeCount = Math.max(0, healthyCount - allocatedCount);
            int activeSessCount = sessionCountByNode.getOrDefault(node.getId(), 0L).intValue();
            views.add(
                new ComputeNodeAdminView(
                    node.getId(),
                    node.getNodeCode(),
                    node.getDisplayName(),
                    node.getNodeRole(),
                    node.getDataDomain(),
                    node.getArch(),
                    node.getMgmtIp(),
                    node.getDataIp100g(),
                    node.getBmcAddress(),
                    node.getCpuModel(),
                    node.getCpuSockets(),
                    node.getCpuCoresTotal(),
                    node.getMemoryTotalGb(),
                    node.getExpectedDcuCount(),
                    node.getExpectedDcuModel(),
                    node.getLocalStorageDesc(),
                    node.getNetworkDesc(),
                    node.getOsVersion(),
                    node.getDriverVersion(),
                    node.getDtkVersion(),
                    node.getDockerVersion(),
                    node.getSharedMountPath(),
                    node.getDockerEndpoint(),
                    node.getDcuExporterUrl(),
                    StringUtils.hasText(node.getTlsCredentialsEnc()),
                    node.getAgentUrl(),
                    StringUtils.hasText(node.getAgentTokenEnc()),
                    node.getAdminStatus(),
                    node.getHealthStatus(),
                    isNodeSchedulable(node),
                    accEntities.size(),
                    healthyCount,
                    allocatedCount,
                    freeCount,
                    activeSessCount,
                    node.getConsecutiveProbeFailures() != null ? node.getConsecutiveProbeFailures() : 0,
                    node.getLastProbeAt(),
                    node.getLastProbeOkAt(),
                    node.getLastProbeError(),
                    collectedAt,
                    stale,
                    node.getRemark(),
                    accViews,
                    node.getCreatedDate(),
                    node.getLastModifiedDate()
                )
            );
        }
        return views;
    }

    static boolean hasDeviceMapping(InfraComputeAccelerator acc) {
        if (acc == null || acc.getCardDevice() == null) {
            return false;
        }
        boolean isDrm =
            acc.getCardDevice().matches("/dev/dri/card[0-9]+") &&
            acc.getRenderDevice() != null &&
            acc.getRenderDevice().matches("/dev/dri/renderD[0-9]+");
        boolean isNvidia = acc.getCardDevice().matches("/dev/nvidia[0-9]+");
        return isDrm || isNvidia;
    }

    private void syncProbedAccelerators(InfraComputeNode node, List<ProbedAccelerator> probedAccs, Instant now) {
        for (InfraComputeAccelerator previous : acceleratorRepository.findByNodeIdOrderByDeviceIndexAsc(node.getId())) {
            if (probedAccs.stream().noneMatch(card -> previous.getDeviceIndex().equals(card.deviceIndex()))) {
                previous.setHealthStatus("UNKNOWN");
                previous.setUpdatedAt(now);
                acceleratorRepository.save(previous);
            }
        }
        for (ProbedAccelerator probed : probedAccs) {
            InfraComputeAccelerator entity = acceleratorRepository
                .findByNodeIdAndDeviceIndex(node.getId(), probed.deviceIndex())
                .orElseGet(() -> {
                    InfraComputeAccelerator created = new InfraComputeAccelerator();
                    created.setNodeId(node.getId());
                    created.setDeviceIndex(probed.deviceIndex());
                    created.setEnabled(Boolean.TRUE);
                    return created;
                });
            if (StringUtils.hasText(probed.busId())) {
                entity.setBusId(probed.busId());
            }
            if (StringUtils.hasText(probed.cardDevice())) {
                entity.setCardDevice(probed.cardDevice());
            }
            if (StringUtils.hasText(probed.renderDevice())) {
                entity.setRenderDevice(probed.renderDevice());
            }
            if (StringUtils.hasText(probed.topologyGroup())) {
                entity.setTopologyGroup(probed.topologyGroup());
            }
            if (StringUtils.hasText(probed.model())) {
                entity.setModel(probed.model());
            }
            if (probed.vramTotalMb() != null && probed.vramTotalMb() > 0) {
                entity.setVramTotalMb(probed.vramTotalMb());
            }
            if (StringUtils.hasText(probed.healthStatus())) {
                entity.setHealthStatus(probed.healthStatus().trim().toUpperCase(Locale.ROOT));
            }
            entity.setUpdatedAt(now);
            acceleratorRepository.save(entity);
        }
    }

    private void ensureInitialAccelerators(InfraComputeNode node) {
        int expected = node.getExpectedDcuCount() != null ? node.getExpectedDcuCount() : 0;
        if (!"DCU_TRAINING".equalsIgnoreCase(node.getNodeRole()) || expected <= 0) {
            return;
        }
        List<InfraComputeAccelerator> existing = acceleratorRepository.findByNodeIdOrderByDeviceIndexAsc(node.getId());
        if (!existing.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        String model = StringUtils.hasText(node.getExpectedDcuModel()) ? node.getExpectedDcuModel().trim() : null;
        for (int i = 0; i < expected; i++) {
            InfraComputeAccelerator acc = new InfraComputeAccelerator();
            acc.setNodeId(node.getId());
            acc.setDeviceIndex(i);
            acc.setModel(model);
            acc.setEnabled(Boolean.TRUE);
            acc.setHealthStatus("UNKNOWN");
            acc.setUpdatedAt(now);
            acceleratorRepository.save(acc);
        }
    }

    private void applyNodeFields(InfraComputeNode node, ComputeNodeUpsertRequest req) {
        if (StringUtils.hasText(req.displayName())) {
            node.setDisplayName(req.displayName().trim());
        }
        if (StringUtils.hasText(req.nodeRole())) {
            String role = req.nodeRole().trim().toUpperCase(Locale.ROOT);
            if (!VALID_NODE_ROLES.contains(role)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的节点角色: " + req.nodeRole());
            }
            node.setNodeRole(role);
        }
        if (StringUtils.hasText(req.dataDomain())) {
            String domain = req.dataDomain().trim().toUpperCase(Locale.ROOT);
            if (!VALID_DATA_DOMAINS.contains(domain)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的数据域: " + req.dataDomain());
            }
            node.setDataDomain(domain);
        }
        if (StringUtils.hasText(req.arch())) {
            String arch = req.arch().trim().toLowerCase(Locale.ROOT);
            if (!VALID_ARCHS.contains(arch)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的架构: " + req.arch());
            }
            node.setArch(arch);
        }
        node.setMgmtIp(trimToNull(req.mgmtIp()));
        node.setDataIp100g(trimToNull(req.dataIp100g()));
        node.setBmcAddress(trimToNull(req.bmcAddress()));
        node.setCpuModel(trimToNull(req.cpuModel()));
        node.setCpuSockets(req.cpuSockets());
        node.setCpuCoresTotal(req.cpuCoresTotal());
        node.setMemoryTotalGb(req.memoryTotalGb());
        node.setExpectedDcuCount(req.expectedDcuCount() != null ? Math.max(0, req.expectedDcuCount()) : 0);
        node.setExpectedDcuModel(trimToNull(req.expectedDcuModel()));
        node.setLocalStorageDesc(trimToNull(req.localStorageDesc()));
        node.setNetworkDesc(trimToNull(req.networkDesc()));
        node.setOsVersion(trimToNull(req.osVersion()));
        node.setDriverVersion(trimToNull(req.driverVersion()));
        node.setDtkVersion(trimToNull(req.dtkVersion()));
        node.setDockerVersion(trimToNull(req.dockerVersion()));
        node.setSharedMountPath(trimToNull(req.sharedMountPath()));
        node.setDockerEndpoint(trimToNull(req.dockerEndpoint()));
        node.setDcuExporterUrl(trimToNull(req.dcuExporterUrl()));
        node.setAgentUrl(trimToNull(req.agentUrl()));
        node.setRemark(trimToNull(req.remark()));
        if (StringUtils.hasText(req.tlsCredentialsJson()) && !"******".equals(req.tlsCredentialsJson().trim())) {
            node.setTlsCredentialsEnc(encryptSecret(req.tlsCredentialsJson().trim()));
        }
        if (StringUtils.hasText(req.agentToken()) && !"******".equals(req.agentToken().trim())) {
            node.setAgentTokenEnc(encryptSecret(req.agentToken().trim()));
        }
    }

    private void validateNodeUpsert(ComputeNodeUpsertRequest req, boolean creating) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点参数不能为空");
        }
        if (creating && !StringUtils.hasText(req.nodeCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点编码不能为空");
        }
        if (StringUtils.hasText(req.nodeCode()) && !req.nodeCode().trim().matches("^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点编码仅允许字母、数字、点、短横线或下划线（2～64 位）");
        }
        if (StringUtils.hasText(req.agentUrl())) {
            String trimmed = req.agentUrl().trim();
            try {
                URI uri = URI.create(trimmed);
                if ((!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                    || !StringUtils.hasText(uri.getHost())) {
                    throw new IllegalArgumentException("invalid agent url");
                }
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点 Agent 地址须使用 http://主机:端口 或 https://主机:端口");
            }
        }
        if (!StringUtils.hasText(req.displayName())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点名称不能为空");
        }
    }

    private void validateProfileUpsert(NotebookProfileUpsertRequest req, boolean creating) {
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规格参数不能为空");
        }
        if (creating && !StringUtils.hasText(req.profileCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规格编码不能为空");
        }
        if (!StringUtils.hasText(req.displayName())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规格名称不能为空");
        }
        if (!StringUtils.hasText(req.imageRef())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "镜像地址不能为空");
        }
    }

    private void applyProfileFields(DevNotebookProfile profile, NotebookProfileUpsertRequest req) {
        profile.setDisplayName(req.displayName().trim());
        if (StringUtils.hasText(req.category())) {
            String cat = req.category().trim().toUpperCase(Locale.ROOT);
            if (!VALID_CATEGORIES.contains(cat)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的规格类别: " + req.category());
            }
            profile.setCategory(cat);
        }
        profile.setImageRef(req.imageRef().trim());
        if (req.cpuLimit() != null) {
            profile.setCpuLimit(Math.max(1, req.cpuLimit()));
        }
        if (req.memoryLimitGb() != null) {
            profile.setMemoryLimitGb(Math.max(1, req.memoryLimitGb()));
        }
        if (req.shmSizeGb() != null) {
            profile.setShmSizeGb(Math.max(1, req.shmSizeGb()));
        }
        if (req.dcuCount() != null) {
            int dcu = req.dcuCount();
            if (dcu < 0 || dcu > 8) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DCU 卡数必须在 0～8 之间");
            }
            profile.setDcuCount(dcu);
        }
        if (req.debugCapabilities() != null) {
            profile.setDebugCapabilities(req.debugCapabilities());
        }
        if (req.idleTimeoutMinutes() != null) {
            profile.setIdleTimeoutMinutes(Math.max(5, req.idleTimeoutMinutes()));
        }
        if (req.enabled() != null) {
            profile.setEnabled(req.enabled());
        }
        if (req.sortOrder() != null) {
            profile.setSortOrder(req.sortOrder());
        }
    }

    private NotebookProfileView toProfileView(DevNotebookProfile p) {
        return new NotebookProfileView(
            p.getId(),
            p.getProfileCode(),
            p.getDisplayName(),
            p.getCategory(),
            p.getImageRef(),
            p.getCpuLimit(),
            p.getMemoryLimitGb(),
            p.getShmSizeGb(),
            p.getDcuCount(),
            Boolean.TRUE.equals(p.getDebugCapabilities()),
            p.getIdleTimeoutMinutes(),
            Boolean.TRUE.equals(p.getEnabled()),
            p.getSortOrder()
        );
    }

    private NotebookHubConfigView toHubConfigView(InfraNotebookHubConfig c) {
        return new NotebookHubConfigView(
            Boolean.TRUE.equals(c.getEnabled()),
            c.getHubInternalUrl(),
            StringUtils.hasText(c.getHubPublicBasePath()) ? c.getHubPublicBasePath() : "/jupyter",
            StringUtils.hasText(c.getApiTokenEnc()),
            c.getPortRangeStart() != null ? c.getPortRangeStart() : 30000,
            c.getPortRangeEnd() != null ? c.getPortRangeEnd() : 30999,
            c.getDefaultIdleTimeoutMinutes() != null ? c.getDefaultIdleTimeoutMinutes() : 120,
            c.getDcuIdleTimeoutMinutes() != null ? c.getDcuIdleTimeoutMinutes() : 60,
            c.getProbeIntervalSeconds() != null ? c.getProbeIntervalSeconds() : 30,
            c.getProbeFailureThreshold() != null ? c.getProbeFailureThreshold() : 3,
            Boolean.TRUE.equals(c.getAllowCrossDomainScheduling()),
            c.getLastModifiedDate()
        );
    }

    private InfraComputeNode requireNode(UUID nodeId) {
        if (nodeId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点 ID 不能为空");
        }
        return nodeRepository.findById(nodeId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "计算节点不存在"));
    }

    private String encryptSecret(String raw) {
        if (!secretService.isEncryptionReady()) {
            throw new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "平台未配置 dts.platform.infra.encryption-key，拒绝明文保存节点凭据或 Hub Token"
            );
        }
        return secretService.encryptText(raw);
    }

    private String decryptSecretSafe(String enc) {
        if (!StringUtils.hasText(enc)) {
            return null;
        }
        return secretService.decryptText(enc);
    }

    private String decryptSecretSilent(String enc) {
        if (!StringUtils.hasText(enc)) {
            return null;
        }
        try {
            return secretService.decryptText(enc);
        } catch (Exception ex) {
            return null;
        }
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
