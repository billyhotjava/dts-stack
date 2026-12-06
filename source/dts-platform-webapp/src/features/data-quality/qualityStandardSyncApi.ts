import api from "@/api/apiClient";
import type { QualityRule } from "./qualityTypes";

export type DataStandardOption = {
	id: string;
	code: string;
	name: string;
	currentVersion?: string;
	domain?: string;
	dataType?: string;
	nullable?: boolean;
	codeSet?: string;
	status?: string;
};

export type StandardDriftItem = {
	ruleId: string;
	ruleCode?: string;
	ruleName?: string;
	sourceStandardId?: string;
	sourceStandardCode?: string | null;
	sourceStandardName?: string | null;
	standardStatus?: string;
	syncedVersion?: string | null;
	latestStandardVersion?: string | null;
	autoSyncStandard?: boolean;
	legacyLimitDrifted?: boolean;
	definitionDrifted?: boolean;
	driftReason?: string | null;
	drifted: boolean;
};

export type StandardSyncSummary = {
	checked: number;
	drifted: number;
	updated: number;
	details?: Array<{
		ruleId: string;
		ruleCode: string;
		standardCode: string;
		fromVersion: string;
		toVersion: string;
		newRuleVersion: number;
	}>;
};

export type GenerateRuleFromStandardPayload = {
	standardId: string;
	datasetId: string;
	columnName: string;
	autoSyncStandard?: boolean;
	alertEnabled?: boolean;
	alertOwnerLogin?: string;
};

export const generateQualityRuleFromStandard = (data: GenerateRuleFromStandardPayload) =>
	api.post<QualityRule>({
		url: "/governance/quality/rules/from-standard",
		data,
	});

export const listQualityStandardDrift = (silent = false) =>
	api.get<StandardDriftItem[]>({
		url: "/governance/quality/rules/standard-drift",
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const syncQualityRuleStandards = (data?: { ruleId?: string; force?: boolean }) =>
	api.post<StandardSyncSummary>({
		url: "/governance/quality/rules/sync-standards",
		data: data ?? {},
	});

export const listDataStandardOptions = async (): Promise<DataStandardOption[]> => {
	const resp = await api.get<DataStandardOption[] | { content?: DataStandardOption[] }>({
		url: "/modeling/standards",
		params: { page: 0, size: 200 },
	});
	const rows = Array.isArray(resp) ? resp : Array.isArray(resp?.content) ? resp.content : [];
	return rows.filter((item) => Boolean(item && item.id));
};
