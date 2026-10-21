import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { classificationRank, normalizeClassification } from "@/utils/classification";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";

type ImportModel = DbtArchiveInspection["package"]["models"][number];

/** Package minimum and sealed upstream evidence remain separate sources. Missing metadata has no default. */
export function packageClassificationFloor(model: ImportModel): string {
	return normalizeClassification(model.semantics?.classificationFloor || undefined, undefined) || "";
}

export function atLeastPackageFloor(model: ImportModel, selected: string): string {
	const floor = packageClassificationFloor(model);
	return (classificationRank(floor) ?? -1) > (classificationRank(selected) ?? -1) ? floor : selected;
}

/**
 * The one rule every entry point shares: no field goes below the package floor or the highest sealed upstream
 * level, whichever is higher. Above it the operator's draft values can be raised or lowered freely; publication
 * still re-checks max(sealed upstream, explicit) on the server.
 */
export function importLevelFloor(model: ImportModel, upstream: ImportClassificationFloors = {}): string {
	const floor = packageClassificationFloor(model);
	const sealed = normalizeClassification(upstream[model.dbtUniqueId] || undefined, undefined) || "";
	return (classificationRank(sealed) ?? -1) > (classificationRank(floor) ?? -1) ? sealed : floor;
}

export function belowImportFloor(model: ImportModel, level: string, upstream: ImportClassificationFloors = {}) {
	return (classificationRank(level) ?? -1) < (classificationRank(importLevelFloor(model, upstream)) ?? -1);
}

/** Raises confirmed field levels to the floor; fields without a level stay unconfirmed. */
export function raiseToImportFloor(
	override: ModelSpecImportSemanticOverride,
	model: ImportModel,
	upstream: ImportClassificationFloors = {},
): ModelSpecImportSemanticOverride {
	const floor = importLevelFloor(model, upstream);
	if (
		!floor ||
		!override.standardBindings?.some(
			(binding) => binding.securityLevel && belowImportFloor(model, binding.securityLevel, upstream),
		)
	)
		return override;
	return {
		...override,
		standardBindings: override.standardBindings.map((binding) =>
			binding.securityLevel && belowImportFloor(model, binding.securityLevel, upstream)
				? { ...binding, securityLevel: floor }
				: binding,
		),
	};
}
