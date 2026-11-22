import type { PlanningProjectionRow } from "./services/planningProjectionService";

export function scopePlanningRows(view: string, rows: PlanningProjectionRow[], scopeId: string): PlanningProjectionRow[] {
	if (!scopeId) return rows;
	return rows.filter((row) => {
		const source = row.source as Record<string, unknown> | undefined;
		if (view === "business-domains") return row.id === scopeId || source?.parentId === scopeId;
		if (view === "processes") return source?.domainId === scopeId;
		if (view === "subjects") return source?.martId === scopeId;
		return true;
	});
}
