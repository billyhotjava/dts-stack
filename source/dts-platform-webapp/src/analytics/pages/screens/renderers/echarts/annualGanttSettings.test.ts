import { expect, test } from "vitest";
import { readAnnualGanttSettings } from "./annualGanttSettings";

test("keeps annual Gantt settings optional for existing dashboard configurations", () => {
	const settings = readAnnualGanttSettings(undefined);
	expect(settings.viewMode).toBeUndefined();
	expect(settings.columns).toBeUndefined();
	expect(settings.rowHeight).toBeUndefined();
	expect(settings.taskFontSize).toBeUndefined();
	expect(settings.monthFontSize).toBeUndefined();
	expect(settings.collapsible).toBeUndefined();
	expect(settings.projectColors).toEqual({});
});

test("reads the two optional annual Gantt font sizes independently", () => {
	expect(readAnnualGanttSettings({ taskFontSize: 16.4 })).toMatchObject({
		taskFontSize: 16,
		monthFontSize: undefined,
	});
	expect(readAnnualGanttSettings({ taskFontSize: 4, monthFontSize: 50 })).toMatchObject({
		taskFontSize: 8,
		monthFontSize: 32,
	});
	expect(readAnnualGanttSettings({ taskFontSize: "", monthFontSize: 18 })).toMatchObject({
		taskFontSize: undefined,
		monthFontSize: 18,
	});
});

test("preserves column order and named styles while normalizing imported dimensions", () => {
	const settings = readAnnualGanttSettings({
		viewMode: "scroll",
		monthWidth: 360,
		rowHeight: 35.7,
		barHeight: 0,
		columns: [
			{ field: "成果类型", title: " 成果 ", width: 92 },
			{ field: " 阶段事项 ", width: 175 },
			{ field: "成果类型", width: 180 },
			{ field: "责任组", width: 30, hidden: true },
		],
		colors: { implementation: "#c6d8ee", acceptance: "#194c80", ongoing: "blue" },
		projectColors: { " ERP 三期 ": "#234", "PLM 二期": "#12345678", "BI 平台": "" },
		tooltipFields: ["责任组", " 成果类型 ", "责任组"],
		collapsible: false,
		defaultCollapsed: true,
	});

	expect(settings).toMatchObject({
		viewMode: "scroll",
		monthWidth: 180,
		rowHeight: 36,
		barHeight: 6,
		columns: [
			{ field: "成果类型", title: "成果", width: 92 },
			{ field: "阶段事项", width: 175 },
			{ field: "责任组", width: 70, hidden: true },
		],
		colors: { implementation: "#c6d8ee", acceptance: "#194c80", ongoing: undefined },
		projectColors: { "ERP 三期": "#234", "PLM 二期": "#12345678" },
		tooltipFields: ["责任组", "成果类型"],
		collapsible: false,
		defaultCollapsed: true,
	});
});
