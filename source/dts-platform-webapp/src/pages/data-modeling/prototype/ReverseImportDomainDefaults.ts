import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ImportKeyMappings } from "./ReverseImportKeyMappings";
import type { ImportCustomFields } from "./ReverseImportValueSources";

/** A batch domain change reaches every model still inheriting it; explicit item and group domains stay pinned. */
export function batchDomainModelIds(
	inspection: DbtArchiveInspection,
	custom: ImportCustomFields,
	mappings: ImportKeyMappings = {},
): string[] {
	return inspection.package.models
		.filter(
			(model) =>
				!custom[model.dbtUniqueId]?.includes("domainId") &&
				!mappings.DOMAIN?.[model.semantics?.domainCode?.trim() || ""],
		)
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
