import type { QualityOutcome } from "./qualityExecutionContract";
import { qualityLabel } from "../../utils/customerDisplayLabels.ts";

export type QualityDataset = {
	id: string;
	name: string;
	schemaName?: string;
	tableName?: string;
	hiveDatabase?: string;
	hiveTable?: string;
	sourceId?: string;
	domainId?: string;
	domainName?: string;
};

export type QualityRule = {
	id: string;
	code?: string;
	name?: string;
	type?: string;
	severity?: string;
	datasetId?: string;
	enabled?: boolean;
	category?: string;
	description?: string;
	owner?: string;
	dataLevel?: string;
	frequencyCron?: string;
	executor?: string;
	template?: boolean;
	definition?: unknown;
	bindings?: Array<{ id?: string; ruleVersionId?: string; datasetId?: string; fieldRefs?: string[] }>;
	latestVersion?: { id?: string; ruleId?: string; version?: number; status?: string; definition?: string };
	sourceStandardId?: string;
	sourceStandardVersion?: string;
	autoSyncStandard?: boolean;
	alertEnabled?: boolean;
	alertOwnerLogin?: string;
};

export type QualityTemplate = {
	id: string;
	code?: string;
	name?: string;
	description?: string;
	category?: string;
	sqlTemplate?: string;
	paramSchema?: unknown;
	severityDefault?: string;
	actionDefault?: string;
	builtin?: boolean;
};

export type QualityTask = {
	id: string;
	name?: string;
	datasetId?: string;
	ruleId?: string;
	ownerDept?: string;
	intervalMinutes?: number;
	maxRetryAttempts?: number;
	retryBackoffSeconds?: number;
	enabled?: boolean;
	lastTriggeredAt?: string;
};

export type QualityRun = {
	id: string;
	jobId?: string;
	runId?: string;
	time?: string;
	passRate?: number | null;
	ruleId?: string;
	ruleVersionId?: string;
	bindingId?: string;
	datasetId?: string;
	triggerType?: string;
	triggerRef?: string;
	status?: string;
	startedAt?: string;
	finishedAt?: string;
	durationMs?: number;
	message?: string;
	errorCategory?: string;
	executedSql?: string;
	outcome?: QualityOutcome;
	rowsTotal?: number;
	failingRowCount?: number;
	failingRows?: number;
	metrics?: Array<Record<string, unknown>>;
	failingRowsSample?: Array<Record<string, unknown>>;
	alertStatus?: string;
	alertOwnerLogin?: string;
	alertRecoveredAt?: string;
	cleansingApplied?: boolean;
};

export type QualityWorkflowRun = {
	id: string;
	taskId?: string;
	datasetId: string;
	ruleId?: string;
	retryOfId?: string;
	attemptNo?: number;
	maxRetryAttempts?: number;
	retryBackoffSeconds?: number;
	triggerType?: string;
	status?: string;
	expectedRunCount?: number;
	completedRunCount?: number;
	passedCount?: number;
	failedCount?: number;
	dispatchFailureCount?: number;
	scheduledAt?: string;
	startedAt?: string;
	finishedAt?: string;
	errorCategory?: string;
	message?: string;
	createdDate?: string;
	createdBy?: string;
	contextJson?: string;
	ruleRuns?: QualityRun[];
};

export const getQualityRunCounts = (
	run?: Pick<QualityRun, "rowsTotal" | "failingRowCount" | "status" | "errorCategory" | "outcome">,
) => {
	const total = Math.max(0, Number(run?.rowsTotal || 0));
	const failed = Math.min(total, Math.max(0, Number(run?.failingRowCount || 0)));
	const status = String(run?.status || "").toUpperCase();
	const errorCategory = String(run?.errorCategory || "").toUpperCase();
	const pending = ["QUEUED", "RUNNING"].includes(status);
	const executionFailed =
		status === "FAILED" &&
		(errorCategory ? errorCategory !== "QUALITY_VIOLATION" : Number(run?.failingRowCount || 0) <= 0);
	const passed = executionFailed ? 0 : Math.max(0, total - failed);
	const passRate = total && !executionFailed ? Math.round((passed / total) * 10000) / 100 : 0;
	const hasStatistics = !pending && !executionFailed && total > 0 && run?.failingRowCount != null
		&& (!run.outcome || (run.outcome.statisticsStatus === "EXACT" && run.outcome.executionOutcome === "OK"));
	return { total, failed, passed, passRate, hasStatistics };
};

