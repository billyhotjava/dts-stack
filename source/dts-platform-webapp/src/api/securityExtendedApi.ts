import api from "./apiClient";

// ---------- S6/T01: Sensitive Data Identification ----------

export type SecuritySensitiveRule = {
	id?: string;
	code: string;
	name: string;
	category: string;
	columnNamePattern?: string | null;
	valueRegex?: string | null;
	dataLevel?: string;
	defaultMaskingStrategy?: string;
	enabled?: boolean;
	description?: string | null;
	createdAt?: string;
	updatedAt?: string;
};

export type SecuritySensitiveFinding = {
	id: string;
	datasetId: string;
	datasetName?: string | null;
	columnName: string;
	ruleId?: string | null;
	ruleCode?: string | null;
	ruleName?: string | null;
	category?: string | null;
	confidence?: number;
	sampleHits?: number;
	sampleTotal?: number;
	recommendedStrategy?: string | null;
	status: string;
	scannedBy?: string | null;
	scannedAt?: string;
	confirmedBy?: string | null;
	confirmedAt?: string | null;
};

export type SensitiveScanResult = {
	datasetId: string;
	datasetName?: string;
	columnsScanned: number;
	sampleRows: number;
	sampleStatus?: string | null;
	sampleMessage?: string | null;
	findingsCount: number;
	findings: SecuritySensitiveFinding[];
};

export type SensitiveMonitorSummary = {
	totalRules: number;
	enabledRules: number;
	scannedDatasets: number;
	totalFindings: number;
	byCategory?: Record<string, number>;
	byStatus?: Record<string, number>;
};

