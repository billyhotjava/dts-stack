import Papa from "papaparse";
import { attachWorksheetIdentity, verifyWorksheetIdentity, type ImportWorksheetIdentity } from "./ReverseImportWorksheetIdentity";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import { belowImportFloor } from "./ReverseImportPackageMetadata";
import { applyModelSecurityLevel, modelSecurityLevel } from "./ReverseModelingInspectionSteps";

/**
 * S106 F2-T03: the import wizard's per-model settings round-trip through a CSV that Excel opens (UTF-8 BOM).
 *
 * CSV rather than XLSX: the bundled xlsx 0.18.5 has known parsing vulnerabilities, and the plan allows CSV.
 * Exported cells that start with a formula character are prefixed with ' so Excel never evaluates them.
 * An uploaded sheet is applied all-or-nothing: any invalid row rejects the whole sheet, and only cells that
 * differ from the current value become per-model overrides. The server still validates every value at preview.
 */
export const SHEET_COLUMNS = [
	"unique_id",
	"model_name",
	"model_type",
	"layer",
	"business_name",
    "domain_code",
	"business_process_code",
	"data_mart_code",
	"subject_domain_code",
	"security_level",
] as const;

type SheetColumn = (typeof SHEET_COLUMNS)[number];
type SheetRow = Record<SheetColumn, string>;
type SheetContext = Pick<ModelingImportContext, "businessProcesses" | "dataMarts" | "subjectDomains"> & Partial<Pick<ModelingImportContext, "domains">>;

const MODEL_TYPES = new Set(["SOURCE", "FACT", "DIMENSION", "SUMMARY", "APPLICATION"]);
const LAYERS = new Set(["ODS", "STG", "DWD", "DWS", "ADS"]);
const SECURITY_LEVELS = new Set(["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"]);
const MAX_ROWS = 10_000;

export const protect = (value: string) => (/^[=+\-@\t\r]/.test(value) ? `'${value}` : value);
export const unprotect = (value: string | undefined) => {
	const text = (value || "").trim();
	return text.startsWith("'") && /^'[=+\-@]/.test(text) ? text.slice(1) : text;
};

function columnNames(inspection: DbtArchiveInspection, id: string): string[] {
	const model = inspection.package.models.find((item) => item.dbtUniqueId === id);
	return (model?.columns || []).map((column) => column.name);
}

