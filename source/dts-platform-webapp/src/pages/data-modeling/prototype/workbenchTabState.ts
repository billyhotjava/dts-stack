export const MAX_WORKBENCH_TABS = 8;
export type WorkbenchTab = { id: string; query: string };
const KEYS = [
	"modelSpecId",
	"dimensionDefinitionId",
	"revision",
	"view",
	"step",
	"section",
	"environment",
	"candidateId",
	"catalogDatasetId",
	"createKind",
	"categoryId",
	"fromOdsModelId",
	"fromOdsRevision",
	"fromOdsChecksum",
	"draftIntentId",
];
export function safeWorkbenchQuery(value: string | URLSearchParams): string {
	const input = new URLSearchParams(value),
		result = new URLSearchParams();
	for (const key of KEYS) {
		const item = input.get(key);
		if (item && item.length <= 160) result.set(key, item);
	}
	return result.toString();
}
export function workbenchObjectKey(query: string): string {
	const p = new URLSearchParams(query);
	const model = p.get("modelSpecId"),
		dimension = p.get("dimensionDefinitionId");
	if (model) return `model:${model}:${p.get("revision") || "current"}:${p.get("environment") || "default"}`;
	if (dimension) return `dimension:${dimension}:${p.get("revision") || "current"}:${p.get("environment") || "default"}`;
	if (p.has("createKind") && p.get("draftIntentId")) return `create:${p.get("draftIntentId")}`;
	return p.has("createKind") ? "" : "directory";
}
export function openWorkbenchTab(tabs: WorkbenchTab[], query: string, newId: string) {
	query = safeWorkbenchQuery(query);
	const key = workbenchObjectKey(query);
	const existing = tabs.find((t) => key && workbenchObjectKey(t.query) === key);
	if (existing) return { tabs, activeId: existing.id, error: "" };
	if (tabs.length >= MAX_WORKBENCH_TABS)
		return { tabs, activeId: "", error: "最多打开8个标签，请先保存并关闭不用的模型。" };
	const next = { id: newId, query };
	return { tabs: [...tabs, next], activeId: next.id, error: "" };
}
export function persistedWorkbenchTabs(tabs: WorkbenchTab[]): WorkbenchTab[] {
	return tabs
		.filter(
			(t) =>
				t.id !== "directory" &&
				!new URLSearchParams(t.query).has("createKind") &&
                !new URLSearchParams(t.query).has("dimensionDefinitionId") &&
				Boolean(workbenchObjectKey(t.query)) &&
				workbenchObjectKey(t.query) !== "directory",
		)
		.slice(0, MAX_WORKBENCH_TABS - 1)
		.map((t) => ({ id: t.id, query: safeWorkbenchQuery(t.query) }));
}
export function restoreWorkbenchTabs(raw: string | null): WorkbenchTab[] {
	try {
		const parsed: unknown = JSON.parse(raw || "[]");
		if (!Array.isArray(parsed)) return [];
		const result: WorkbenchTab[] = [];
		for (const row of parsed.slice(0, MAX_WORKBENCH_TABS - 1)) {
			if (
				!row ||
				typeof row.id !== "string" ||
				row.id.length > 100 ||
				typeof row.query !== "string" ||
				row.query.length > 2000
			)
				continue;
			const query = safeWorkbenchQuery(row.query),
				key = workbenchObjectKey(query);
			if (
				!key ||
				key === "directory" ||
				new URLSearchParams(query).has("createKind") ||
                new URLSearchParams(query).has("dimensionDefinitionId") ||
				result.some((t) => workbenchObjectKey(t.query) === key)
			)
				continue;
			result.push({ id: row.id, query });
		}
		return result;
	} catch {
		return [];
	}
}
