import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { classificationRank, normalizeClassification } from "@/utils/classification";

type ImportModel = DbtArchiveInspection["package"]["models"][number];

/** Package minimum and sealed upstream evidence remain separate sources. Missing metadata has no default. */
export function packageClassificationFloor(model: ImportModel): string {
	return normalizeClassification(model.semantics?.classificationFloor || undefined, undefined) || "";
}

export function atLeastPackageFloor(model: ImportModel, selected: string): string {
	const floor = packageClassificationFloor(model);
	return (classificationRank(floor) ?? -1) > (classificationRank(selected) ?? -1) ? floor : selected;
}
