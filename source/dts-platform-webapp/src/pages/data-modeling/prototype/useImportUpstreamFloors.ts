import { useEffect, useMemo, useState } from "react";
import type { DbtArchiveInspection, ImportSourceClassification } from "@/api/modelSpecImportApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { importClassificationFloors } from "./ReverseImportClassificationFloors";
import type { ImportClassificationFloors } from "./ReverseImportFieldLevelPlan";
import { requiredImportSources } from "./services/importSourceMapping";

export type ImportUpstreamFloors = {
	floors: ImportClassificationFloors;
	loading: boolean;
	error: string;
	retry: () => void;
};

/**
 * Highest sealed upstream level per model, read once for the whole wizard so every classification entry point
 * (defaults, key levels, model rows, bulk settings, worksheets, batch confirmation) checks the same floor.
 */
export function useImportUpstreamFloors(
	inspection: DbtArchiveInspection | null,
	planId: string,
	selected: string[],
	sourceMappings: Record<string, string>,
	sources: WarehousePlanSourceBindingView[],
): ImportUpstreamFloors {
	const [facts, setFacts] = useState<ImportSourceClassification[]>([]);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	const [refresh, setRefresh] = useState(0);
	const requested = useMemo(
		() =>
			inspection
				? [
						...new Set(
							requiredImportSources(inspection.package, selected)
								.map(([id]) => sourceMappings[id])
								.filter(Boolean),
						),
					].sort()
				: [],
		[inspection, selected, sourceMappings],
	);
	const request = useMemo(() => ({ planId, ids: requested, sources, refresh }), [planId, requested, sources, refresh]);
	useEffect(() => {
		let active = true;
		setFacts([]);
		setError("");
		if (!request.planId || !request.ids.length) {
			setLoading(false);
			return;
		}
		setLoading(true);
		void (async () => {
			try {
				const { getImportSourceClassifications } = await import("@/api/modelSpecImportApi");
				const values: ImportSourceClassification[] = [];
				for (let i = 0; i < request.ids.length; i += 200) {
					if (!active) return;
					values.push(...(await getImportSourceClassifications(request.planId, request.ids.slice(i, i + 200))));
				}
				if (active) setFacts(values);
			} catch {
				if (active) setError("上游封存密级读取失败，请重试；空白不代表公开，发布时仍需通过密级校验。");
			} finally {
				if (active) setLoading(false);
			}
		})();
		return () => {
			active = false;
		};
	}, [request]);
	const floors = useMemo(
		() => (inspection ? importClassificationFloors(inspection, sources, sourceMappings, facts) : {}),
		[inspection, sources, sourceMappings, facts],
	);
	return { floors, loading, error, retry: () => setRefresh((current) => current + 1) };
}
