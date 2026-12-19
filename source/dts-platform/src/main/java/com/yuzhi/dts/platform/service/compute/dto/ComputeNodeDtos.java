package com.yuzhi.dts.platform.service.compute.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ComputeNodeDtos {

    private ComputeNodeDtos() {}

    public record AcceleratorMetricSnapshot(
        int deviceIndex,
        Integer vramUsedMb,
        Integer utilizationPct,
        Integer temperatureC,
        Integer powerWatts
    ) {}

    public record AcceleratorView(
        UUID id,
        int deviceIndex,
        String busId,
        String cardDevice,
        String renderDevice,
        String topologyGroup,
        String model,
        Integer vramTotalMb,
        boolean enabled,
        String healthStatus,
        boolean allocated,
        UUID allocatedSessionId,
        String allocatedUsername,
        Integer vramUsedMb,
        Integer utilizationPct,
        Integer temperatureC,
        Integer powerWatts,
        Instant metricsCollectedAt,
        boolean metricsStale
    ) {}

    public record ComputeNodeAdminView(
        UUID id,
        String nodeCode,
        String displayName,
        String nodeRole,
        String dataDomain,
        String arch,
        String mgmtIp,
        String dataIp100g,
        String bmcAddress,
        String cpuModel,
        Integer cpuSockets,
        Integer cpuCoresTotal,
        Integer memoryTotalGb,
        Integer expectedDcuCount,
        String expectedDcuModel,
        String localStorageDesc,
        String networkDesc,
        String osVersion,
        String driverVersion,
        String dtkVersion,
        String dockerVersion,
        String sharedMountPath,
        String dockerEndpoint,
        String dcuExporterUrl,
        boolean tlsConfigured,
        String agentUrl,
        boolean agentTokenConfigured,
        String adminStatus,
        String healthStatus,
        boolean schedulable,
        int totalDcuCount,
        int healthyDcuCount,
        int allocatedDcuCount,
        int freeDcuCount,
        int activeSessionCount,
        int consecutiveProbeFailures,
        Instant lastProbeAt,
        Instant lastProbeOkAt,
        String lastProbeError,
        Instant metricsCollectedAt,
        boolean metricsStale,
        String remark,
        List<AcceleratorView> accelerators,
        Instant createdDate,
        Instant lastModifiedDate
    ) {}

    public record ComputeNodePublicView(
        UUID id,
        String nodeCode,
        String displayName,
        String nodeRole,
        String dataDomain,
        String arch,
        String cpuModel,
        Integer cpuCoresTotal,
        Integer memoryTotalGb,
        String dcuModel,
        String healthStatus,
        boolean schedulable,
        int totalDcuCount,
        int healthyDcuCount,
        int allocatedDcuCount,
        int freeDcuCount,
        int activeSessionCount,
        Instant metricsCollectedAt,
        boolean metricsStale
    ) {}

    public record ComputeNodeUpsertRequest(
        String nodeCode,
        String displayName,
        String nodeRole,
        String dataDomain,
        String arch,
        String mgmtIp,
        String dataIp100g,
        String bmcAddress,
        String cpuModel,
        Integer cpuSockets,
        Integer cpuCoresTotal,
        Integer memoryTotalGb,
        Integer expectedDcuCount,
        String expectedDcuModel,
        String localStorageDesc,
        String networkDesc,
        String osVersion,
        String driverVersion,
        String dtkVersion,
        String dockerVersion,
        String sharedMountPath,
        String dockerEndpoint,
        String dcuExporterUrl,
        String tlsCredentialsJson,
        String agentUrl,
        String agentToken,
        String remark
    ) {}

    public record MaintenanceToggleRequest(boolean maintenance, String reason) {}

    public record NotebookProfileView(
        UUID id,
        String profileCode,
        String displayName,
        String category,
        String imageRef,
        int cpuLimit,
        int memoryLimitGb,
        int shmSizeGb,
        int dcuCount,
        boolean debugCapabilities,
        int idleTimeoutMinutes,
        boolean enabled,
        int sortOrder
    ) {}

    public record NotebookProfileUpsertRequest(
        String profileCode,
        String displayName,
        String category,
        String imageRef,
        Integer cpuLimit,
        Integer memoryLimitGb,
        Integer shmSizeGb,
        Integer dcuCount,
        Boolean debugCapabilities,
        Integer idleTimeoutMinutes,
        Boolean enabled,
        Integer sortOrder
    ) {}

    public record NotebookHubConfigView(
        boolean enabled,
        String hubInternalUrl,
        String hubPublicBasePath,
        boolean apiTokenConfigured,
        int portRangeStart,
        int portRangeEnd,
        int defaultIdleTimeoutMinutes,
        int dcuIdleTimeoutMinutes,
        int probeIntervalSeconds,
        int probeFailureThreshold,
        boolean allowCrossDomainScheduling,
        Instant lastModifiedDate
    ) {}

    public record NotebookHubConfigUpdateRequest(
        Boolean enabled,
        String hubInternalUrl,
        String hubPublicBasePath,
        String apiToken,
        Integer portRangeStart,
        Integer portRangeEnd,
        Integer defaultIdleTimeoutMinutes,
        Integer dcuIdleTimeoutMinutes,
        Integer probeIntervalSeconds,
        Integer probeFailureThreshold,
        Boolean allowCrossDomainScheduling
    ) {}

    public record NotebookHubTestResult(
        boolean success,
        String message,
        long elapsedMs,
        String hubVersion
    ) {}

    public record NotebookSessionView(
        UUID id,
        String username,
        String serverName,
        UUID nodeId,
        String nodeCode,
        String nodeDisplayName,
        UUID profileId,
        String profileCode,
        String profileDisplayName,
        int dcuCount,
        List<Integer> dcuIndices,
        String viewMode,
        String status,
        String hubUrl,
        String labUrl,
        String notebookUrl,
        String containerId,
        Integer nodePort,
        UUID switchFromSessionId,
        Integer idleTimeoutMinutes,
        Instant startedAt,
        Instant lastActivityAt,
        Instant stoppedAt,
        String errorCode,
        String errorMessage
    ) {}

    public record StartSessionRequest(
        UUID nodeId,
        UUID profileId,
        String profileCode,
        String viewMode,
        String dataDomain
    ) {}

    public record SwitchNodeRequest(
        UUID nodeId,
        UUID profileId,
        String profileCode,
        String viewMode
    ) {}

    public record ArchiveNotebookRequest(
        String notebookPath,
        String scriptName,
        String description,
        String changeSummary,
        UUID existingScriptId
    ) {}

    public record AllocationVerifyRequest(
        UUID sessionId,
        String username,
        String nodeCode,
        String profileCode
    ) {}

    public record AllocationVerifyResponse(
        boolean allowed,
        String errorCode,
        String message,
        String dockerEndpointRef,
        String dockerEndpoint,
        String agentUrl,
        String agentToken,
        String nodeDataIp,
        Integer nodePort,
        String image,
        int cpuLimit,
        int memoryLimitGb,
        int shmSizeGb,
        boolean debugCapabilities,
        List<String> devices,
        List<Integer> dcuIndices,
        String sharedMountPath,
        Map<String, String> env,
        int idleTimeoutMinutes
    ) {}

    public record NodeAgentAuthView(
        String nodeCode,
        String agentUrl,
        String agentToken
    ) {}

    public record ReconcileReport(
        int checkedSessions,
        int releasedSessions,
        int pendingReleaseSessions,
        List<OrphanContainerView> orphanContainers
    ) {}

    public record OrphanContainerView(
        UUID nodeId,
        String nodeCode,
        String containerId,
        String containerName,
        String sessionLabel,
        String usernameLabel
    ) {}
}
