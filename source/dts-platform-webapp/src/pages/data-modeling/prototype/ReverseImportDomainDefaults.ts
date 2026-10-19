import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ImportCustomFields } from "./ReverseImportValueSources";

/** A whole-package domain change reaches only models without a package key or an item domain override. */
export function batchDomainModelIds(inspection: DbtArchiveInspection, custom: ImportCustomFields): string[] {
	return inspection.package.models
		.filter((model) => !model.semantics?.domainCode?.trim() && !custom[model.dbtUniqueId]?.includes("domainId"))
		.map((model) => model.dbtUniqueId);
}

export function clearImportDomainProcesses(
	current: Record<string, ModelSpecImportSemanticOverride>,
	ids: string[],
): Record<string, ModelSpecImportSemanticOverride> {
	const affected = new Set(ids);
	return Object.fromEntries(
		Object.entries(current).map(([id, value]) => [
			id,
			affected.has(id) ? { ...value, businessProcessId: undefined } : value,
		]),
	);
}