export const listSensitiveRules = (silent = false) =>
	api.get<SecuritySensitiveRule[]>({
		url: "/security/sensitive/rules",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const createSensitiveRule = (data: SecuritySensitiveRule) =>
	api.post<SecuritySensitiveRule>({
		url: "/security/sensitive/rules",
		data,
	});

export const updateSensitiveRule = (id: string, data: Partial<SecuritySensitiveRule>) =>
	api.put<SecuritySensitiveRule>({
		url: `/security/sensitive/rules/${id}`,
		data,
	});

export const deleteSensitiveRule = (id: string) =>
	api.delete<boolean>({
		url: `/security/sensitive/rules/${id}`,
	});

export const scanDatasetSensitive = (data: { datasetId: string; sampleSize?: number }) =>
	api.post<SensitiveScanResult>({
		url: "/security/sensitive/scans",
		data,
	});

export const listSensitiveFindings = (
	params?: { datasetId?: string; status?: string; category?: string },
	silent = false,
) =>
	api.get<SecuritySensitiveFinding[]>({
		url: "/security/sensitive/findings",
		params,
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const confirmSensitiveFinding = (id: string, data?: { applyMasking?: boolean; strategy?: string }) =>
	api.post<SecuritySensitiveFinding>({
		url: `/security/sensitive/findings/${id}/confirm`,
		data: data ?? { applyMasking: true },
	});

export const ignoreSensitiveFinding = (id: string) =>
	api.post<SecuritySensitiveFinding>({
		url: `/security/sensitive/findings/${id}/ignore`,
	});

export const getSensitiveMonitor = (silent = false) =>
	api.get<SensitiveMonitorSummary>({
		url: "/security/sensitive/monitor",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

// ---------- S6/T02: Batch Static Masking Jobs & Preview ----------

export type MaskingColumnRule = {
	column: string;
	strategy: string;
};

export type SecurityMaskingJob = {
	id: string;
	name: string;
	sourceDatasetId: string;
	sourceTable: string;
	targetTable: string;
	columnRulesJson?: string;
	writeMode: string;
	status: string;
	lastRunAt?: string | null;
	lastRunStatus?: string | null;
	createdBy?: string | null;
	createdAt?: string;
	updatedAt?: string;
};

export type SecurityMaskingRun = {
	id: string;
	jobId: string;
	status: string;
	rowsProcessed: number;
	startedAt?: string;
	finishedAt?: string | null;
	triggeredBy?: string | null;
	errorMessage?: string | null;
	logText?: string | null;
};

export type MaskingJobUpsertPayload = {
	name: string;
	sourceDatasetId: string;
	sourceTable: string;
	targetTable: string;
	columnRules: MaskingColumnRule[];
	writeMode?: "OVERWRITE" | "APPEND";
};

export type MaskingPreviewResponse = {
	strategy: string;
	items: Array<{ original: string; masked: string }>;
};

export const listMaskingJobs = (silent = false) =>
	api.get<SecurityMaskingJob[]>({
		url: "/security/masking-jobs",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const createMaskingJob = (data: MaskingJobUpsertPayload) =>
	api.post<SecurityMaskingJob>({
		url: "/security/masking-jobs",
		data,
	});

export const updateMaskingJob = (id: string, data: Partial<MaskingJobUpsertPayload>) =>
	api.put<SecurityMaskingJob>({
		url: `/security/masking-jobs/${id}`,
		data,
	});

export const deleteMaskingJob = (id: string) =>
	api.delete<boolean>({
		url: `/security/masking-jobs/${id}`,
	});

export const runMaskingJob = (id: string) =>
	api.post<SecurityMaskingRun>({
		url: `/security/masking-jobs/${id}/run`,
	});

export const listMaskingJobRuns = (id: string) =>
	api.get<SecurityMaskingRun[]>({
		url: `/security/masking-jobs/${id}/runs`,
	});

export const previewMaskingStrategy = (data: { strategy: string; samples: string[] }) =>
	api.post<MaskingPreviewResponse>({
		url: "/security/masking-jobs/preview",
		data,
	});

// ---------- S6/T03: Backup & Disaster Recovery ----------

export type SecurityBackupPlan = {
	id?: string;
	targetKey: string;
	title: string;
	description?: string | null;
	schedule?: string | null;
	retentionDays?: number | null;
	enabled?: boolean;
	lastRunAt?: string | null;
	lastResult?: string | null;
	notes?: string | null;
	backupType?: string;
	scopeType?: string;
	cronExpression?: string | null;
	storagePath?: string | null;
	lastTriggeredAt?: string | null;
};

export type SecurityBackupRun = {
	id: string;
	startedAt?: string | null;
	finishedAt?: string | null;
	result: string;
	summary?: string | null;
	artifactUri?: string | null;
	checksum?: string | null;
	detailsJson?: string | null;
};

export type BackupChainNodeResult = {
	runId?: string | null;
	artifactUri?: string | null;
	checksum?: string | null;
	expectedChecksum?: string | null;
	checksumMatched?: boolean;
	fileSizeBytes?: number | null;
	effectiveMode?: string | null;
	tableCount?: number | null;
	rowCount?: number | null;
};

export type BackupTableVerifyItem = {
	schema?: string | null;
	table: string;
	isolatedSchema?: string | null;
	isolatedTable?: string | null;
	rowCount: number;
	replayedRows?: number | null;
	deletedRowsReplayed?: number | null;
	restoredRows?: number | null;
	columnCount?: number;
	filterMode?: string | null;
	status?: string | null;
	existsInTarget?: boolean;
	schemaCompatible?: boolean;
	missingColumns?: string[];
	currentTargetRows?: number | null;
};

export type BackupVerifyRestoreResult = {
	verified: boolean;
	dryRun: boolean;
	restored?: boolean;
	restoreMode?: string | null;
	isolatedSchema?: string | null;
	replayedTables?: number | null;
	replayedRows?: number | null;
	deletedRowsReplayed?: number | null;
	restoredRows?: number | null;
	runId: string;
	planId?: string | null;
	targetKey?: string | null;
	artifactUri?: string | null;
	artifactFormat?: string | null;
	engine?: string | null;
	effectiveMode?: string | null;
	checksum?: string | null;
	expectedChecksum?: string | null;
	checksumMatched?: boolean;
	fileSizeBytes?: number | null;
	chainDepth: number;
	chain?: BackupChainNodeResult[];
	tableCount: number;
	totalRows: number;
	tables?: BackupTableVerifyItem[];
	schemaCompatible?: boolean | null;
	compatibleTables?: number | null;
	incompatibleTables?: number | null;
	restoreStatus?: string | null;
	restoreCommand?: string | null;
	restoreGuidance?: string | null;
	actor?: string | null;
	drillId?: string | null;
	drillRecorded?: boolean;
	verifiedAt?: string | null;
	message?: string | null;
};

export type SecurityDisasterRecoveryDrill = {
	id?: string;
	drillDate?: string | null;
	scenario: string;
	targetKey?: string | null;
	result?: string;
	rpoMinutes?: number | null;
	rtoMinutes?: number | null;
	summary?: string | null;
	evidenceUri?: string | null;
	detailsJson?: string | null;
};

export type SecurityBackupReport = {
	generatedAt: string;
	plans: SecurityBackupPlan[];
	drills: SecurityDisasterRecoveryDrill[];
	markdown: string;
};

export const listBackupPlans = (silent = false) =>
	api.get<SecurityBackupPlan[]>({
		url: "/security/backup/plans",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const createBackupPlan = (data: SecurityBackupPlan) =>
	api.post<SecurityBackupPlan>({
		url: "/security/backup/plans",
		data,
	});

export const updateBackupPlan = (id: string, data: Partial<SecurityBackupPlan>) =>
	api.put<SecurityBackupPlan>({
		url: `/security/backup/plans/${id}`,
		data,
	});

export const deleteBackupPlan = (id: string) =>
	api.delete<boolean>({
		url: `/security/backup/plans/${id}`,
	});

export const triggerBackupPlan = (id: string) =>
	api.post<SecurityBackupRun>({
		url: `/security/backup/plans/${id}/trigger`,
	});

export const listBackupPlanRuns = (id: string) =>
	api.get<SecurityBackupRun[]>({
		url: `/security/backup/plans/${id}/runs`,
	});

export const recordBackupPlanRun = (id: string, data: Record<string, unknown>) =>
	api.post<SecurityBackupRun>({
		url: `/security/backup/plans/${id}/runs`,
		data,
	});

export const verifyBackupRun = (runId: string) =>
	api.post<BackupVerifyRestoreResult>({
		url: `/security/backup/runs/${runId}/verify`,
	});

export const restoreBackupRun = (runId: string, dryRun = true, targetSchema?: string) => {
	const trimmedSchema = targetSchema?.trim();
	return api.post<BackupVerifyRestoreResult>({
		url: `/security/backup/runs/${runId}/restore`,
		data: {
			dryRun,
			mode: dryRun ? "VERIFY_ONLY" : "ISOLATED_RESTORE",
			...(trimmedSchema ? { targetSchema: trimmedSchema } : {}),
		},
	});
};

export const listDrills = (silent = false) =>
	api.get<SecurityDisasterRecoveryDrill[]>({
		url: "/security/backup/drills",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const recordDrill = (data: SecurityDisasterRecoveryDrill) =>
	api.post<SecurityDisasterRecoveryDrill>({
		url: "/security/backup/drills",
		data,
	});

export const getBackupReport = () =>
	api.get<SecurityBackupReport>({
		url: "/security/backup/report",
	});