export const isExecutableQualityRule = (
	rule?: Pick<QualityRule, "bindings" | "enabled" | "latestVersion">,
	datasetId?: string,
) => {
	if (!rule || rule.enabled === false || String(rule.latestVersion?.status || "").toUpperCase() !== "PUBLISHED") {
		return false;
	}
	const boundDatasetIds = (rule.bindings || []).map((binding) => String(binding.datasetId || "")).filter(Boolean);
	return datasetId ? boundDatasetIds.includes(datasetId) : boundDatasetIds.length > 0;
};

export const hasEffectiveQualityScore = (score?: { dimensions?: unknown[]; trend?: unknown[] }) =>
	Boolean(score && ((score.dimensions?.length || 0) > 0 || (score.trend?.length || 0) > 0));

export const toList = <T>(response: unknown): T[] => {
	if (Array.isArray(response)) return response as T[];
	if (response && typeof response === "object" && Array.isArray((response as { content?: unknown }).content)) {
		return (response as { content: T[] }).content;
	}
	return [];
};

export const collectCompletePages = async <T extends { id?: unknown }>(
	fetchPage: (page: number, size: number) => Promise<unknown>,
	pageSize = 200,
): Promise<{ rows: T[]; complete: boolean }> => {
	const firstResponse = await fetchPage(0, pageSize);
	if (Array.isArray(firstResponse)) return { rows: firstResponse as T[], complete: false };
	if (!firstResponse || typeof firstResponse !== "object") return { rows: [], complete: false };

	const firstPage = firstResponse as { content?: unknown; total?: unknown; totalElements?: unknown };
	if (!Array.isArray(firstPage.content)) return { rows: [], complete: false };
	const rawTotal = firstPage.totalElements ?? firstPage.total;
	const total = Number(rawTotal);
	if (!Number.isSafeInteger(total) || total < 0) return { rows: firstPage.content as T[], complete: false };
	if (total === 0) return { rows: [], complete: firstPage.content.length === 0 };

	const rows: T[] = [];
	const seen = new Set<string>();
	const append = (items: T[]) => {
		let added = 0;
		for (const item of items) {
			const id = String(item?.id ?? "").trim();
			if (!id) return -1;
			if (seen.has(id)) continue;
			seen.add(id);
			rows.push(item);
			added += 1;
		}
		return added;
	};

	const firstAdded = append(firstPage.content as T[]);
	if (firstAdded < 0 || rows.length > total) return { rows, complete: false };
	if (firstPage.content.length === 0) return { rows, complete: false };
	const maximumPages = Math.min(Math.ceil(total / firstPage.content.length) + 1, 1_000);
	for (let page = 1; rows.length < total && page < maximumPages; page += 1) {
		const response = await fetchPage(page, pageSize);
		if (!response || typeof response !== "object" || Array.isArray(response)) return { rows, complete: false };
		const payload = response as { content?: unknown; total?: unknown; totalElements?: unknown };
		const nextTotal = Number(payload.totalElements ?? payload.total);
		if (!Array.isArray(payload.content) || nextTotal !== total || payload.content.length === 0) {
			return { rows, complete: false };
		}
		if (append(payload.content as T[]) <= 0 || rows.length > total) return { rows, complete: false };
	}
	return { rows, complete: rows.length === total };
};

export const displayName = (value: unknown, fallback = "-") => {
	const text = String(value ?? "").trim();
	return text ? qualityLabel(text, text) : fallback;
};

export const qualityRuleNameLabel = (value: unknown, fallback = "-") => {
	const text = String(value ?? "").trim();
	if (!text) return fallback;
	return text.replace(/^Sprint\s*\d+\s*[-_:：]?\s*/i, "").replace(/KPI/gi, "指标");
};

export const selectWorkflowAlertRun = (runs?: QualityRun[]): QualityRun | undefined => {
	if (!runs || runs.length === 0) return undefined;
	const alerted = runs.find((item) => String(item.alertStatus || "").toUpperCase() === "ALERTED");
	if (alerted) return alerted;
	return runs.find((item) => String(item.alertStatus || "").toUpperCase() === "RESOLVED");
};
