import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";

type Model = DbtArchiveInspection["package"]["models"][number];

/** A model override is independent of the package domain key; ids never share the key namespace. */
export function importModelDomainId(
	model: Model,
	settings: ModelSpecImportSemanticOverride | undefined,
	mappings: Record<string, string>,
): string {
	return settings?.domainId || mappings[model.semantics?.domainCode?.trim() || model.dbtUniqueId] || "";
}
