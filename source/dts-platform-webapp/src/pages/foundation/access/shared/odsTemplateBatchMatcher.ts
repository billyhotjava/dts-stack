import type { ManagedFileColumn, ManagedFileUploadResult } from "@/api/ingestion";
import type { OdsTemplate, OdsTemplateColumn } from "@/api/odsTemplateApi";
import { applyTargetColumn, normalizeTargetFieldKey } from "./fileTargetSchemaMapping";
import { odsTemplateBusinessColumns, odsTemplateSchemaColumns } from "./odsTemplateColumns";

export const MAX_BATCH_TEMPLATE_FILES = 20;

export type ExtraColumnAction = "keep_nullable" | "ignore" | "map";

export type BatchColumnPlan = {
	sourceIndex: number;
	sourceHeader: string;
	sourceName: string;
	matchedTemplateColumn?: string;
	action: ExtraColumnAction;
	mappedType: string;
	mappedDescription?: string;
	autoMatched: boolean;
};

export type BatchFileMatchResult = {
	templateId: string | null;
	score: number;
	reason: string;
};

const normalizeMatchToken = (value?: string | null): string =>
	String(value || "")
		.replace(/\.[^.]+$/, "")
		.trim()
		.toLowerCase()
		.replace(/^ods_/, "")
		.replace(/[\s_\-.]+/g, "");

const scoreCandidate = (needle: string, candidate: string): number => {
	if (!needle || !candidate) return 0;
	if (needle === candidate) return 100;
	if (needle.includes(candidate) || candidate.includes(needle)) {
		const ratio = Math.min(needle.length, candidate.length) / Math.max(needle.length, candidate.length);
		return Math.round(60 + ratio * 30);
	}
	return 0;
};

/**
 * Automatically match an uploaded file (and optional worksheet name) to the best-fitting ODS template.
 */
export function matchFileToOdsTemplates(
	file: Pick<ManagedFileUploadResult, "originalName" | "sheetName">,
	templates: OdsTemplate[],
): BatchFileMatchResult {
	if (!templates.length) return { templateId: null, score: 0, reason: "未选择模板" };
	const fileToken = normalizeMatchToken(file.originalName);
	const sheetToken = normalizeMatchToken(file.sheetName);

	let best: BatchFileMatchResult = { templateId: null, score: 0, reason: "未匹配到模板" };
	for (const template of templates) {
		const candidates: Array<{ token: string; label: string }> = [
			{ token: normalizeMatchToken(template.tableName), label: "模板表名" },
			{ token: normalizeMatchToken(template.code), label: "模板编码" },
			{ token: normalizeMatchToken(template.displayName), label: "模板中文名" },
		].filter((item) => Boolean(item.token));

		for (const candidate of candidates) {
			const sheetScore = sheetToken ? scoreCandidate(sheetToken, candidate.token) : 0;
			const fileScore = fileToken ? scoreCandidate(fileToken, candidate.token) : 0;
			if (sheetScore > best.score) {
				best = { templateId: template.id, score: sheetScore, reason: `工作表名匹配${candidate.label}` };
			}
			if (fileScore > best.score) {
				best = { templateId: template.id, score: fileScore, reason: `文件名匹配${candidate.label}` };
			}
		}
	}
	return best.score >= 60 ? best : { templateId: null, score: best.score, reason: "未自动匹配，请手动选择模板或忽略" };
}

/**
 * Build per-column alignment plans between an uploaded file's columns and a chosen ODS template.
 */
export function buildBatchColumnPlans(
	fileColumns: ManagedFileColumn[],
	template: OdsTemplate | null,
): {
	plans: BatchColumnPlan[];
	missingRequiredColumns: OdsTemplateColumn[];
	unmatchedExtraCount: number;
} {
	if (!template) {
		return {
			plans: fileColumns.map((col, index) => ({
				sourceIndex: index,
				sourceHeader: col.label || col.name,
				sourceName: col.name,
				action: "keep_nullable",
				mappedType: col.type || "string",
				mappedDescription: col.description,
				autoMatched: false,
			})),
			missingRequiredColumns: [],
			unmatchedExtraCount: fileColumns.length,
		};
	}

	const schemaCols = odsTemplateSchemaColumns(template);
	const consumed = new Set<string>();

	const plans: BatchColumnPlan[] = fileColumns.map((col, index) => {
		const keys = [col.name.trim(), col.label?.trim()].filter((v): v is string => Boolean(v));
		const normalizedKeys = keys.map(normalizeTargetFieldKey);
		const pick = (predicate: (candidate: (typeof schemaCols)[number]) => boolean) =>
			schemaCols.find((candidate) => !consumed.has(candidate.name) && predicate(candidate));

		const matched =
			pick((candidate) => keys.includes(candidate.name)) ??
			pick((candidate) => Boolean(candidate.description?.trim() && keys.includes(candidate.description.trim()))) ??
			pick((candidate) => normalizedKeys.includes(normalizeTargetFieldKey(candidate.name))) ??
			pick((candidate) =>
				Boolean(candidate.description?.trim() && normalizedKeys.includes(normalizeTargetFieldKey(candidate.description))),
			);

		if (matched) {
			consumed.add(matched.name);
			return {
				sourceIndex: index,
				sourceHeader: col.label || col.name,
				sourceName: col.name,
				matchedTemplateColumn: matched.name,
				action: "map",
				mappedType: matched.type,
				mappedDescription: matched.description,
				autoMatched: true,
			};
		}

		return {
			sourceIndex: index,
			sourceHeader: col.label || col.name,
			sourceName: col.name,
			action: "keep_nullable",
			mappedType: col.type || "string",
			mappedDescription: col.description,
			autoMatched: false,
		};
	});

	const missingRequiredColumns = odsTemplateBusinessColumns(template).filter(
		(col) => col.nullable === false && !col.primaryKey && !col.defaultValue && !consumed.has(col.name.trim()),
	);
	const unmatchedExtraCount = plans.filter((plan) => plan.action !== "map").length;

	return { plans, missingRequiredColumns, unmatchedExtraCount };
}

/**
 * Produce the final ManagedFileColumn array from user-confirmed column plans.
 */
export function resolveBatchFinalColumns(
	fileColumns: ManagedFileColumn[],
	plans: BatchColumnPlan[],
	template: OdsTemplate | null,
): ManagedFileColumn[] {
	const schemaByName = new Map(
		(template ? odsTemplateSchemaColumns(template) : []).map((col) => [col.name, col]),
	);

	const result: ManagedFileColumn[] = [];
	for (const plan of plans) {
		if (plan.action === "ignore") continue;
		const source = fileColumns[plan.sourceIndex];
		if (!source) continue;
		if (plan.action === "map" && plan.matchedTemplateColumn) {
			const target = schemaByName.get(plan.matchedTemplateColumn);
			if (target) {
				result.push(applyTargetColumn(source, target));
				continue;
			}
		}
		result.push({
			...source,
			name: source.name,
			type: plan.mappedType || source.type || "string",
			description: plan.mappedDescription ?? source.description,
			_odsMatched: false,
		});
	}
	return result;
}
