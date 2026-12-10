import { expect, test } from "vitest";
import { ANNUAL_GANTT_LABELS, formatAnnualGanttYearMonth, parseAnnualGanttYearMonth, readAnnualGanttSettings, resolveAnnualGanttLabels } from "./annualGanttSettings";
import { ANNUAL_GANTT_HEADERS, buildAnnualGantt, resolveAnnualGanttAxis } from "./annualGanttModel";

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

test("normalizes imported presentation settings and retains intentional zero and false values", () => {
	expect(readAnnualGanttSettings({
		fields: { project: " 系统 ", acceptance: "完成月", task: "", internals: "丢弃" },
		labels: { acceptance: " 完成 ", completed: "已完成", empty: " ", internals: "丢弃" },
		colors: { grid: "#ddeeff", text: "invalid" },
		startMonth: 9,
		endMonth: 4,
		reportMonth: 23,
		barRadius: 0,
		implementationOpacity: 0,
		legendFontSize: 100,
		showLegend: false,
		showTooltip: true,
	})).toMatchObject({
		fields: { project: "系统", acceptance: "完成月" },
		labels: { acceptance: "完成", completed: "已完成" },
		colors: { grid: "#ddeeff" },
		startMonth: 9,
		endMonth: 9,
		reportMonth: 12,
		barRadius: 0,
		implementationOpacity: 0,
		legendFontSize: 32,
		showLegend: false,
		showTooltip: true,
	});
	expect(readAnnualGanttSettings({ labels: { empty: " ", invalid: "丢弃" } }).labels).toEqual({});
});

test("uses the chart's completion wording consistently unless a label is explicitly overridden", () => {
	expect(resolveAnnualGanttLabels()).toEqual(ANNUAL_GANTT_LABELS);
	expect(resolveAnnualGanttLabels({ acceptance: "完成", missingAcceptance: "待确认" })).toMatchObject({
		acceptance: "完成",
		acceptanceMonth: "完成月份",
		completed: "已完成",
		missingAcceptance: "待确认",
	});
});

test("uses distinct mapped columns without rewriting source headers or turning blanks into completion", () => {
	const data = {
		cols: ["完成月", "系统", "阶段事项", "开始月份"].map((name) => ({ name, display_name: name, base_type: "type/Text" })),
		rows: [[null, "ERP", "配置", "4月"], [12, "ERP", "发布", 8], [2, "ERP", "顺序错误", 3]],
	};
	const result = buildAnnualGantt(data, { project: "系统", acceptance: "完成月" });
	expect(result.invalidFields).toEqual([]);
	expect(result.groups[0].tasks.map(({ project, name, acceptanceMonth }) => [project, name, acceptanceMonth]))
		.toEqual([["ERP", "配置", null], ["ERP", "发布", 12]]);
	expect(result.rowErrors).toEqual(["第 3 条事项的完成月早于开始月份"]);
	expect(buildAnnualGantt(data, { project: "系统", acceptance: "系统" }).invalidFields).toEqual(["系统"]);
});

test("normalizes cross-year settings without applying them to the annual mode", () => {
	const settings = readAnnualGanttSettings({
		periodMode: "year-month",
		startYearMonth: " 2026-11 ",
		endYearMonth: "2027-2",
		reportYearMonth: "2027-13",
		endMonth: 6,
	});
	expect(settings).toMatchObject({ periodMode: "year-month", startYearMonth: "2026-11", endYearMonth: "2027-02", reportYearMonth: undefined, endMonth: 6 });
	expect(resolveAnnualGanttAxis([], { ...settings, periodMode: undefined })).toEqual({ startMonth: 1, endMonth: 6, reportMonth: 12 });
	expect(parseAnnualGanttYearMonth("0000-12")).toBeNull();
	expect(parseAnnualGanttYearMonth("2027-02-01")).toBeNull();
});

test("builds a continuous range over New Year and limits incomplete work by the report month", () => {
	const data = {
		cols: ANNUAL_GANTT_HEADERS.map((name) => ({ name, display_name: name, base_type: "type/Text" })),
		rows: [
			["ERP", "发布", "2026-11", "2027-02"],
			["ERP", "联调", "2026-12", ""],
			["ERP", "顺序错误", "2027-01", "2026-12"],
			["ERP", "格式错误", "2026-11", "2月"],
		],
	};
	const result = buildAnnualGantt(data, undefined, "year-month");
	const [release, open] = result.groups[0].tasks;
	expect(release.acceptanceMonth! - release.startMonth).toBe(3);
	expect(open.acceptanceMonth).toBeNull();
	expect(result.rowErrors).toEqual(["第 3 条事项的验收月份早于开始月份", "第 4 条事项的年月需填写 YYYY-MM"]);
	const formatAxis = ({ startMonth, endMonth, reportMonth }: ReturnType<typeof resolveAnnualGanttAxis>) =>
		[startMonth, endMonth, reportMonth].map(formatAnnualGanttYearMonth);
	expect(formatAxis(resolveAnnualGanttAxis(result.groups, { periodMode: "year-month" }))).toEqual(["2026-11", "2027-02", "2027-02"]);
	expect(formatAxis(resolveAnnualGanttAxis(result.groups, { periodMode: "year-month", reportYearMonth: "2027-03" }))).toEqual(["2026-11", "2027-03", "2027-03"]);
	expect(formatAxis(resolveAnnualGanttAxis(result.groups, { periodMode: "year-month", startYearMonth: "2026-12", endYearMonth: "2027-01", reportYearMonth: "2027-03" }))).toEqual(["2026-12", "2027-01", "2027-03"]);
	expect(resolveAnnualGanttAxis(result.groups, { periodMode: "year-month", startYearMonth: "2027-01", endYearMonth: "2026-12" }).error).toContain("早于");
	expect(resolveAnnualGanttAxis(result.groups, { periodMode: "year-month", startYearMonth: "2001-01", endYearMonth: "2030-01" }).error).toContain("120");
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
