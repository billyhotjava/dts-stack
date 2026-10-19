import type { DbtArchiveInspection, ImportSourceClassification } from "@/api/modelSpecImportApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { classificationRank, normalizeClassification } from "@/utils/classification";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelSheet";
import { isCurrentImportSource, requiredImportSources } from "./services/importSourceMapping";
/** Conservative model-wide floor, consistent with publication's maximum over resolved inputs.
 * This does not claim column lineage: every output field is shown the highest known sealed source level.
 */
export function importClassificationFloors(
	inspection: DbtArchiveInspection,
	sources: WarehousePlanSourceBindingView[],
	mappings: Record<string, string>,
	facts: ImportSourceClassification[],
): ImportClassificationFloors {
	const byBinding = new Map(facts.map((fact) => [fact.bindingId, fact]));
	const sourceById = new Map(sources.map((source) => [source.bindingId, source]));
	const floors: ImportClassificationFloors = {};
	for (const model of inspection.package.models) {
		const relations = requiredImportSources(inspection.package, [model.dbtUniqueId]);
		let maximum: string | undefined;
		for (const [id] of relations) {
			const binding = sourceById.get(mappings[id]),
				fact = byBinding.get(mappings[id]);
			if (!binding || !isCurrentImportSource(binding) || !fact || fact.reasonCodes.length || !fact.sourceVersion)
				continue;
			const version = binding.confirmedVersion || binding.resolvedVersion;
			if (version && version !== fact.sourceVersion) continue;
			const level = normalizeClassification(fact.effectiveLevel || undefined, undefined);
			if (level && (classificationRank(level) ?? -1) > (classificationRank(maximum) ?? -1)) maximum = level;
		}
		if (maximum) floors[model.dbtUniqueId] = maximum;
	}
	return floors;
}
