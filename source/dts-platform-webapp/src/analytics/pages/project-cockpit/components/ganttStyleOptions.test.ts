// @vitest-environment node
import { expect, it } from "vitest";
import { COMPONENT_CONFIG_SCHEMAS } from "../../screens/configSchema/schemas";
import { resolveGanttStyleOptions } from "./projectGanttBoard.helpers";

it("keeps the built-in gantt look when nothing is configured or a field was cleared", () => {
	const options = resolveGanttStyleOptions({ ganttNormalColor: "", ganttHeaderBg: "  ", ganttLeftWidth: null });
	expect(Object.values(options).every((value) => value === undefined)).toBe(true);
});

it("reads configured colors and clamps sizes to a drawable range", () => {
	expect(
		resolveGanttStyleOptions({
			ganttNormalColor: " #2563eb ",
			ganttHighColor: "#dc2626",
			ganttHeaderBg: "#0f172a",
			ganttRowBg: "rgba(0,0,0,0.2)",
			ganttLeftWidth: 50,
			ganttRowHeight: "90",
			ganttBarHeight: 999,
			ganttFontScale: 1.25,
		}),
	).toEqual({
		toneColors: { normal: "#2563eb", high: "#dc2626" },
		headerBg: "#0f172a",
		rowBg: "rgba(0,0,0,0.2)",
		leftWidth: 200,
		rowHeight: 90,
		barHeight: 60,
		fontScale: 1.25,
	});
});

it("exposes the zoom and look fields in the editor only for the board renderings that read them", () => {
	const fields = COMPONENT_CONFIG_SCHEMAS["gantt-chart"]?.fields ?? [];
	const field = (key: string) => fields.find((candidate) => candidate.key === key);
	expect(field("defaultZoom")?.showIf?.({ renderMode: "board" })).toBe(true);
	expect(field("defaultZoom")?.showIf?.({ renderMode: "" })).toBe(false);
	const styleKeys = [
		"ganttNormalColor",
		"ganttWarnColor",
		"ganttHighColor",
		"ganttHeaderBg",
		"ganttRowBg",
		"ganttLeftWidth",
		"ganttRowHeight",
		"ganttBarHeight",
		"ganttFontScale",
	];
	for (const key of styleKeys) {
		expect(field(key)?.showIf?.({ renderMode: "board-hierarchical" }), key).toBe(true);
		expect(field(key)?.showIf?.({ renderMode: "board" }), key).toBe(false);
	}
	const configured = Object.fromEntries(
		styleKeys.map((key) => [key, key.endsWith("Color") || key.endsWith("Bg") ? "#111111" : 100]),
	);
	expect(
		Object.values(resolveGanttStyleOptions({ ...configured, ganttFontScale: 1.5 })).every((v) => v !== undefined),
	).toBe(true);
});

it("offers default folding in the editor only for the equipment hierarchy", () => {
	const field = COMPONENT_CONFIG_SCHEMAS["gantt-chart"]?.fields.find((f) => f.key === "ganttDefaultCollapsed");
	expect(field?.type).toBe("boolean");
	expect(field?.showIf?.({ renderMode: "board-hierarchical", hierarchyMode: "equipment" })).toBe(true);
	expect(field?.showIf?.({ renderMode: "board-hierarchical" })).toBe(false);
	expect(field?.showIf?.({ renderMode: "board", hierarchyMode: "equipment" })).toBe(false);
});
