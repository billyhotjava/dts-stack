import api from "@/api/apiClient";
import type { ScriptAsset } from "@/api/script-studio";

export type NotebookViewMode = "LAB" | "NOTEBOOK";

export type ComputeNodePublic = {
	id: string;
	nodeCode: string;
	displayName: string;
	nodeRole: "DCU_TRAINING" | "CPU_ANALYSIS" | "STORAGE";
	dataDomain: "DESIGN" | "TEST" | "OPERATION" | "SHARED";
	arch: string;
	cpuModel?: string | null;
	cpuCoresTotal?: number | null;
	memoryTotalGb?: number | null;
	dcuModel?: string | null;
	healthStatus: string;
	schedulable: boolean;
	totalDcuCount: number;
	healthyDcuCount: number;
	allocatedDcuCount: number;
	freeDcuCount: number;
	activeSessionCount: number;
	metricsCollectedAt?: string | null;
	metricsStale: boolean;
};

export type NotebookProfile = {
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
};

export type NotebookSession = {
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
	viewMode: NotebookViewMode;
	status: "STARTING" | "RUNNING" | "STOPPING" | "STOPPED" | "FAILED" | "PENDING_RELEASE";
	hubUrl?: string | null;
	labUrl?: string | null;
	notebookUrl?: string | null;
	containerId?: string | null;
	nodePort?: number | null;
	switchFromSessionId?: string | null;
	idleTimeoutMinutes?: number | null;
	startedAt?: string | null;
	lastActivityAt?: string | null;
	stoppedAt?: string | null;
	errorCode?: string | null;
	errorMessage?: string | null;
};

export type StartNotebookSessionRequest = {
	nodeId?: string;
	profileId?: string;
	profileCode?: string;
	viewMode?: NotebookViewMode;
	dataDomain?: string;
};

export type SwitchNotebookNodeRequest = {
	nodeId: string;
	profileId?: string;
	profileCode?: string;
	viewMode?: NotebookViewMode;
};

export type ArchiveNotebookPayload = {
	notebookPath: string;
	scriptName?: string;
	description?: string;
	changeSummary?: string;
	existingScriptId?: string;
};

export const listNotebookNodes = () => api.get<ComputeNodePublic[]>({ url: "/development/notebooks/nodes" });

export const listNotebookProfiles = () => api.get<NotebookProfile[]>({ url: "/development/notebooks/profiles" });

export const listMyNotebookSessions = () => api.get<NotebookSession[]>({ url: "/development/notebooks/sessions/me" });

export const startNotebookSession = (payload: StartNotebookSessionRequest) =>
	api.post<NotebookSession>({ url: "/development/notebooks/sessions/start", data: payload });

export const switchNotebookNode = (sessionId: string, payload: SwitchNotebookNodeRequest) =>
	api.post<NotebookSession>({ url: `/development/notebooks/sessions/${encodeURIComponent(sessionId)}/switch-node`, data: payload });

export const stopNotebookSession = (sessionId: string) =>
	api.post<NotebookSession>({ url: `/development/notebooks/sessions/${encodeURIComponent(sessionId)}/stop` });

export const archiveNotebookSession = (sessionId: string, payload: ArchiveNotebookPayload) =>
	api.post<ScriptAsset>({ url: `/development/notebooks/sessions/${encodeURIComponent(sessionId)}/archive`, data: payload });
