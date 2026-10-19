import Papa from "papaparse";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import { FIELD_LEVEL_ROWS_LIMIT, planFieldLevelRows } from "./ReverseImportFieldLevelPlan";
import { packageClassificationFloor } from "./ReverseImportPackageMetadata";

export type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";

import { unprotect } from "./ReverseImportSpreadsheet";
import {
	attachWorksheetIdentity,
	type ImportWorksheetIdentity,
	readWorksheetRows,
} from "./ReverseImportWorksheetIdentity";

type Overrides = Record<string, ModelSpecImportSemanticOverride>;
const COLUMNS = ["unique_id", "field", "upstream_level", "package_floor", "confirmed_level"];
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
			packageClassificationFloor(model),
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
	const parsed = readWorksheetRows(text, COLUMNS, identity, FIELD_LEVEL_ROWS_LIMIT);
	if (!parsed.ok) return parsed;
	const rows = parsed.rows.map((row) =>
		Object.fromEntries(Object.entries(row).map(([key, value]) => [key, unprotect(value)])),
	);
	const result = planFieldLevelRows(rows, inspection, effective, floors);
	return result.ok ? { ok: true, changes: result.changes, changedFields: result.changedFields } : result;
}
