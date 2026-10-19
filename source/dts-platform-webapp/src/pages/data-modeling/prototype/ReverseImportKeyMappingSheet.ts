import Papa from "papaparse";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { type ImportKeyMappings, type ImportKeyType, type PackageGroupKey, packageGroupKeys } from "./ReverseImportKeyMappings";
import { unprotect } from "./ReverseImportSpreadsheet";
import {
	attachWorksheetIdentity,
	type ImportWorksheetIdentity,
	readWorksheetRows,
} from "./ReverseImportWorksheetIdentity";

const COLUMNS = ["key_type", "package_key", "affected_models", "target_code"];
type Context = Pick<ModelingImportContext, "domains" | "businessProcesses" | "dataMarts" | "subjectDomains" | "dimensionDefinitions">;
function targets(type: ImportKeyType, context: Context, key?: PackageGroupKey): Array<[string, string]> {
	switch (type) {
        case "DIMENSION_DEFINITION":
            return [
                ...(context.dimensionDefinitions || []).map((item): [string, string] => [item.id, item.systemCode]),
                ...(key?.portableDefinitionId && !(context.dimensionDefinitions || []).some((item) => item.id === key.portableDefinitionId)
                    ? [[key.portableDefinitionId, key.key] as [string, string]] : []),
            ];
		case "DOMAIN":
			return context.domains.map((item) => [item.domainId, item.code || ""]);
		case "BUSINESS_PROCESS":
			return context.businessProcesses.map((item) => [item.id, item.processId]);
		case "DATA_MART":
			return context.dataMarts.map((item) => [item.id, item.code]);
		case "SUBJECT_DOMAIN":
			return context.subjectDomains.map((item) => [item.id, item.code]);
	}
}
export function exportKeyMappingSheet(
	inspection: DbtArchiveInspection,
	mappings: ImportKeyMappings,
	context: Context,
	identity: ImportWorksheetIdentity,
): string {
	const data = packageGroupKeys(inspection).map((item) => [
		item.type,
		item.key,
		String(item.models),
		targets(item.type, context, item).find(([id]) => id === mappings[item.type]?.[item.key])?.[1] || "",
	]);
	return attachWorksheetIdentity(Papa.unparse({ fields: COLUMNS, data }, { escapeFormulae: true }), identity);
}
export function importKeyMappingSheet(
	text: string,
	inspection: DbtArchiveInspection,
	current: ImportKeyMappings,
	context: Context,
	identity: ImportWorksheetIdentity,
): { ok: true; mappings: ImportKeyMappings; changedKeys: number } | { ok: false; errors: string[] } {
	const parsed = readWorksheetRows(text, COLUMNS, identity);
	if (!parsed.ok) return parsed;
	const keys = new Map(packageGroupKeys(inspection).map((item) => [`${item.type}\0${item.key}`, item]));
	const seen = new Set<string>(),
		errors: string[] = [];
	const mappings: ImportKeyMappings = Object.fromEntries(
		Object.entries(current).map(([type, values]) => [type, { ...values }]),
	);
	let changedKeys = 0;
	parsed.rows.forEach((raw, index) => {
		const row = Object.fromEntries(Object.entries(raw).map(([key, value]) => [key, unprotect(value)]));
		const id = `${row.key_type}\0${row.package_key}`,
			item = keys.get(id);
		const error = (message: string) => errors.push(`第 ${index + 2} 行：${message}`);
		if (!item) {
			error("包内键不存在");
			return;
		}
		if (seen.has(id)) {
			error("包内键重复");
			return;
		}
		seen.add(id);
		if (row.affected_models !== String(item.models)) error("affected_models 为只读列");
		const candidates = targets(item.type, context, item).filter(([, code]) => code === row.target_code);
		if (row.target_code && candidates.length !== 1) {
			error("目标编码不存在或不唯一");
			return;
		}
		const target = row.target_code ? candidates[0][0] : "";
		if ((current[item.type]?.[item.key] || "") !== target) {
			mappings[item.type] = { ...mappings[item.type], [item.key]: target };
			changedKeys++;
		}
	});
	// Validate the merged batch so a domain and its business process can be confirmed in one upload.
	for (const model of inspection.package.models) {
		const s = model.semantics,
			group = s?.groupKeys;
		const processId = mappings.BUSINESS_PROCESS?.[group?.businessProcessKey || ""];
		if (processId && mappings.DOMAIN?.[s?.domainCode || ""]) {
			const process = context.businessProcesses.find((item) => item.id === processId);
			if (process?.domainId !== mappings.DOMAIN[s?.domainCode || ""]) {
				errors.push(`业务过程键 ${group?.businessProcessKey} 与数据域归属不一致`);
				break;
			}
		}
        const dimension = mappings.DIMENSION_DEFINITION?.[s?.dimensionDefinitionCode || ""];
        const domain = mappings.DOMAIN?.[s?.domainCode || ""];
        const definition = (context.dimensionDefinitions || []).find((item) => item.id === dimension);
        if (dimension && domain && definition && definition.domainId !== domain) {
            errors.push("维度定义键 " + s?.dimensionDefinitionCode + " 与数据域归属不一致");
            break;
        }
		const mart = mappings.DATA_MART?.[group?.dataMartKey || ""],
			subject = mappings.SUBJECT_DOMAIN?.[group?.subjectDomainKey || ""];
		if (mart && subject && context.subjectDomains.find((item) => item.id === subject)?.martId !== mart) {
			errors.push(`主题域键 ${group?.subjectDomainKey} 与数据集市归属不一致`);
			break;
		}
	}
	return errors.length ? { ok: false, errors } : { ok: true, mappings, changedKeys };
}
