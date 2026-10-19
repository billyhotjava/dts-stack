import Papa from "papaparse";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { classificationRank, normalizeClassification } from "@/utils/classification";
import { unprotect } from "./ReverseImportSpreadsheet";
import {
	attachWorksheetIdentity,
	type ImportWorksheetIdentity,
	readWorksheetRows,
} from "./ReverseImportWorksheetIdentity";

type Overrides = Record<string, ModelSpecImportSemanticOverride>;
export type ImportClassificationFloors = Record<string, string>;
const COLUMNS = ["unique_id", "field", "upstream_level", "confirmed_level"];
export function exportFieldLevelSheet(
	inspection: DbtArchiveInspection,
	effective: Overrides,
	floors: ImportClassificationFloors,
	identity: ImportWorksheetIdentity,
): string {
	const data = inspection.package.models.flatMap((model) =>
		(model.columns || []).map((column) => [
			model.dbtUniqueId,
			column.name,
			floors[model.dbtUniqueId] || "",
			effective[model.dbtUniqueId]?.standardBindings?.find((binding) => binding.fieldName === column.name)
				?.securityLevel || "",
		]),
	);
	return attachWorksheetIdentity(Papa.unparse({ fields: COLUMNS, data }, { escapeFormulae: true }), identity);
}
export function importFieldLevelSheet(
	text: string,
	inspection: DbtArchiveInspection,
	effective: Overrides,
	floors: ImportClassificationFloors,
	identity: ImportWorksheetIdentity,
): { ok: true; changes: Overrides; changedFields: number } | { ok: false; errors: string[] } {
	const parsed = readWorksheetRows(text, COLUMNS, identity, 100_000);
	if (!parsed.ok) return parsed;
	const fields = new Set(
		inspection.package.models.flatMap((model) =>
			(model.columns || []).map((column) => `${model.dbtUniqueId}\0${column.name}`),
		),
	);
	const seen = new Set<string>(),
		errors: string[] = [],
		changes: Overrides = {};
	let changedFields = 0;
	parsed.rows.forEach((raw, index) => {
		const row = Object.fromEntries(Object.entries(raw).map(([key, value]) => [key, unprotect(value)]));
		const id = `${row.unique_id}\0${row.field}`;
		const error = (message: string) => errors.push(`第 ${index + 2} 行：${message}`);
		if (!fields.has(id)) {
			error("模型或字段不在当前导入包中");
			return;
		}
		if (seen.has(id)) {
			error("模型字段重复");
			return;
		}
		seen.add(id);
		if (row.upstream_level !== (floors[row.unique_id] || "")) {
			error("upstream_level 为只读列，请重新导出");
			return;
		}
		const before = effective[row.unique_id] || { modelUniqueId: row.unique_id };
		const old = before.standardBindings?.find((binding) => binding.fieldName === row.field);
		const level = row.confirmed_level ? normalizeClassification(row.confirmed_level, undefined) : undefined;
		if (row.confirmed_level && !level) {
			error("confirmed_level 密级无效");
			return;
		}
		const floor = Math.max(
			classificationRank(floors[row.unique_id]) ?? -1,
			classificationRank(old?.securityLevel) ?? -1,
		);
		if ((level || old?.securityLevel) && (classificationRank(level) ?? -1) < floor) {
			error("确认密级不能低于上游封存密级或已有确认密级");
			return;
		}
		if ((level || "") === (old?.securityLevel || "")) return;
		const next = changes[row.unique_id] || { ...before, standardBindings: [...(before.standardBindings || [])] };
		const bindings = next.standardBindings || [],
			target = bindings.findIndex((binding) => binding.fieldName === row.field);
		const binding = { ...old, fieldName: row.field, securityLevel: level };
		if (target < 0) bindings.push(binding);
		else bindings[target] = binding;
		next.standardBindings = bindings;
		changes[row.unique_id] = next;
		changedFields++;
	});
	return errors.length ? { ok: false, errors } : { ok: true, changes, changedFields };
}
