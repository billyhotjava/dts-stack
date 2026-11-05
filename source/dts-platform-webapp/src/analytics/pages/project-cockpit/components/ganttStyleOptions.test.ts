// @vitest-environment node
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { COMPONENT_CONFIG_SCHEMAS } from "../../screens/configSchema/schemas";
import { resolveGanttStyleOptions, resolveGanttViewOptions } from "./projectGanttBoard.helpers";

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
		"ganttAxisFontSize",
		"ganttLabelFontSize",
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

it("keeps the built-in toolbar, grid and wording when nothing is configured or a field was cleared", () => {
	expect(
		resolveGanttViewOptions({
			ganttZoomLabel: " ",
			ganttHideZoom: false,
			ganttUnitColumnWidth: null,
			ganttBarLabel: "",
		}),
	).toEqual({ columns: {}, colors: {}, legendLabels: {} });
});

it("reads the configured toolbar, grid columns, wording and colors and clamps the sizes", () => {
	expect(
		resolveGanttViewOptions({
			ganttHideZoom: true,
			ganttZoomLabel: " 粒度 ",
			ganttHideLegend: true,
			ganttNameHeader: "设备",
			ganttUnitHeader: "单位",
			ganttHideRateColumn: true,
			ganttDateColumnWidth: 10,
			ganttIndent: 99,
			ganttBarLabel: "name",
			ganttTodayColor: "#ff0000",
			ganttLineColor: "#333333",
			ganttHighLabel: "逾期",
			ganttEmptyText: "暂无数据",
		}),
	).toEqual({
		hideZoom: true,
		zoomLabel: "粒度",
		hideLegend: true,
		nameHeader: "设备",
		columns: { unit: { header: "单位" }, rate: { hidden: true }, date: { width: 40 } },
		indent: 60,
		barLabel: "name",
		colors: { today: "#ff0000", line: "#333333" },
		legendLabels: { high: "逾期" },
		emptyText: "暂无数据",
	});
	expect(resolveGanttViewOptions({ ganttBarLabel: "任务" }).barLabel).toBeUndefined();
});

it("shows the hierarchical board settings in the editor only where they take effect", () => {
	const schema = COMPONENT_CONFIG_SCHEMAS["gantt-chart"];
	const fields = schema?.fields ?? [];
	const visible = (config: Record<string, unknown>) =>
		fields.filter((field) => !field.showIf || field.showIf(config)).map((field) => field.key);
	const project = { renderMode: "board-hierarchical" };
	const equipment = { ...project, hierarchyMode: "equipment" };
	for (const key of [
		"ganttHideZoom",
		"ganttHideDateRange",
		"ganttNameHeader",
		"ganttUnitColumnWidth",
		"ganttLineColor",
		"ganttBarLabel",
		"ganttEmptyText",
	]) {
		expect(visible(project), key).toContain(key);
		expect(visible({ renderMode: "board" }), key).not.toContain(key);
	}
	for (const key of [
		"ganttHideExpandButtons",
		"ganttHideLegend",
		"ganttIndent",
		"ganttNormalLabel",
		"ganttNoPlanText",
	]) {
		expect(visible(equipment), key).toContain(key);
		expect(visible(project), key).not.toContain(key);
	}
	// The equipment detail draws its own date columns and legend.
	expect(visible(project)).toEqual(expect.arrayContaining(["detailColumns", "detailLegend", "detailHideEmptyInfo"]));
	expect(visible(equipment)).not.toContain("detailColumns");
	expect(visible(equipment)).not.toContain("detailLegend");
	expect(visible({ ...project, ganttHideUnitColumn: true })).not.toContain("ganttUnitColumnWidth");
	expect(visible({ ...equipment, ganttHideToday: true })).not.toContain("ganttTodayColor");
	expect(visible({ ...equipment, ganttHideLegend: true })).not.toContain("ganttNormalLabel");
	expect(fields.find((field) => field.key === "detailLegend")?.type).toBe("multi-select");
	expect(fields.find((field) => field.key === "defaultZoom")?.options?.map((option) => option.value)).toContain("fit");
	const groups = new Set(schema?.groups?.map((group) => group.key));
	expect(fields.filter((field) => !groups.has(field.group ?? "content")).map((field) => field.key)).toEqual([]);
});

it("reads every gantt-chart editor field in the gantt renderer", () => {
	// ganttFields / ganttDetailFields are read in utils/ganttFields.ts (sprint108 F3-T01/T04).
	const reader = ["../../screens/renderers/echarts/specialCharts.tsx", "./projectGanttBoard.helpers.ts", "../utils/ganttFields.ts"]
		.map((path) => readFileSync(new URL(path, import.meta.url), "utf8"))
		.join("\n");
	// The title goes through the shared chart title in ComponentRenderer.
	const unread = (COMPONENT_CONFIG_SCHEMAS["gantt-chart"]?.fields ?? [])
		.map((field) => field.key)
		.filter((key) => key !== "title" && !new RegExp(`[."']${key}\\b`).test(reader));
	expect(unread).toEqual([]);
});

it("reads the S10DC-216 timeline and task-column sizes and clamps them to a readable range", () => {
	expect(resolveGanttStyleOptions({ ganttAxisFontSize: 17, ganttLabelFontSize: "17" })).toMatchObject({
		axisFontSize: 17,
		labelFontSize: 17,
	});
	expect(resolveGanttStyleOptions({ ganttAxisFontSize: 4, ganttLabelFontSize: 99 })).toMatchObject({
		axisFontSize: 10,
		labelFontSize: 40,
	});
	const cleared = resolveGanttStyleOptions({ ganttAxisFontSize: "", ganttLabelFontSize: null });
	expect(cleared.axisFontSize).toBeUndefined();
	expect(cleared.labelFontSize).toBeUndefined();
});
