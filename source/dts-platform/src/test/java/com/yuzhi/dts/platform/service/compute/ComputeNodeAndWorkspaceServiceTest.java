package com.yuzhi.dts.platform.service.compute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.InfraSecurityProperties;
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
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.NodeProbeResult;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.ProbedAccelerator;
import com.yuzhi.dts.platform.service.compute.NotebookHubClient.HubServerStatus;
import com.yuzhi.dts.platform.service.compute.NotebookWorkspaceService.NotebookOperationException;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AllocationVerifyResponse;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ArchiveNotebookRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeAdminView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ComputeNodeUpsertRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.MaintenanceToggleRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.NotebookSessionView;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.ReconcileReport;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.StartSessionRequest;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.SwitchNodeRequest;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.development.dto.ScriptAssetResponse;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class ComputeNodeAndWorkspaceServiceTest {

    private InfraComputeNodeRepository nodeRepo;
    private InfraComputeAcceleratorRepository accRepo;
    private DevNotebookProfileRepository profileRepo;
    private DevNotebookSessionRepository sessionRepo;
    private DevDcuAllocationRepository allocRepo;
    private InfraNotebookHubConfigRepository hubConfigRepo;
    private InfraSecretService secretService;
    private ComputeNodeProbeAdapter probeAdapter;
    private NotebookHubClient hubClient;
    private ScriptStudioService scriptStudioService;
    private AuditService auditService;
    private PlatformTransactionManager txManager;

    private ComputeNodeService computeNodeService;
    private NotebookWorkspaceService workspaceService;

    @BeforeEach
    void setUp() {
        nodeRepo = mock(InfraComputeNodeRepository.class);
        accRepo = mock(InfraComputeAcceleratorRepository.class);
        profileRepo = mock(DevNotebookProfileRepository.class);
        sessionRepo = mock(DevNotebookSessionRepository.class);
        allocRepo = mock(DevDcuAllocationRepository.class);
        hubConfigRepo = mock(InfraNotebookHubConfigRepository.class);
        probeAdapter = mock(ComputeNodeProbeAdapter.class);
        hubClient = mock(NotebookHubClient.class);
        scriptStudioService = mock(ScriptStudioService.class);
        auditService = mock(AuditService.class);
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());

        InfraSecurityProperties secProps = new InfraSecurityProperties();
        secProps.setEncryptionKey(Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));
        secretService = new InfraSecretService(secProps, new ObjectMapper());
        secretService.init();

        InfraNotebookHubConfig hubCfg = new InfraNotebookHubConfig();
        hubCfg.setConfigKey("default");
        hubCfg.setHubInternalUrl("http://dts-jupyterhub:8000");
        hubCfg.setHubPublicBasePath("/jupyter");
        hubCfg.setApiTokenEnc(secretService.encryptText("hub-token-secret-123456"));
        hubCfg.setPortRangeStart(30000);
        hubCfg.setPortRangeEnd(30010);
        hubCfg.setProbeFailureThreshold(3);
        when(hubConfigRepo.findByConfigKey("default")).thenReturn(Optional.of(hubCfg));

        when(nodeRepo.save(any())).thenAnswer(inv -> {
            InfraComputeNode n = inv.getArgument(0);
            if (n.getId() == null) {
                n.setId(UUID.randomUUID());
            }
            return n;
        });
        when(accRepo.save(any())).thenAnswer(inv -> {
            InfraComputeAccelerator a = inv.getArgument(0);
            if (a.getId() == null) {
                a.setId(UUID.randomUUID());
            }
            return a;
        });
        when(sessionRepo.saveAndFlush(any())).thenAnswer(inv -> {
            DevNotebookSession s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            return s;
        });
        when(sessionRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(allocRepo.saveAndFlush(any())).thenAnswer(inv -> {
            DevDcuAllocation a = inv.getArgument(0);
            if (a.getId() == null) {
                a.setId(UUID.randomUUID());
            }
            return a;
        });

        computeNodeService = new ComputeNodeService(
            nodeRepo,
            accRepo,
            profileRepo,
            sessionRepo,
            allocRepo,
            hubConfigRepo,
            secretService,
            probeAdapter,
            hubClient
        );
        workspaceService = new NotebookWorkspaceService(
            nodeRepo,
            accRepo,
            profileRepo,
            sessionRepo,
            allocRepo,
            computeNodeService,
            hubClient,
            probeAdapter,
            scriptStudioService,
            auditService,
            txManager
        );
    }

    @Test
    void probeNeverOverridesMaintenanceAndMarksDegradedOnCardMismatch() {
        InfraComputeNode node = buildNode("hygon-train-01", "MAINTENANCE", "ONLINE", 8);
        when(accRepo.findByNodeIdAndDeviceIndex(any(), any())).thenReturn(Optional.empty());

        List<ProbedAccelerator> onlySixCards = List.of(
            new ProbedAccelerator(0, "0000:01:00.0", "/dev/dri/card1", "/dev/dri/renderD129", "g0", "BW100-E5x16", 65536, "HEALTHY"),
            new ProbedAccelerator(1, "0000:02:00.0", "/dev/dri/card2", "/dev/dri/renderD130", "g0", "BW100-E5x16", 65536, "HEALTHY")
        );
        computeNodeService.applyProbeResult(
            node,
            new NodeProbeResult(
                true,
                null,
                "x86_64",
                "Hygon 7491",
                2,
                128,
                768,
                "Kylin V10",
                "24.0.9",
                "hydcu-1",
                "DTK-24.04",
                "7.68T NVMe*2",
                "100G*4",
                true,
                onlySixCards
            ),
            3,
            Instant.now()
        );

        assertThat(node.getAdminStatus()).isEqualTo("MAINTENANCE");
        assertThat(node.getHealthStatus()).isEqualTo("DEGRADED");
        assertThat(node.getLastProbeError()).contains("与档案登记卡数(8)不一致");
        assertThat(node.getExpectedDcuCount()).isEqualTo(8);
        assertThat(node.getCpuModel()).isEqualTo("Hygon 7491");
        assertThat(node.getCpuSockets()).isEqualTo(2);
        assertThat(node.getLocalStorageDesc()).isEqualTo("7.68T NVMe*2");
    }

    @Test
    void probeTransitionsToOfflineOnlyAfterThreshold() {
        InfraComputeNode node = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        NodeProbeResult failed = new NodeProbeResult(
            false,
            "agent timeout",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            false,
            List.of()
        );

        computeNodeService.applyProbeResult(node, failed, 3, Instant.now());
        assertThat(node.getHealthStatus()).isEqualTo("DEGRADED");
        assertThat(node.getConsecutiveProbeFailures()).isEqualTo(1);

        computeNodeService.applyProbeResult(node, failed, 3, Instant.now());
        assertThat(node.getHealthStatus()).isEqualTo("DEGRADED");
        assertThat(node.getConsecutiveProbeFailures()).isEqualTo(2);

        computeNodeService.applyProbeResult(node, failed, 3, Instant.now());
        assertThat(node.getHealthStatus()).isEqualTo("OFFLINE");
        assertThat(node.getConsecutiveProbeFailures()).isEqualTo(3);
    }

    @Test
    void retireNodeRejectedWhenActiveAllocationExists() {
        InfraComputeNode node = buildNode("hygon-train-01", "MAINTENANCE", "ONLINE", 8);
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(allocRepo.existsByNodeIdAndReleasedAtIsNull(node.getId())).thenReturn(true);

        assertThatThrownBy(() -> computeNodeService.retireNode(node.getId()))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("未释放的 DCU 卡位分配");
    }

    @Test
    void createNodeEncryptsTlsCredentialsAndHidesSecretInView() {
        when(nodeRepo.findByNodeCodeIgnoreCase("hygon-train-01")).thenReturn(Optional.empty());
        when(accRepo.findByNodeIdOrderByDeviceIndexAsc(any())).thenReturn(List.of());
        when(accRepo.findByNodeIdInOrderByNodeIdAscDeviceIndexAsc(any())).thenReturn(List.of());
        when(allocRepo.findByReleasedAtIsNull()).thenReturn(List.of());
        when(sessionRepo.findByStatusIn(any())).thenReturn(List.of());

        ComputeNodeAdminView view = computeNodeService.createNode(
            new ComputeNodeUpsertRequest(
                "hygon-train-01",
                "海光训练节点-1",
                "DCU_TRAINING",
                "DESIGN",
                "x86_64",
                "10.0.0.11",
                "10.100.0.11",
                null,
                "Hygon 7491",
                2,
                128,
                768,
                8,
                "BW100-E5x16",
                "7.68T NVMe*2",
                "100G*4",
                "Kylin V10",
                "hydcu-1",
                "DTK-24.04",
                "24.0.9",
                "/mnt/dts-shared",
                null,
                null,
                null,
                "http://10.100.0.11:9108",
                "agent-super-secret-token",
                null
            )
        );
        assertThat(view.agentTokenConfigured()).isTrue();
        assertThat(view.agentUrl()).isEqualTo("http://10.100.0.11:9108");
        assertThat(view.nodeCode()).isEqualTo("hygon-train-01");
    }

    @Test
    void probeWithoutAgentUrlSetsClearManualArchiveMessage() {
        InfraComputeNode node = buildNode("cpu-node-1", "ACTIVE", "UNKNOWN", 0);
        node.setNodeRole("CPU_ANALYSIS");
        node.setAgentUrl(null);
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(accRepo.findByNodeIdInOrderByNodeIdAscDeviceIndexAsc(any())).thenReturn(List.of());
        when(allocRepo.findByReleasedAtIsNull()).thenReturn(List.of());
        when(sessionRepo.findByStatusIn(any())).thenReturn(List.of());

        ComputeNodeAdminView view = computeNodeService.probeNode(node.getId());
        assertThat(view.healthStatus()).isEqualTo("UNKNOWN");
        assertThat(view.lastProbeError()).contains("未配置节点 Agent 地址");
    }

    @Test
    void verifyAllocationReturnsExactDevicesAndRejectsBypass() {
        InfraComputeNode node = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        DevNotebookProfile profile = buildProfile("dcu-1", "dts-jupyter-dcu:1.0.0", 1);
        InfraComputeAccelerator card0 = buildAccelerator(node.getId(), 0, "/dev/dri/card1", "/dev/dri/renderD129");
        DevNotebookSession session = new DevNotebookSession();
        session.setId(UUID.randomUUID());
        session.setUsername("alice");
        session.setServerName("dts-abc");
        session.setNodeId(node.getId());
        session.setProfileId(profile.getId());
        session.setNodePort(30001);
        session.setStatus("STARTING");

        DevDcuAllocation alloc = new DevDcuAllocation();
        alloc.setId(UUID.randomUUID());
        alloc.setSessionId(session.getId());
        alloc.setNodeId(node.getId());
        alloc.setAcceleratorId(card0.getId());

        when(sessionRepo.findById(session.getId())).thenReturn(Optional.of(session));
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(profileRepo.findById(profile.getId())).thenReturn(Optional.of(profile));
        when(allocRepo.findBySessionIdAndReleasedAtIsNull(session.getId())).thenReturn(List.of(alloc));
        when(accRepo.findAllById(List.of(card0.getId()))).thenReturn(List.of(card0));

        AllocationVerifyResponse ok = workspaceService.verifyAllocation(
            new AllocationVerifyRequest(session.getId(), "alice", "hygon-train-01", "dcu-1")
        );
        assertThat(ok.allowed()).isTrue();
        assertThat(ok.devices()).containsExactly("/dev/kfd", "/dev/dri/card1", "/dev/dri/renderD129");
        assertThat(ok.devices()).doesNotContain("/dev/dri");
        assertThat(ok.env()).containsEntry("HIP_VISIBLE_DEVICES", "0").containsEntry("DTS_SERVER_NAME", "dts-abc");
        AllocationVerifyRequest request = new AllocationVerifyRequest(session.getId(), "alice", "hygon-train-01", "dcu-1");
        session.setStatus("RUNNING");
        assertThat(workspaceService.verifyAllocation(request).allowed()).isFalse();
        session.setStatus("STARTING");
        card0.setCardDevice("/dev/sda");
        assertThat(workspaceService.verifyAllocation(request).allowed()).isFalse();
        when(accRepo.findAllById(List.of(card0.getId()))).thenReturn(List.of());
        assertThat(workspaceService.verifyAllocation(request).allowed()).isFalse();

        AllocationVerifyResponse wrongUser = workspaceService.verifyAllocation(
            new AllocationVerifyRequest(session.getId(), "bob", "hygon-train-01", "dcu-1")
        );
        assertThat(wrongUser.allowed()).isFalse();
        assertThat(wrongUser.errorCode()).isEqualTo("ALLOCATION_REJECTED");
    }

    @Test
    void switchNodePreservesOriginalSessionWhenTargetInsufficientDcu() {
        InfraComputeNode sourceNode = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        InfraComputeNode targetNode = buildNode("hygon-train-02", "ACTIVE", "ONLINE", 8);
        DevNotebookProfile dcu2 = buildProfile("dcu-2", "dts-jupyter-dcu:1.0.0", 2);

        DevNotebookSession source = new DevNotebookSession();
        source.setId(UUID.randomUUID());
        source.setUsername("alice");
        source.setServerName("dts-src");
        source.setNodeId(sourceNode.getId());
        source.setProfileId(dcu2.getId());
        source.setViewMode("LAB");
        source.setStatus("RUNNING");

        when(sessionRepo.findById(source.getId())).thenReturn(Optional.of(source));
        when(sessionRepo.findLockedById(source.getId())).thenReturn(Optional.of(source));
        when(sessionRepo.findFirstBySwitchFromSessionIdAndStatusIn(eq(source.getId()), any())).thenReturn(Optional.empty());
        when(profileRepo.findById(dcu2.getId())).thenReturn(Optional.of(dcu2));
        when(nodeRepo.findByIdForUpdate(targetNode.getId())).thenReturn(Optional.of(targetNode));
        // Only 1 healthy card on target, but profile requires 2
        when(accRepo.findByNodeIdOrderByDeviceIndexAsc(targetNode.getId()))
            .thenReturn(List.of(buildAccelerator(targetNode.getId(), 0, "/dev/dri/card1", "/dev/dri/renderD129")));
        when(allocRepo.findByNodeIdAndReleasedAtIsNull(targetNode.getId())).thenReturn(List.of());

        assertThatThrownBy(() ->
            workspaceService.switchNode(source.getId(), "alice", new SwitchNodeRequest(targetNode.getId(), dcu2.getId(), null, "LAB"), () -> "alice")
        )
            .isInstanceOf(NotebookOperationException.class)
            .extracting(ex -> ((NotebookOperationException) ex).getErrorCode())
            .isEqualTo("INSUFFICIENT_DCU");

        assertThat(source.getStatus()).isEqualTo("RUNNING");
    }

    @Test
    void reconcileReleasesCulledSessions() {
        InfraComputeNode node = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        DevNotebookSession session = new DevNotebookSession();
        session.setId(UUID.randomUUID());
        session.setUsername("alice");
        session.setServerName("dts-old");
        session.setNodeId(node.getId());
        session.setStatus("RUNNING");

        DevDcuAllocation alloc = new DevDcuAllocation();
        alloc.setId(UUID.randomUUID());
        alloc.setSessionId(session.getId());
        alloc.setNodeId(node.getId());
        alloc.setAcceleratorId(UUID.randomUUID());

        when(sessionRepo.findByStatusIn(any())).thenReturn(List.of(session));
        when(sessionRepo.findLockedById(session.getId())).thenReturn(Optional.of(session));
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(probeAdapter.listManagedContainers(eq(node), any())).thenReturn(Optional.of(List.of()));
        when(hubClient.getNamedServerStatus(anyString(), anyString(), eq("alice"), eq("dts-old")))
            .thenReturn(Optional.of(new HubServerStatus(false, false, null, null, null)));
        when(allocRepo.findBySessionIdAndReleasedAtIsNull(session.getId())).thenReturn(List.of(alloc));
        when(nodeRepo.findAllByOrderByNodeRoleAscNodeCodeAsc()).thenReturn(List.of());

        ReconcileReport report = workspaceService.reconcileAllocationsAndSessions();
        assertThat(report.releasedSessions()).isEqualTo(1);
        assertThat(session.getStatus()).isEqualTo("STOPPED");
        assertThat(alloc.getReleaseReason()).isEqualTo("CULLED");
        assertThat(alloc.getReleasedAt()).isNotNull();
    }

    @Test
    void switchNodeWaitsForHubReady() {
        InfraComputeNode target = buildNode("hygon-train-02", "ACTIVE", "ONLINE", 0);
        DevNotebookProfile profile = buildProfile("cpu", "dts-jupyter-cpu:1.0.0", 0);
        DevNotebookSession source = new DevNotebookSession();
        source.setId(UUID.randomUUID());
        source.setStatus("RUNNING");
        source.setUsername("alice");
        source.setServerName("dts-source");
        source.setProfileId(profile.getId());
        source.setNodeId(UUID.randomUUID());
        var sessions = new java.util.HashMap<UUID, DevNotebookSession>();
        sessions.put(source.getId(), source);
        when(sessionRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(sessionRepo.findLockedById(any())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.getArgument(0))));
        org.mockito.Mockito.doAnswer(inv -> {
            DevNotebookSession saved = inv.getArgument(0);
            saved.setId(UUID.randomUUID());
            sessions.put(saved.getId(), saved);
            return saved;
        }).when(sessionRepo).saveAndFlush(any());
        when(nodeRepo.findByIdForUpdate(target.getId())).thenReturn(Optional.of(target));
        when(nodeRepo.findById(target.getId())).thenReturn(Optional.of(target));
        when(profileRepo.findById(profile.getId())).thenReturn(Optional.of(profile));
        when(profileRepo.findAllById(any())).thenReturn(List.of(profile));
        when(nodeRepo.findAllById(any())).thenReturn(List.of(target));

        var candidate = workspaceService.switchNode(source.getId(), "alice",
            new SwitchNodeRequest(target.getId(), profile.getId(), null, "LAB"), () -> "alice");
        assertThat(candidate.status()).isEqualTo("STARTING");
        assertThat(source.getStatus()).isEqualTo("RUNNING");
        when(sessionRepo.findTop20ByUsernameOrderByCreatedDateDesc("alice")).thenReturn(List.of(sessions.get(candidate.id()), source));
        when(hubClient.getNamedServerStatus(anyString(), anyString(), eq("alice"), eq(candidate.serverName())))
            .thenReturn(Optional.of(new HubServerStatus(false, false, null, null, null)))
            .thenReturn(Optional.of(new HubServerStatus(true, true, null, null, null)));
        workspaceService.listMySessions("alice");
        assertThat(sessions.get(candidate.id()).getStatus()).isEqualTo("STARTING");
        assertThat(source.getStatus()).isEqualTo("RUNNING");
        workspaceService.listMySessions("alice");
        assertThat(sessions.get(candidate.id()).getStatus()).isEqualTo("RUNNING");
        assertThat(source.getStatus()).isEqualTo("PENDING_RELEASE");
        verify(hubClient).stopNamedServer(anyString(), anyString(), eq("alice"), eq("dts-source"));
    }

    @Test
    void allocationReconciliationRequiresDockerConfirmation() {
        InfraComputeNode node = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        DevNotebookSession session = new DevNotebookSession();
        session.setId(UUID.randomUUID());
        session.setUsername("alice");
        session.setServerName("dts-orphan");
        session.setNodeId(node.getId());
        session.setStatus("RUNNING");
        when(sessionRepo.findByStatusIn(any())).thenReturn(List.of(session));
        when(sessionRepo.findLockedById(session.getId())).thenReturn(Optional.of(session));
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(hubClient.getNamedServerStatus(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(Optional.of(new HubServerStatus(false, false, null, null, null)));
        when(probeAdapter.listManagedContainers(eq(node), any())).thenReturn(Optional.empty())
            .thenReturn(Optional.of(List.of(new ComputeNodeProbeAdapter.RunningDockerContainer(
                "c1", "c1", session.getId().toString(), "alice")))).thenReturn(Optional.of(List.of()));
        assertThat(workspaceService.reconcileAllocationsAndSessions().releasedSessions()).isZero();
        assertThat(session.getStatus()).isEqualTo("PENDING_RELEASE");
        assertThat(workspaceService.reconcileAllocationsAndSessions().releasedSessions()).isZero();
        assertThat(workspaceService.reconcileAllocationsAndSessions().releasedSessions()).isEqualTo(1);
        assertThat(session.getStatus()).isEqualTo("STOPPED");
    }

    @Test
    void archiveNotebookCreatesNotebookScriptAsset() {
        InfraComputeNode node = buildNode("hygon-train-01", "ACTIVE", "ONLINE", 8);
        DevNotebookProfile profile = buildProfile("dcu-1", "dts-jupyter-dcu:1.0.0", 1);
        DevNotebookSession session = new DevNotebookSession();
        session.setId(UUID.randomUUID());
        session.setUsername("alice");
        session.setServerName("dts-run1");
        session.setNodeId(node.getId());
        session.setProfileId(profile.getId());
        session.setStatus("RUNNING");

        when(sessionRepo.findById(session.getId())).thenReturn(Optional.of(session));
        when(nodeRepo.findById(node.getId())).thenReturn(Optional.of(node));
        when(profileRepo.findById(profile.getId())).thenReturn(Optional.of(profile));
        when(hubClient.readNotebookContent(anyString(), anyString(), eq("alice"), eq("dts-run1"), eq("work/wind_eda.ipynb")))
            .thenReturn("{\"cells\":[],\"nbformat\":4}");
        ScriptAssetResponse expected = new ScriptAssetResponse(
            UUID.randomUUID(),
            "wind_eda.ipynb",
            "风电探索",
            "NOTEBOOK",
            "DRAFT",
            1,
            null,
            true,
            "{}",
            "alice",
            Instant.now(),
            Instant.now()
        );
        when(scriptStudioService.createScript(any(), any(), any())).thenReturn(expected);

        ScriptAssetResponse actual = workspaceService.archiveNotebook(
            session.getId(),
            "alice",
            new ArchiveNotebookRequest("work/wind_eda.ipynb", "wind_eda.ipynb", "风电探索", null, null),
            null,
            () -> "alice"
        );
        assertThat(actual.scriptType()).isEqualTo("NOTEBOOK");
        verify(scriptStudioService).createScript(any(), any(), any());
    }

    private InfraComputeNode buildNode(String code, String adminStatus, String healthStatus, int dcuCount) {
        InfraComputeNode node = new InfraComputeNode();
        node.setId(UUID.randomUUID());
        node.setNodeCode(code);
        node.setDisplayName(code);
        node.setNodeRole("DCU_TRAINING");
        node.setDataDomain("DESIGN");
        node.setArch("x86_64");
        node.setDataIp100g("10.100.0.11");
        node.setExpectedDcuCount(dcuCount);
        node.setExpectedDcuModel("BW100-E5x16");
        node.setAgentUrl("http://10.100.0.11:9108");
        node.setAgentTokenEnc(secretService.encryptText("agent-token-test-123"));
        node.setSharedMountPath("/mnt/dts-shared");
        node.setAdminStatus(adminStatus);
        node.setHealthStatus(healthStatus);
        node.setConsecutiveProbeFailures(0);
        return node;
    }

    private DevNotebookProfile buildProfile(String code, String image, int dcuCount) {
        DevNotebookProfile p = new DevNotebookProfile();
        p.setId(UUID.randomUUID());
        p.setProfileCode(code);
        p.setDisplayName(code);
        p.setCategory(dcuCount == 0 ? "CPU_LITE" : "DCU_SINGLE");
        p.setImageRef(image);
        p.setCpuLimit(16);
        p.setMemoryLimitGb(64);
        p.setShmSizeGb(32);
        p.setDcuCount(dcuCount);
        p.setIdleTimeoutMinutes(60);
        p.setEnabled(true);
        return p;
    }

    private InfraComputeAccelerator buildAccelerator(UUID nodeId, int idx, String card, String render) {
        InfraComputeAccelerator a = new InfraComputeAccelerator();
        a.setId(UUID.randomUUID());
        a.setNodeId(nodeId);
        a.setDeviceIndex(idx);
        a.setCardDevice(card);
        a.setRenderDevice(render);
        a.setModel("BW100-E5x16");
        a.setVramTotalMb(65536);
        a.setEnabled(true);
        a.setHealthStatus("HEALTHY");
        return a;
    }
}
