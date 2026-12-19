export type ComputeNodeRole = "DCU_TRAINING" | "CPU_ANALYSIS" | "STORAGE";
export type ComputeDataDomain = "DESIGN" | "TEST" | "OPERATION" | "SHARED";
export type ComputeAdminStatus = "ACTIVE" | "MAINTENANCE" | "RETIRED";
export type ComputeHealthStatus = "UNKNOWN" | "ONLINE" | "DEGRADED" | "OFFLINE";

export interface ComputeAcceleratorView {
	id: string;
	deviceIndex: number;
	busId?: string | null;
	cardDevice?: string | null;
	renderDevice?: string | null;
	topologyGroup?: string | null;
	model?: string | null;
	vramTotalMb?: number | null;
	enabled: boolean;
	healthStatus: string;
	allocated: boolean;
	allocatedSessionId?: string | null;
	allocatedUsername?: string | null;
	vramUsedMb?: number | null;
	utilizationPct?: number | null;
	temperatureC?: number | null;
	powerWatts?: number | null;
	metricsCollectedAt?: string | null;
	metricsStale: boolean;
}

export interface ComputeNodeAdminView {
	id: string;
	nodeCode: string;
	displayName: string;
	nodeRole: ComputeNodeRole;
	dataDomain: ComputeDataDomain;
	arch: string;
	mgmtIp?: string | null;
	dataIp100g?: string | null;
	bmcAddress?: string | null;
	cpuModel?: string | null;
	cpuSockets?: number | null;
	cpuCoresTotal?: number | null;
	memoryTotalGb?: number | null;
	expectedDcuCount?: number | null;
	expectedDcuModel?: string | null;
	localStorageDesc?: string | null;
	networkDesc?: string | null;
	osVersion?: string | null;
	driverVersion?: string | null;
	dtkVersion?: string | null;
	dockerVersion?: string | null;
	sharedMountPath?: string | null;
	dockerEndpoint?: string | null;
	dcuExporterUrl?: string | null;
	tlsConfigured?: boolean;
	agentUrl?: string | null;
	agentTokenConfigured?: boolean;
	adminStatus: ComputeAdminStatus;
	healthStatus: ComputeHealthStatus;
	schedulable: boolean;
	totalDcuCount: number;
	healthyDcuCount: number;
	allocatedDcuCount: number;
	freeDcuCount: number;
	activeSessionCount: number;
	consecutiveProbeFailures: number;
	lastProbeAt?: string | null;
	lastProbeOkAt?: string | null;
	lastProbeError?: string | null;
	metricsCollectedAt?: string | null;
	metricsStale: boolean;
	remark?: string | null;
	accelerators: ComputeAcceleratorView[];
	createdDate?: string | null;
	lastModifiedDate?: string | null;
}

export interface ComputeNodeUpsertPayload {
	nodeCode: string;
	displayName: string;
	nodeRole: ComputeNodeRole;
	dataDomain: ComputeDataDomain;
	arch: string;
	mgmtIp?: string;
	dataIp100g?: string;
	bmcAddress?: string;
	cpuModel?: string;
	cpuSockets?: number;
	cpuCoresTotal?: number;
	memoryTotalGb?: number;
	expectedDcuCount?: number;
	expectedDcuModel?: string;
	localStorageDesc?: string;
	networkDesc?: string;
	osVersion?: string;
	driverVersion?: string;
	dtkVersion?: string;
	dockerVersion?: string;
	sharedMountPath?: string;
	dockerEndpoint?: string;
	dcuExporterUrl?: string;
	tlsCredentialsJson?: string;
	agentUrl?: string;
	agentToken?: string;
	remark?: string;
}

export interface NotebookProfileView {
	id: string;
	profileCode: string;
	displayName: string;
	category: "CPU_LITE" | "DCU_SINGLE" | "DCU_MULTI" | "DCU_FULL";
	imageRef: string;
	cpuLimit: number;
	memoryLimitGb: number;
	shmSizeGb: number;
	dcuCount: number;
	debugCapabilities: boolean;
	idleTimeoutMinutes: number;
	enabled: boolean;
	sortOrder: number;
}

export interface NotebookSessionAdminView {
	id: string;
	username: string;
	serverName: string;
	nodeId: string;
	nodeCode?: string | null;
	nodeDisplayName?: string | null;
	profileId: string;
	profileCode?: string | null;
	profileDisplayName?: string | null;
	dcuCount: number;
	dcuIndices: number[];
	viewMode: string;
	status: string;
	hubUrl?: string | null;
	nodePort?: number | null;
	startedAt?: string | null;
	stoppedAt?: string | null;
	errorCode?: string | null;
	errorMessage?: string | null;
}

export interface OrphanContainerView {
	nodeId: string;
	nodeCode: string;
	containerId: string;
	containerName: string;
	sessionLabel?: string | null;
	usernameLabel?: string | null;
}

export interface NotebookHubConfigView {
	enabled: boolean;
	hubInternalUrl?: string | null;
	hubPublicBasePath: string;
	apiTokenConfigured: boolean;
	portRangeStart: number;
	portRangeEnd: number;
	defaultIdleTimeoutMinutes: number;
	dcuIdleTimeoutMinutes: number;
	probeIntervalSeconds: number;
	probeFailureThreshold: number;
	allowCrossDomainScheduling: boolean;
	lastModifiedDate?: string | null;
}

export interface NotebookHubTestResult {
	success: boolean;
	message: string;
	elapsedMs: number;
	hubVersion?: string | null;
}