export function exportImportSheet(
	inspection: DbtArchiveInspection,
	effective: Record<string, ModelSpecImportSemanticOverride>,
	context: SheetContext,
 identity?: ImportWorksheetIdentity,
): string {
    const domainCode = new Map((context.domains || []).map((item) => [item.domainId, item.code || item.domainId]));
	const processCode = new Map(context.businessProcesses.map((item) => [item.id, item.processId]));
	const martCode = new Map(context.dataMarts.map((item) => [item.id, item.code]));
	const subjectCode = new Map(context.subjectDomains.map((item) => [item.id, item.code]));
	const rows = inspection.package.models.map((model) => {
		const current = effective[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
		const row: SheetRow = {
			unique_id: model.dbtUniqueId,
			model_name: model.name,
			model_type: current.modelType || model.semantics?.modelType || "",
			layer: current.layer || model.semantics?.layer || "",
			business_name: current.businessName || "",
            domain_code: (current.domainId && domainCode.get(current.domainId)) || "",
			business_process_code: (current.businessProcessId && processCode.get(current.businessProcessId)) || "",
			data_mart_code: (current.dataMartId && martCode.get(current.dataMartId)) || "",
			subject_domain_code: (current.subjectDomainId && subjectCode.get(current.subjectDomainId)) || "",
			security_level: modelSecurityLevel(current, columnNames(inspection, model.dbtUniqueId)),
		};
		return SHEET_COLUMNS.map((column) => protect(row[column]));
	});
	const csv = "\uFEFF" + Papa.unparse({ fields: [...SHEET_COLUMNS], data: rows });
 return identity ? attachWorksheetIdentity(csv, identity) : csv;
}

function codeCandidates(entries: [string, string][]): Map<string, Set<string>> {
	const result = new Map<string, Set<string>>();
	for (const [code, id] of entries) {
		const targets = result.get(code) || new Set<string>();
		targets.add(id);
		result.set(code, targets);
	}
	return result;
}

export type SheetImportResult =
	| { ok: true; changes: Record<string, ModelSpecImportSemanticOverride>; changedCells: number }
	| { ok: false; errors: string[] };

export function importImportSheet(
	text: string,
	inspection: DbtArchiveInspection,
	effective: Record<string, ModelSpecImportSemanticOverride>,
	context: SheetContext,
 identity?: ImportWorksheetIdentity,
	upstream: ImportClassificationFloors = {},
): SheetImportResult {
 if (identity) {
  const checked = verifyWorksheetIdentity(text, identity);
  if (!checked.ok) return checked;
  text = checked.csv;
 }
	const parsed = Papa.parse<Record<string, string>>(text.replace(/^﻿/, ""), { header: true, skipEmptyLines: true });
	if (parsed.errors.length) {
		return {
			ok: false,
			errors: parsed.errors.map(
				(error) =>
					`${error.row === undefined ? "CSV" : `第 ${error.row + 2} 行`}：列数或引号格式不正确，请检查后重新导入`,
			),
		};
	}
	const errors: string[] = [];
	const headers = parsed.meta.fields || [];
	const missing = SHEET_COLUMNS.filter((column) => !headers.includes(column));
	if (missing.length) return { ok: false, errors: [`缺少列：${missing.join("、")}`] };
	if (parsed.data.length > MAX_ROWS) return { ok: false, errors: [`超过 ${MAX_ROWS} 行`] };

	const models = new Map(inspection.package.models.map((model) => [model.dbtUniqueId, model]));
    const domainByCode = codeCandidates((context.domains || []).map((item) => [item.code || item.domainId, item.domainId]));
	const processByCode = codeCandidates(context.businessProcesses.map((item) => [item.processId, item.id]));
	const martByCode = codeCandidates(context.dataMarts.map((item) => [item.code, item.id]));
	const subjectByCode = codeCandidates(context.subjectDomains.map((item) => [item.code, item.id]));
	const originalRows = new Map(
		Papa.parse<Record<string, string>>(exportImportSheet(inspection, effective, context).replace(/^﻿/, ""), {
			header: true,
			skipEmptyLines: true,
		}).data.map((row) => [row.unique_id, row]),
	);
	const seen = new Set<string>();
	const changes: Record<string, ModelSpecImportSemanticOverride> = {};
	let changedCells = 0;

	parsed.data.forEach((raw, index) => {
		const line = index + 2;
		const id = unprotect(raw.unique_id);
		if (!models.has(id)) {
			errors.push(`第 ${line} 行：unique_id ${id || "（空）"} 不在本次导入包中`);
			return;
		}
		if (seen.has(id)) {
			errors.push(`第 ${line} 行：unique_id ${id} 重复`);
			return;
		}
		seen.add(id);
		const original = originalRows.get(id) || {};
		if (unprotect(raw.model_name) !== unprotect(original.model_name)) {
			errors.push(`第 ${line} 行：model_name 为只读列，请勿修改`);
		}
		const value = (column: SheetColumn) => unprotect(raw[column]);
		const changed = (column: SheetColumn) => value(column) !== unprotect(original[column]);
		const next: ModelSpecImportSemanticOverride = { ...(effective[id] || { modelUniqueId: id }) };
		let rowChanged = 0;
        if (changed("domain_code")) {
            const code = value("domain_code"), candidates = domainByCode.get(code);
            if (code && candidates?.size !== 1) errors.push("第 " + line + " 行：数据域编码不存在或不唯一");
            else next.domainId = code ? [...(candidates || [])][0] : undefined;
            next.businessProcessId = undefined;
            rowChanged++;
        }

		if (changed("model_type")) {
			const type = value("model_type").toUpperCase();
			if (!MODEL_TYPES.has(type)) errors.push(`第 ${line} 行：model_type ${value("model_type")} 无效`);
			next.modelType = type;
			rowChanged++;
		}
		if (changed("layer")) {
			const layer = value("layer").toUpperCase();
			if (!LAYERS.has(layer)) errors.push(`第 ${line} 行：layer ${value("layer")} 无效`);
			next.layer = layer;
			rowChanged++;
		}
		if (changed("business_name")) {
			if (!value("business_name")) errors.push(`第 ${line} 行：business_name 不能为空`);
			next.businessName = value("business_name");
			rowChanged++;
		}
		const resolveCode = (column: SheetColumn, lookup: Map<string, Set<string>>, label: string) => {
			const code = value(column);
			if (!code) return undefined;
			const targets = lookup.get(code);
			if (!targets?.size) {
				errors.push(`第 ${line} 行：${label}编码 ${code} 在当前规划中不存在`);
				return undefined;
			}
			if (targets.size !== 1) {
				errors.push(`第 ${line} 行：${label}编码 ${code} 对应多个对象，请在页面明确选择`);
				return undefined;
			}
			return targets.values().next().value;
		};
		if (changed("business_process_code")) {
			next.businessProcessId = resolveCode("business_process_code", processByCode, "业务过程");
			rowChanged++;
		}
		if (changed("data_mart_code")) {
			next.dataMartId = resolveCode("data_mart_code", martByCode, "数据集市");
			rowChanged++;
		}
		if (changed("subject_domain_code")) {
			next.subjectDomainId = resolveCode("subject_domain_code", subjectByCode, "主题域");
			rowChanged++;
		}
		let override = next;
		if (changed("security_level")) {
			const level = value("security_level").toUpperCase();
			const model = models.get(id);
			if (level && !SECURITY_LEVELS.has(level)) errors.push(`第 ${line} 行：security_level ${value("security_level")} 无效`);
			else if (level && model && belowImportFloor(model, level, upstream))
				errors.push(`第 ${line} 行：security_level 不能低于包内声明下限或上游封存密级`);
			override = applyModelSecurityLevel(next, columnNames(inspection, id), level);
			rowChanged++;
		}
        if (next.businessProcessId && next.domainId && context.domains &&
            context.businessProcesses.find((item) => item.id === next.businessProcessId)?.domainId !== next.domainId) {
            errors.push("第 " + line + " 行：业务过程与数据域归属不一致");
        }
		if (rowChanged) {
			changes[id] = override;
			changedCells += rowChanged;
		}
	});
	return errors.length ? { ok: false, errors } : { ok: true, changes, changedCells };
}
