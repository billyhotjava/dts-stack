package com.yuzhi.dts.platform.service.compute;

import com.yuzhi.dts.common.audit.AuditStage;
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
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.RunningDockerContainer;
import com.yuzhi.dts.platform.service.compute.NotebookHubClient.HubServerStatus;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyResponse;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ArchiveNotebookRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookSessionView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.OrphanContainerView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ReconcileReport;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.StartSessionRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.SwitchNodeRequest;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptAssetResponse;
import com.yuzhi.dts.platform.service.development.dto.ScriptCreateRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptSaveVersionRequest;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class NotebookWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(NotebookWorkspaceService.class);
    private static final Set<String> LIVE_STATUSES = Set.of("STARTING", "RUNNING", "STOPPING", "PENDING_RELEASE");

    private final InfraComputeNodeRepository nodeRepository;
    private final InfraComputeAcceleratorRepository acceleratorRepository;
    private final DevNotebookProfileRepository profileRepository;
    private final DevNotebookSessionRepository sessionRepository;
    private final DevDcuAllocationRepository allocationRepository;
    private final ComputeNodeService computeNodeService;
    private final NotebookHubClient hubClient;
    private final ComputeNodeProbeAdapter probeAdapter;
    private final ScriptStudioService scriptStudioService;
    private final AuditService auditService;
    private final TransactionTemplate txTemplate;
    private final List<OrphanContainerView> latestOrphans = new CopyOnWriteArrayList<>();

    public NotebookWorkspaceService(
        InfraComputeNodeRepository nodeRepository,
        InfraComputeAcceleratorRepository acceleratorRepository,
        DevNotebookProfileRepository profileRepository,
        DevNotebookSessionRepository sessionRepository,
        DevDcuAllocationRepository allocationRepository,
        ComputeNodeService computeNodeService,
        NotebookHubClient hubClient,
        ComputeNodeProbeAdapter probeAdapter,
        ScriptStudioService scriptStudioService,
        AuditService auditService,
        PlatformTransactionManager txManager
    ) {
        this.nodeRepository = nodeRepository;
        this.acceleratorRepository = acceleratorRepository;
        this.profileRepository = profileRepository;
        this.sessionRepository = sessionRepository;
        this.allocationRepository = allocationRepository;
        this.computeNodeService = computeNodeService;
        this.hubClient = hubClient;
        this.probeAdapter = probeAdapter;
        this.scriptStudioService = scriptStudioService;
        this.auditService = auditService;
        this.txTemplate = new TransactionTemplate(txManager);
    }

    @Transactional(readOnly = true)
    public List<NotebookSessionView> listAllSessionsForAdmin() {
        return toSessionViews(sessionRepository.findTop50ByOrderByCreatedDateDesc());
    }

    public List<OrphanContainerView> listOrphanContainers() {
        return List.copyOf(latestOrphans);
    }

    public List<NotebookSessionView> listMySessions(String username) {
        requireUsername(username);
        List<DevNotebookSession> sessions = sessionRepository.findTop20ByUsernameOrderByCreatedDateDesc(username);
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        String apiToken = computeNodeService.decryptHubApiToken(hubCfg);
        for (DevNotebookSession session : sessions) {
            if ("STARTING".equals(session.getStatus()) || "RUNNING".equals(session.getStatus())) {
                syncSingleSessionWithHub(session, hubCfg, apiToken);
            }
        }
        return toSessionViews(sessionRepository.findTop20ByUsernameOrderByCreatedDateDesc(username));
    }

    public NotebookSessionView startSession(String username, StartSessionRequest request, Principal principal) {
        requireUsername(username);
        if (request == null) {
            throw new NotebookOperationException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "启动参数不能为空");
        }
        DevNotebookProfile profile = resolveEnabledProfile(request.profileId(), request.profileCode());
        String viewMode = normalizeViewMode(request.viewMode());
        UUID targetNodeId = request.nodeId() != null ? request.nodeId() : selectBestNodeId(profile, request.dataDomain());
        return startSessionOnNode(username, targetNodeId, profile, viewMode, null, principal);
    }

    public NotebookSessionView switchNode(UUID sourceSessionId, String username, SwitchNodeRequest request, Principal principal) {
        requireUsername(username);
        if (request == null || request.nodeId() == null) {
            throw new NotebookOperationException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请选择目标承载节点");
        }
        DevNotebookSession source = requireOwnedSession(sourceSessionId, username);
        if (!"RUNNING".equals(source.getStatus())) {
            throw new NotebookOperationException(HttpStatus.CONFLICT, "SESSION_NOT_ACTIVE", "仅运行中的工作台支持切换承载节点");
        }

        DevNotebookProfile targetProfile = (request.profileId() != null || StringUtils.hasText(request.profileCode()))
            ? resolveEnabledProfile(request.profileId(), request.profileCode())
            : profileRepository
                .findById(source.getProfileId())
                .filter(p -> Boolean.TRUE.equals(p.getEnabled()))
                .orElseThrow(() -> new NotebookOperationException(HttpStatus.BAD_REQUEST, "PROFILE_NOT_ALLOWED", "目标规格不可用"));
        String viewMode = StringUtils.hasText(request.viewMode()) ? normalizeViewMode(request.viewMode()) : source.getViewMode();

        return startSessionOnNode(username, request.nodeId(), targetProfile, viewMode, source.getId(), principal);
    }

    public NotebookSessionView stopMySession(UUID sessionId, String username, Principal principal) {
        requireUsername(username);
        DevNotebookSession session = requireOwnedSession(sessionId, username);
        return stopSessionInternal(session.getId(), "STOPPED", principal);
    }

    public NotebookSessionView forceStopSession(UUID sessionId, Principal principal) {
        DevNotebookSession session = sessionRepository
            .findById(sessionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工作台会话不存在"));
        return stopSessionInternal(session.getId(), "ADMIN", principal);
    }

    /**
     * Authoritative pre-start verification endpoint for {@code DtsNodeDockerSpawner}.
     * Ignores any resource/image/device claims from the caller and returns platform-committed truth only.
     */
    @Transactional(readOnly = true)
    public AllocationVerifyResponse verifyAllocation(AllocationVerifyRequest request) {
        if (request == null || request.sessionId() == null || !StringUtils.hasText(request.username())) {
            return deny("ALLOCATION_REJECTED", "缺少必要核验参数");
        }
        DevNotebookSession session = sessionRepository.findById(request.sessionId()).orElse(null);
        if (session == null) {
            return deny("ALLOCATION_REJECTED", "会话未在平台登记，拒绝启动");
        }
        if (!session.getUsername().equals(request.username())) {
            return deny("ALLOCATION_REJECTED", "会话归属用户不匹配");
        }
        if (!"STARTING".equals(session.getStatus())) {
            return deny("ALLOCATION_REJECTED", "会话状态不允许启动: " + session.getStatus());
        }
        InfraComputeNode node = nodeRepository.findById(session.getNodeId()).orElse(null);
        if (node == null || !computeNodeService.isNodeSchedulable(node)) {
            return deny("NODE_NOT_SCHEDULABLE", "目标节点当前不可调度（维护、离线或退役）");
        }
        if (!node.getNodeCode().equals(request.nodeCode())) {
            return deny("ALLOCATION_REJECTED", "请求节点与平台分配节点不一致");
        }
        DevNotebookProfile profile = profileRepository.findById(session.getProfileId()).orElse(null);
        if (profile == null || !Boolean.TRUE.equals(profile.getEnabled())) {
            return deny("PROFILE_NOT_ALLOWED", "规格未启用或不存在");
        }
        if (!profile.getProfileCode().equals(request.profileCode())) {
            return deny("ALLOCATION_REJECTED", "请求规格与平台分配规格不一致");
        }

        List<DevDcuAllocation> activeAllocs = allocationRepository.findBySessionIdAndReleasedAtIsNull(session.getId());
        int requiredDcu = profile.getDcuCount() != null ? profile.getDcuCount() : 0;
        if (activeAllocs.size() != requiredDcu) {
            return deny("ALLOCATION_REJECTED", "平台卡位分配数(" + activeAllocs.size() + ")与规格要求(" + requiredDcu + ")不符");
        }

        List<String> devices = new ArrayList<>();
        List<Integer> dcuIndices = new ArrayList<>();
        if (requiredDcu > 0) {
            List<UUID> accIds = activeAllocs.stream().map(DevDcuAllocation::getAcceleratorId).toList();
            Map<UUID, InfraComputeAccelerator> accMap = acceleratorRepository
                .findAllById(accIds)
                .stream()
                .collect(Collectors.toMap(InfraComputeAccelerator::getId, a -> a));
            if (accMap.size() != requiredDcu || activeAllocs.stream().anyMatch(a -> !node.getId().equals(a.getNodeId()))) {
                return deny("ALLOCATION_REJECTED", "会话卡位不完整或所属节点不一致");
            }
            List<InfraComputeAccelerator> sorted = activeAllocs
                .stream()
                .map(a -> accMap.get(a.getAcceleratorId()))
                .sorted(Comparator.comparingInt(InfraComputeAccelerator::getDeviceIndex))
                .toList();
            boolean hasDrm = sorted.stream().anyMatch(a -> a.getCardDevice() != null && a.getCardDevice().startsWith("/dev/dri/"));
            if (hasDrm) {
                devices.add("/dev/kfd");
            }
            for (InfraComputeAccelerator acc : sorted) {
                if (!Boolean.TRUE.equals(acc.getEnabled()) || !"HEALTHY".equalsIgnoreCase(acc.getHealthStatus())) {
                    return deny("ALLOCATION_REJECTED", "已分配加速卡 #" + acc.getDeviceIndex() + " 当前不可用");
                }
                if (!node.getId().equals(acc.getNodeId())
                    || !ComputeNodeService.hasDeviceMapping(acc)
                    || devices.contains(acc.getCardDevice())
                    || (acc.getRenderDevice() != null && acc.getRenderDevice().startsWith("/dev/dri/") && devices.contains(acc.getRenderDevice()))) {
                    return deny("ALLOCATION_REJECTED", "卡位设备路径或所属节点不匹配");
                }
                dcuIndices.add(acc.getDeviceIndex());
                devices.add(acc.getCardDevice());
                if (StringUtils.hasText(acc.getRenderDevice()) && !devices.contains(acc.getRenderDevice())) {
                    devices.add(acc.getRenderDevice());
                }
            }
        }

        Map<String, String> env = new LinkedHashMap<>();
        env.put("DTS_USERNAME", session.getUsername());
        env.put("DTS_SERVER_NAME", session.getServerName());
        env.put("DTS_SESSION_ID", session.getId().toString());
        env.put("DTS_NODE_CODE", node.getNodeCode());
        env.put("DTS_PROFILE_CODE", profile.getProfileCode());
        env.put("DTS_DATA_DOMAIN", node.getDataDomain());
        if (!dcuIndices.isEmpty()) {
            String joined = dcuIndices.stream().map(String::valueOf).collect(Collectors.joining(","));
            env.put("HIP_VISIBLE_DEVICES", joined);
            env.put("ROCR_VISIBLE_DEVICES", joined);
            env.put("CUDA_VISIBLE_DEVICES", joined);
        }

        return new AllocationVerifyResponse(
            true,
            null,
            "OK",
            node.getNodeCode(),
            node.getDockerEndpoint(),
            node.getAgentUrl(),
            computeNodeService.decryptNodeAgentToken(node),
            StringUtils.hasText(node.getDataIp100g()) ? node.getDataIp100g() : node.getMgmtIp(),
            session.getNodePort(),
            profile.getImageRef(),
            profile.getCpuLimit(),
            profile.getMemoryLimitGb(),
            profile.getShmSizeGb(),
            Boolean.TRUE.equals(profile.getDebugCapabilities()),
            List.copyOf(devices),
            List.copyOf(dcuIndices),
            StringUtils.hasText(node.getSharedMountPath()) ? node.getSharedMountPath() : "/mnt/dts-shared",
            Map.copyOf(env),
            profile.getIdleTimeoutMinutes()
        );
    }

    @Transactional
    public ScriptAssetResponse archiveNotebook(
        UUID sessionId,
        String username,
        ArchiveNotebookRequest request,
        String activeDeptHeader,
        Principal principal
    ) {
        requireUsername(username);
        if (request == null || !StringUtils.hasText(request.notebookPath())) {
            throw new NotebookOperationException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请提供需要归档的 .ipynb 路径");
        }
        DevNotebookSession session = requireOwnedSession(sessionId, username);
        if (!"RUNNING".equals(session.getStatus())) {
            throw new NotebookOperationException(HttpStatus.CONFLICT, "SESSION_NOT_RUNNING", "仅在工作台运行期间可归档已保存的 Notebook");
        }
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        String apiToken = computeNodeService.decryptHubApiToken(hubCfg);
        String notebookJson = hubClient.readNotebookContent(
            hubCfg.getHubInternalUrl(),
            apiToken,
            session.getUsername(),
            session.getServerName(),
            request.notebookPath()
        );
        InfraComputeNode node = nodeRepository.findById(session.getNodeId()).orElse(null);
        DevNotebookProfile profile = profileRepository.findById(session.getProfileId()).orElse(null);
        String summary = StringUtils.hasText(request.changeSummary())
            ? request.changeSummary().trim()
            : "工作台归档: path=" + request.notebookPath().trim()
                + (node != null ? ", node=" + node.getNodeCode() : "")
                + (profile != null ? ", image=" + profile.getImageRef() : "");

        if (request.existingScriptId() != null) {
            scriptStudioService.saveVersion(
                request.existingScriptId(),
                new ScriptSaveVersionRequest(notebookJson, summary, "READY"),
                activeDeptHeader,
                principal
            );
            return scriptStudioService
                .listScripts(activeDeptHeader)
                .stream()
                .filter(s -> s.id().equals(request.existingScriptId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "归档目标脚本不存在"));
        }

        String defaultName = request.notebookPath().trim();
        int slash = defaultName.lastIndexOf('/');
        if (slash >= 0) {
            defaultName = defaultName.substring(slash + 1);
        }
        String scriptName = StringUtils.hasText(request.scriptName()) ? request.scriptName().trim() : defaultName;
        String description = StringUtils.hasText(request.description()) ? request.description().trim() : summary;
        return scriptStudioService.createScript(
            new ScriptCreateRequest(scriptName, description, "NOTEBOOK", notebookJson, null),
            activeDeptHeader,
            principal
        );
    }

    @Scheduled(fixedDelayString = "${dts.platform.compute.reconcile-interval-ms:60000}")
    public void scheduledReconcile() {
        try {
            reconcileAllocationsAndSessions();
        } catch (Exception ex) {
            log.warn("Scheduled notebook reconciliation failed", ex);
        }
    }

    public ReconcileReport reconcileAllocationsAndSessions() {
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        String apiToken = computeNodeService.decryptHubApiToken(hubCfg);
        List<DevNotebookSession> activeSessions = sessionRepository.findByStatusIn(LIVE_STATUSES);
        for (DevNotebookSession session : activeSessions) {
            syncSingleSessionWithHub(session, hubCfg, apiToken);
        }
        List<DevNotebookSession> remaining = sessionRepository.findByStatusIn(LIVE_STATUSES).stream()
            .filter(s -> LIVE_STATUSES.contains(s.getStatus())).toList();
        Set<String> activeSessionIds = remaining.stream().map(s -> s.getId().toString()).collect(Collectors.toSet());
        int released = (int) activeSessions.stream().filter(s -> !activeSessionIds.contains(s.getId().toString())).count();
        int pendingRelease = (int) remaining.stream().filter(s -> "PENDING_RELEASE".equals(s.getStatus())).count();

        List<OrphanContainerView> orphans = new ArrayList<>();
        for (InfraComputeNode node : nodeRepository.findAllByOrderByNodeRoleAscNodeCodeAsc()) {
            if (!StringUtils.hasText(node.getAgentUrl()) || "RETIRED".equalsIgnoreCase(node.getAdminStatus())) {
                continue;
            }
            String agentToken = computeNodeService.decryptNodeAgentToken(node);
            Optional<List<RunningDockerContainer>> containers = probeAdapter.listManagedContainers(node, agentToken);
            if (containers.isEmpty()) {
                log.warn("节点 Agent 对账未取得节点 {} 的容器清单", node.getNodeCode());
                orphans.addAll(latestOrphans.stream().filter(o -> o.nodeId().equals(node.getId())).toList());
                continue;
            }
            for (RunningDockerContainer c : containers.orElseThrow()) {
                if (!StringUtils.hasText(c.sessionIdLabel()) || !activeSessionIds.contains(c.sessionIdLabel())) {
                    orphans.add(
                        new OrphanContainerView(node.getId(), node.getNodeCode(), c.containerId(), c.name(), c.sessionIdLabel(), c.usernameLabel())
                    );
                }
            }
        }
        latestOrphans.clear();
        latestOrphans.addAll(orphans);
        return new ReconcileReport(activeSessions.size(), released, pendingRelease, orphans);
    }

    private NotebookSessionView startSessionOnNode(
        String username,
        UUID nodeId,
        DevNotebookProfile profile,
        String viewMode,
        UUID switchFromSessionId,
        Principal principal
    ) {
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        String apiToken = computeNodeService.decryptHubApiToken(hubCfg);
        if (!StringUtils.hasText(hubCfg.getHubInternalUrl()) || !StringUtils.hasText(apiToken)) {
            throw new NotebookOperationException(HttpStatus.CONFLICT, "HUB_NOT_CONFIGURED", "请先在管理端配置工作台地址和访问令牌");
        }
        DevNotebookSession reserved = allocateSessionWithRetry(username, nodeId, profile, viewMode, switchFromSessionId);
        InfraComputeNode node = nodeRepository.findById(reserved.getNodeId()).orElseThrow();
        boolean ready;
        try {
            ready = hubClient.startNamedServer(
                hubCfg.getHubInternalUrl(), apiToken, reserved.getUsername(), reserved.getServerName(),
                reserved.getId(), node.getNodeCode(), profile.getProfileCode()
            );
        } catch (IllegalArgumentException | IllegalStateException ex) {
            // A timed-out POST may still create a container. Keep its reservation until reconciliation.
            String errorCode = classifyStartError(ex.getMessage());
            markPendingRelease(reserved, errorCode, ex.getMessage());
            NotebookOperationException failure = new NotebookOperationException(
                HttpStatus.BAD_GATEWAY, errorCode, "启动工作台失败: " + ex.getMessage());
            failure.initCause(ex);
            throw failure;
        }
        if (ready) {
            promoteSession(reserved, principal);
        }
        audit(
            "START", reserved.getId().toString(), "提交工作台启动请求", principal,
            Map.of("nodeCode", node.getNodeCode(), "profileCode", profile.getProfileCode(), "dcuCount", profile.getDcuCount())
        );
        return toSessionViews(List.of(sessionRepository.findById(reserved.getId()).orElseThrow())).get(0);
    }

    private void promoteSession(DevNotebookSession candidate, Principal principal) {
        UUID sourceId = txTemplate.execute(status -> {
            DevNotebookSession session = sessionRepository.findLockedById(candidate.getId()).orElseThrow();
            if (!"STARTING".equals(session.getStatus())) {
                return null;
            }
            session.setStatus("RUNNING");
            session.setStartedAt(Instant.now());
            session.setLastActivityAt(Instant.now());
            sessionRepository.save(session);
            if (session.getSwitchFromSessionId() != null) {
                DevNotebookSession source = sessionRepository.findLockedById(session.getSwitchFromSessionId()).orElseThrow();
                if ("RUNNING".equals(source.getStatus())) {
                    source.setStatus("PENDING_RELEASE");
                    sessionRepository.save(source);
                    return source.getId();
                }
            }
            return null;
        });
        if (sourceId != null) {
            stopSessionInternal(sourceId, "SWITCHED", principal);
        }
    }

    private DevNotebookSession allocateSessionWithRetry(
        String username,
        UUID nodeId,
        DevNotebookProfile profile,
        String viewMode,
        UUID switchFromSessionId
    ) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return txTemplate.execute(status -> allocateSessionInTx(username, nodeId, profile, viewMode, switchFromSessionId));
            } catch (DataIntegrityViolationException conflict) {
                if (attempt == 1) {
                    throw new NotebookOperationException(
                        HttpStatus.CONFLICT,
                        "ALLOCATION_CONFLICT",
                        "并发申请同一张加速卡发生冲突，请稍后重试"
                    );
                }
            }
        }
        throw new NotebookOperationException(HttpStatus.CONFLICT, "ALLOCATION_CONFLICT", "卡位分配冲突");
    }

    protected DevNotebookSession allocateSessionInTx(
        String username,
        UUID nodeId,
        DevNotebookProfile profile,
        String viewMode,
        UUID switchFromSessionId
    ) {
        if (switchFromSessionId != null) {
            DevNotebookSession source = sessionRepository.findLockedById(switchFromSessionId).orElseThrow();
            if (!"RUNNING".equals(source.getStatus()) || !username.equals(source.getUsername())) {
                throw new NotebookOperationException(HttpStatus.CONFLICT, "SESSION_NOT_ACTIVE", "原会话状态已变更，请刷新后重试");
            }
            if (sessionRepository.findFirstBySwitchFromSessionIdAndStatusIn(switchFromSessionId, LIVE_STATUSES).isPresent()) {
                throw new NotebookOperationException(HttpStatus.CONFLICT, "SWITCH_IN_PROGRESS", "当前会话正在切换节点，请等待完成");
            }
        }
        InfraComputeNode node = nodeRepository
            .findByIdForUpdate(nodeId)
            .orElseThrow(() -> new NotebookOperationException(HttpStatus.NOT_FOUND, "NODE_NOT_FOUND", "计算节点不存在"));
        if (!computeNodeService.isNodeSchedulable(node)) {
            throw new NotebookOperationException(
                HttpStatus.CONFLICT,
                "NODE_NOT_SCHEDULABLE",
                "节点 " + node.getDisplayName() + " 当前不可调度（" + node.getAdminStatus() + "/" + node.getHealthStatus() + "）"
            );
        }

        int requiredDcu = profile.getDcuCount() != null ? profile.getDcuCount() : 0;
        List<InfraComputeAccelerator> selectedCards = List.of();
        if (requiredDcu > 0) {
            selectedCards = selectAccelerators(node.getId(), requiredDcu);
            if (selectedCards.size() < requiredDcu) {
                throw new NotebookOperationException(
                    HttpStatus.CONFLICT,
                    "INSUFFICIENT_DCU",
                    "节点 " + node.getDisplayName() + " 空闲加速卡不足（需要 " + requiredDcu + " 张，可用 " + selectedCards.size() + " 张）"
                );
            }
        }

        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        Integer nodePort = allocatePort(node.getId(), hubCfg.getPortRangeStart(), hubCfg.getPortRangeEnd());
        String serverName = "dts-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String basePath = StringUtils.hasText(hubCfg.getHubPublicBasePath()) ? hubCfg.getHubPublicBasePath().trim() : "/jupyter";
        if (basePath.endsWith("/")) {
            basePath = basePath.substring(0, basePath.length() - 1);
        }
        String hubUrl = basePath + "/user/" + username + "/" + serverName;

        DevNotebookSession session = new DevNotebookSession();
        session.setUsername(username);
        session.setServerName(serverName);
        session.setNodeId(node.getId());
        session.setProfileId(profile.getId());
        session.setViewMode(viewMode);
        session.setNodePort(nodePort);
        session.setSwitchFromSessionId(switchFromSessionId);
        session.setStatus("STARTING");
        session.setHubUrl(hubUrl);
        session.setLastActivityAt(Instant.now());
        session = sessionRepository.saveAndFlush(session);

        Instant now = Instant.now();
        for (InfraComputeAccelerator card : selectedCards) {
            DevDcuAllocation alloc = new DevDcuAllocation();
            alloc.setSessionId(session.getId());
            alloc.setNodeId(node.getId());
            alloc.setAcceleratorId(card.getId());
            alloc.setAllocatedAt(now);
            allocationRepository.saveAndFlush(alloc);
        }
        return session;
    }

    private List<InfraComputeAccelerator> selectAccelerators(UUID nodeId, int required) {
        List<InfraComputeAccelerator> all = acceleratorRepository.findByNodeIdOrderByDeviceIndexAsc(nodeId);
        Set<UUID> busyIds = allocationRepository
            .findByNodeIdAndReleasedAtIsNull(nodeId)
            .stream()
            .map(DevDcuAllocation::getAcceleratorId)
            .collect(Collectors.toSet());
        List<InfraComputeAccelerator> free = all
            .stream()
            .filter(a -> Boolean.TRUE.equals(a.getEnabled()))
            .filter(a -> "HEALTHY".equalsIgnoreCase(a.getHealthStatus()))
            .filter(ComputeNodeService::hasDeviceMapping)
            .filter(a -> !busyIds.contains(a.getId()))
            .toList();
        if (free.size() < required) {
            return free;
        }
        // Prefer same topology group when requesting multiple cards
        if (required > 1) {
            Map<String, List<InfraComputeAccelerator>> byTopo = free
                .stream()
                .filter(a -> StringUtils.hasText(a.getTopologyGroup()))
                .collect(Collectors.groupingBy(InfraComputeAccelerator::getTopologyGroup, LinkedHashMap::new, Collectors.toList()));
            for (List<InfraComputeAccelerator> group : byTopo.values()) {
                if (group.size() >= required) {
                    return group.subList(0, required);
                }
            }
        }
        return free.subList(0, required);
    }

    private Integer allocatePort(UUID nodeId, Integer startObj, Integer endObj) {
        int start = startObj != null ? startObj : 30000;
        int end = endObj != null ? endObj : 30999;
        for (int port = start; port <= end; port++) {
            if (!sessionRepository.existsByNodeIdAndNodePortAndStatusIn(nodeId, port, LIVE_STATUSES)) {
                return port;
            }
        }
        throw new NotebookOperationException(HttpStatus.CONFLICT, "PORT_EXHAUSTED", "节点可用单用户端口段已耗尽");
    }

    private UUID selectBestNodeId(DevNotebookProfile profile, String preferredDomain) {
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        boolean allowCrossDomain = Boolean.TRUE.equals(hubCfg.getAllowCrossDomainScheduling());
        int requiredDcu = profile.getDcuCount() != null ? profile.getDcuCount() : 0;

        var candidates = computeNodeService
            .listSchedulablePublicNodes()
            .stream()
            .filter(n -> {
                if (requiredDcu > 0) {
                    return n.freeDcuCount() >= requiredDcu;
                }
                return true;
            })
            .filter(n -> {
                if (!StringUtils.hasText(preferredDomain) || allowCrossDomain) {
                    return true;
                }
                return preferredDomain.equalsIgnoreCase(n.dataDomain()) || "SHARED".equalsIgnoreCase(n.dataDomain());
            })
            .sorted(
                Comparator.comparingInt((com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodePublicView n) -> {
                    // For CPU-only specs, prefer dedicated CPU_ANALYSIS nodes first; otherwise pick node with most free cards
                    if (requiredDcu == 0 && "CPU_ANALYSIS".equalsIgnoreCase(n.nodeRole())) {
                        return 0;
                    }
                    return 1;
                })
                    .thenComparing(
                        Comparator.comparingInt(
                            com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodePublicView::freeDcuCount
                        ).reversed()
                    )
                    .thenComparingInt(com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodePublicView::activeSessionCount)
            )
            .toList();
        if (candidates.isEmpty()) {
            throw new NotebookOperationException(
                HttpStatus.CONFLICT,
                requiredDcu > 0 ? "INSUFFICIENT_DCU" : "NODE_NOT_SCHEDULABLE",
                requiredDcu > 0 ? "当前没有满足 " + requiredDcu + " 张空闲加速卡的可调度节点" : "当前没有可用的计算节点"
            );
        }
        return candidates.get(0).id();
    }

    private NotebookSessionView stopSessionInternal(UUID sessionId, String releaseReason, Principal principal) {
        DevNotebookSession session = sessionRepository
            .findById(sessionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工作台会话不存在"));
        if (!LIVE_STATUSES.contains(session.getStatus())) {
            return toSessionViews(List.of(session)).get(0);
        }
        InfraNotebookHubConfig hubCfg = computeNodeService.getOrDefaultHubConfigEntity();
        String apiToken = computeNodeService.decryptHubApiToken(hubCfg);
        boolean stopped;
        try {
            stopped = hubClient.stopNamedServer(hubCfg.getHubInternalUrl(), apiToken, session.getUsername(), session.getServerName());
        } catch (IllegalStateException | IllegalArgumentException ex) {
            markPendingRelease(session, "RELEASE_FAILED", "释放失败，待对账回收: " + ex.getMessage());
            return toSessionViews(List.of(sessionRepository.findById(sessionId).orElseThrow())).get(0);
        }
        if (stopped) {
            finishSession(session, releaseReason);
        } else {
            markPendingRelease(session, "STOP_PENDING", "等待工作台停止并确认资源释放");
        }
        audit("STOP", sessionId.toString(), "提交工作台停止请求", principal, Map.of("reason", releaseReason));
        return toSessionViews(List.of(sessionRepository.findById(sessionId).orElseThrow())).get(0);
    }

    private void markPendingRelease(DevNotebookSession session, String errorCode, String message) {
        txTemplate.executeWithoutResult(status -> {
            DevNotebookSession current = sessionRepository.findLockedById(session.getId()).orElseThrow();
            if (LIVE_STATUSES.contains(current.getStatus())) {
                current.setStatus("PENDING_RELEASE");
                current.setErrorCode(errorCode);
                current.setErrorMessage(message);
                sessionRepository.save(current);
            }
        });
    }

    private void finishSession(DevNotebookSession session, String reason) {
        txTemplate.executeWithoutResult(status -> {
            DevNotebookSession current = sessionRepository.findLockedById(session.getId()).orElseThrow();
            if (!LIVE_STATUSES.contains(current.getStatus())) {
                return;
            }
            releaseSessionAllocations(current.getId(), reason);
            boolean failed = "FAILED".equals(reason);
            current.setStatus(failed ? "FAILED" : "STOPPED");
            current.setStoppedAt(Instant.now());
            current.setErrorCode(failed ? "HUB_START_FAILED" : null);
            current.setErrorMessage(failed ? "工作台未能启动，目标节点资源已释放" : null);
            sessionRepository.save(current);
        });
    }

    private void releaseSessionAllocations(UUID sessionId, String reason) {
        Instant now = Instant.now();
        List<DevDcuAllocation> active = allocationRepository.findBySessionIdAndReleasedAtIsNull(sessionId);
        for (DevDcuAllocation alloc : active) {
            alloc.setReleasedAt(now);
            alloc.setReleaseReason(reason);
            allocationRepository.save(alloc);
        }
    }

    private void syncSingleSessionWithHub(DevNotebookSession session, InfraNotebookHubConfig hubCfg, String apiToken) {
        Optional<HubServerStatus> statusOpt = hubClient.getNamedServerStatus(
            hubCfg.getHubInternalUrl(),
            apiToken,
            session.getUsername(),
            session.getServerName()
        );
        if (statusOpt.isEmpty()) {
            return;
        }
        HubServerStatus st = statusOpt.orElseThrow();
        boolean starting = "STARTING".equals(session.getStatus());
        boolean releasing = "PENDING_RELEASE".equals(session.getStatus()) || "STOPPING".equals(session.getStatus());
        if (!st.exists()) {
            // A read may race the reservation commit and the asynchronous server POST.
            if (starting && session.getLastActivityAt() != null && session.getLastActivityAt().isAfter(Instant.now().minusSeconds(300))) {
                return;
            }
            InfraComputeNode node = nodeRepository.findById(session.getNodeId()).orElseThrow();
            Optional<List<RunningDockerContainer>> running = probeAdapter.listManagedContainers(
                node,
                computeNodeService.decryptNodeAgentToken(node)
            );
            if (running.isEmpty() || running.orElseThrow().stream().anyMatch(c -> session.getId().toString().equals(c.sessionIdLabel()))) {
                markPendingRelease(session, "DOCKER_UNCONFIRMED", "尚未确认节点容器已停止，继续保留卡位");
                return;
            }
            finishSession(session, starting ? "FAILED" : (releasing ? "RECONCILED" : "CULLED"));
        } else if (releasing && !"stop".equals(st.pending())) {
            stopSessionInternal(session.getId(), "RECONCILED", null);
        } else if (st.ready() && st.pending() == null && starting) {
            promoteSession(session, null);
        }
    }

    private List<NotebookSessionView> toSessionViews(List<DevNotebookSession> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        Map<UUID, InfraComputeNode> nodes = nodeRepository
            .findAllById(sessions.stream().map(DevNotebookSession::getNodeId).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(InfraComputeNode::getId, n -> n));
        Map<UUID, DevNotebookProfile> profiles = profileRepository
            .findAllById(sessions.stream().map(DevNotebookSession::getProfileId).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(DevNotebookProfile::getId, p -> p));

        List<NotebookSessionView> result = new ArrayList<>(sessions.size());
        for (DevNotebookSession s : sessions) {
            InfraComputeNode node = nodes.get(s.getNodeId());
            DevNotebookProfile profile = profiles.get(s.getProfileId());
            List<DevDcuAllocation> allocs = allocationRepository.findBySessionId(s.getId());
            List<UUID> accIds = allocs.stream().map(DevDcuAllocation::getAcceleratorId).toList();
            List<Integer> dcuIndices = accIds.isEmpty()
                ? List.of()
                : acceleratorRepository
                    .findAllById(accIds)
                    .stream()
                    .map(InfraComputeAccelerator::getDeviceIndex)
                    .sorted()
                    .toList();
            String baseHubUrl = StringUtils.hasText(s.getHubUrl()) ? s.getHubUrl() : "";
            String labUrl = StringUtils.hasText(baseHubUrl) ? baseHubUrl + "/lab" : null;
            String nbUrl = StringUtils.hasText(baseHubUrl) ? baseHubUrl + "/tree" : null;
            result.add(
                new NotebookSessionView(
                    s.getId(),
                    s.getUsername(),
                    s.getServerName(),
                    s.getNodeId(),
                    node != null ? node.getNodeCode() : null,
                    node != null ? node.getDisplayName() : null,
                    s.getProfileId(),
                    profile != null ? profile.getProfileCode() : null,
                    profile != null ? profile.getDisplayName() : null,
                    profile != null && profile.getDcuCount() != null ? profile.getDcuCount() : dcuIndices.size(),
                    dcuIndices,
                    s.getViewMode(),
                    s.getStatus(),
                    baseHubUrl,
                    labUrl,
                    nbUrl,
                    s.getContainerId(),
                    s.getNodePort(),
                    s.getSwitchFromSessionId(),
                    profile != null ? profile.getIdleTimeoutMinutes() : null,
                    s.getStartedAt(),
                    s.getLastActivityAt(),
                    s.getStoppedAt(),
                    s.getErrorCode(),
                    s.getErrorMessage()
                )
            );
        }
        return result;
    }

    private DevNotebookProfile resolveEnabledProfile(UUID profileId, String profileCode) {
        Optional<DevNotebookProfile> opt = profileId != null
            ? profileRepository.findById(profileId)
            : (StringUtils.hasText(profileCode) ? profileRepository.findByProfileCodeIgnoreCase(profileCode.trim()) : Optional.empty());
        DevNotebookProfile profile = opt.orElseThrow(() ->
            new NotebookOperationException(HttpStatus.BAD_REQUEST, "PROFILE_NOT_ALLOWED", "所选算力规格不存在")
        );
        if (!Boolean.TRUE.equals(profile.getEnabled())) {
            throw new NotebookOperationException(HttpStatus.FORBIDDEN, "PROFILE_NOT_ALLOWED", "所选算力规格未启用");
        }
        return profile;
    }

    private DevNotebookSession requireOwnedSession(UUID sessionId, String username) {
        DevNotebookSession session = sessionRepository
            .findById(sessionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工作台会话不存在"));
        if (!session.getUsername().equals(username)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作其他用户的工作台会话");
        }
        return session;
    }

    private String normalizeViewMode(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "LAB";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("LAB".equals(upper) || "NOTEBOOK".equals(upper)) {
            return upper;
        }
        return "LAB";
    }

    private void requireUsername(String username) {
        if (!StringUtils.hasText(username) || !username.matches("[\\p{L}\\p{N}_@-][\\p{L}\\p{N}_@.-]*")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未获取到当前登录用户身份");
        }
    }

    private AllocationVerifyResponse deny(String code, String message) {
        return new AllocationVerifyResponse(false, code, message, null, null, null, null, null, null, null, 0, 0, 0, false, List.of(), List.of(), null, Map.of(), 0);
    }

    private String classifyStartError(String message) {
        if (!StringUtils.hasText(message)) {
            return "HUB_START_FAILED";
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("timeout") || lower.contains("timed out")) {
            return "HUB_START_TIMEOUT";
        }
        if (lower.contains("image_missing") || lower.contains("no such image")) {
            return "IMAGE_MISSING";
        }
        if (lower.contains("unreachable") || lower.contains("connection refused")) {
            return "NODE_UNREACHABLE";
        }
        return "HUB_START_FAILED";
    }

    private void audit(String action, String subject, String summary, Principal principal, Map<String, Object> extras) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", summary);
        payload.put("operator", principal != null && StringUtils.hasText(principal.getName()) ? principal.getName() : "system");
        if (extras != null) {
            payload.putAll(extras);
        }
        auditService.auditAction("DEV_NOTEBOOK_" + action, AuditStage.SUCCESS, subject, payload);
    }

    public static class NotebookOperationException extends RuntimeException {
        private final HttpStatus status;
        private final String errorCode;

        public NotebookOperationException(HttpStatus status, String errorCode, String message) {
            super(message);
            this.status = status;
            this.errorCode = errorCode;
        }

        public HttpStatus getStatus() {
            return status;
        }

        public String getErrorCode() {
            return errorCode;
        }
    }
}
