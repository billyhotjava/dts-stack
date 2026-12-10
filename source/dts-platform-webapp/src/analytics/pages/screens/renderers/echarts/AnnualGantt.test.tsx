// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it } from "vitest";
import { getThemeTokens } from "../../screenThemes";
import { ANNUAL_GANTT_HEADERS, buildAnnualGantt } from "./annualGanttModel";
import type { AnnualGanttSettings } from "./annualGanttSettings";
import { AnnualGantt } from "./AnnualGantt";

function source(rows: unknown[][], headers: readonly string[] = ANNUAL_GANTT_HEADERS) {
	return {
		cols: headers.map((name) => ({ name, display_name: name, base_type: "type/Text" })),
		rows,
	};
}

it("reads named columns in any order and keeps blank acceptance months open", () => {
	const result = buildAnnualGantt(source(
		[
			["12月", "ERP 三期", "报表验收", 10],
			[null, "ERP 三期", "补充验收", " 12 月 "],
			["", "PLM 二期", "图档投用", 11],
		],
		["验收月份", "项目", "阶段事项", "开始月份"],
	));
	expect(result.invalidFields).toEqual([]);
	expect(result.rowErrors).toEqual([]);
	expect(result.groups).toEqual([
		{
			name: "ERP 三期",
			tasks: [
				{ row: 0, project: "ERP 三期", name: "报表验收", startMonth: 10, acceptanceMonth: 12 },
				{ row: 1, project: "ERP 三期", name: "补充验收", startMonth: 12, acceptanceMonth: null },
			],
		},
		{
			name: "PLM 二期",
			tasks: [{ row: 2, project: "PLM 二期", name: "图档投用", startMonth: 11, acceptanceMonth: null }],
		},
	]);
});

it("reports invalid month inputs and reversed dates while retaining valid work", () => {
	const result = buildAnnualGantt(source([
		["ERP 三期", "月份超出", 13, ""],
		["ERP 三期", "月份倒序", 5, 4],
		["ERP 三期", "验收无效", 4, "待定"],
		["ERP 三期", "同月验收", 6, 6],
		["", "", "", ""],
	]));
	expect(result.rowErrors).toEqual([
		"第 1 条事项的月份需填写 1–12",
		"第 2 条事项的验收月份早于开始月份",
		"第 3 条事项的月份需填写 1–12",
	]);
	expect(result.groups[0].tasks.map(({ name }) => name)).toEqual(["同月验收"]);
	expect(buildAnnualGantt(source([], ["项目", "阶段事项", "开始月份", "开始月份"])).invalidFields)
		.toEqual(["开始月份", "验收月份"]);
});

it("renders December work, folds child tasks, and shows the matching row information on hover and focus", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const byTask = (name: string) => host.querySelector<HTMLElement>(`[data-annual-gantt-task="${name}"]`);
	const tooltip = () => host.querySelector<HTMLElement>("[role=tooltip]");

	try {
		await act(async () => root.render(
			<AnnualGantt
				cardData={source([
					["ERP 三期", "管理报表验收", 10, 12],
					["ERP 三期", "供应链联调", 12, ""],
					["PLM 二期", "图档投用", 5, 5],
				])}
				theme={getThemeTokens("light")}
				colors={[]}
				width={680}
				height={280}
				settings={{ collapsible: true }}
			/>,
		));
		expect(host.querySelectorAll("[role=columnheader]")).toHaveLength(13);
		expect(host.querySelector("[role=table]")?.getAttribute("aria-label")).toBe("年度建设与验收甘特图");
		expect(host.querySelector(".annual-gantt__months [role=columnheader]:last-child")?.textContent).toBe("12 月");
		expect(host.querySelector(".annual-gantt__controls")).toBeTruthy();
		const accepted = byTask("管理报表验收")!;
		expect(accepted.querySelector<HTMLElement>(".annual-gantt__implementation")?.style.gridColumn).toBe("10 / 12");
		expect(accepted.querySelector<HTMLElement>(".annual-gantt__acceptance")?.style.gridColumn).toBe("12");
		const pending = byTask("供应链联调")!;
		expect(pending.querySelector<HTMLElement>(".annual-gantt__pending")?.style.gridColumn).toBe("12 / 13");
		expect(pending.querySelector(".annual-gantt__acceptance")).toBeNull();
		expect(byTask("图档投用")?.querySelector(".annual-gantt__implementation")).toBeNull();
		await act(async () => accepted.dispatchEvent(new MouseEvent("mouseover", { bubbles: true })));
		expect(tooltip()?.textContent).toContain("管理报表验收项目：ERP 三期开始月份：10 月验收月份：12 月状态：已验收");
		await act(async () => pending.focus());
		expect(tooltip()?.textContent).toContain("供应链联调项目：ERP 三期开始月份：12 月验收月份：未验收状态：进行中");

		const group = host.querySelector<HTMLButtonElement>("button")!;
		expect(group.getAttribute("aria-expanded")).toBe("true");
		await act(async () => group.click());
		expect(group.getAttribute("aria-expanded")).toBe("false");
		expect(byTask("管理报表验收")).toBeNull();
		expect(byTask("供应链联调")).toBeNull();
		expect(byTask("图档投用")).toBeTruthy();
		expect(tooltip()).toBeNull();
		await act(async () => group.click());
		expect(group.getAttribute("aria-expanded")).toBe("true");
		expect(byTask("管理报表验收")).toBeTruthy();
		expect(tooltip()).toBeNull();
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});

it("uses configured fields and scroll dimensions without changing month bindings", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);

	try {
		await act(async () => root.render(
			<AnnualGantt
				cardData={source(
					[
						["设备组", 8, "交付验收", "验收", "ERP 三期", 5],
						["工程组", null, "设备联调", "实施", "PLM 二期", 6],
					],
					["责任组", "验收月份", "阶段事项", "成果类型", "项目", "开始月份"],
				)}
				theme={getThemeTokens("light")}
				colors={["#4169cb", "#217b71"]}
				width={680}
				height={280}
				settings={{
					viewMode: "scroll",
					monthWidth: 110,
					rowHeight: 38,
					barHeight: 14,
					collapsible: true,
					defaultCollapsed: true,
					columns: [
						{ field: "责任组", title: "负责小组", width: 110 },
						{ field: "阶段事项", width: 180 },
						{ field: "成果类型", hidden: true },
					],
					colors: { implementation: "#b0c4de", acceptance: "#2d5ab4", ongoing: "#9d541a" },
					projectColors: { "PLM 二期": "#6138c4" },
					tooltipFields: ["成果类型", "不存在的列"],
				}}
			/>,
		));
		const chart = host.querySelector<HTMLElement>(".annual-gantt")!;
		expect(chart.style.getPropertyValue("--annual-gantt-grid-width")).toBe("1610px");
		expect(chart.style.getPropertyValue("--annual-gantt-frozen-width")).toBe("290px");
		expect(chart.style.getPropertyValue("--annual-gantt-frozen-columns")).toBe("110px 180px");
		expect(chart.style.getPropertyValue("--annual-gantt-row-height")).toBe("38px");
		expect(chart.style.getPropertyValue("--annual-gantt-bar-height")).toBe("14px");
		expect(chart.style.getPropertyValue("--annual-gantt-implementation-color")).toBe("#b0c4de");
		expect(chart.style.getPropertyValue("--annual-gantt-implementation-opacity")).toBe("1");
		expect(chart.style.getPropertyValue("--annual-gantt-acceptance-color")).toBe("#2d5ab4");
		expect(chart.style.getPropertyValue("--annual-gantt-ongoing-color")).toBe("#9d541a");
		expect(Array.from(host.querySelectorAll(".annual-gantt__header [role=columnheader]"))
			.slice(0, 3).map((item) => item.textContent))
			.toEqual(["负责小组", "阶段事项", "1 月"]);
		expect(host.querySelectorAll(".annual-gantt__task")).toHaveLength(0);

		const [expand, collapse] = host.querySelectorAll<HTMLButtonElement>(".annual-gantt__controls button");
		expect(expand.disabled).toBe(false);
		expect(collapse.disabled).toBe(true);
		await act(async () => expand.click());
		const accepted = host.querySelector<HTMLElement>('[data-annual-gantt-task="交付验收"]')!;
		const pending = host.querySelector<HTMLElement>('[data-annual-gantt-task="设备联调"]')!;
		expect(Array.from(accepted.querySelectorAll(".annual-gantt__frozen .annual-gantt__label")).map((item) => item.textContent))
			.toEqual(["设备组", "交付验收"]);
		expect(accepted.querySelector<HTMLElement>(".annual-gantt__acceptance")?.style.gridColumn).toBe("8");
		expect(pending.closest<HTMLElement>("[role=rowgroup]")?.style.getPropertyValue("--annual-gantt-group")).toBe("#6138c4");
		expect(pending.querySelector<HTMLElement>(".annual-gantt__pending")?.style.gridColumn).toBe("6 / 13");
		await act(async () => pending.focus());
		expect(host.querySelector("[role=tooltip]")?.textContent)
			.toContain("设备联调项目：PLM 二期开始月份：6 月验收月份：未验收状态：进行中成果类型：实施");
		expect(host.querySelector("[role=tooltip]")?.textContent).not.toContain("不存在的列");
		await act(async () => collapse.click());
		expect(host.querySelectorAll(".annual-gantt__task")).toHaveLength(0);
		expect(host.querySelector("[role=tooltip]")).toBeNull();
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});

it("sizes left labels and month headings independently and gives larger text room", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const cardData = source([["ERP 三期", "流程验收", 10, 12]]);
	const render = (settings?: AnnualGanttSettings) => act(async () => root.render(
		<AnnualGantt cardData={cardData} theme={getThemeTokens("light")} colors={[]} width={680} height={370} settings={settings} />,
	));
	const chartStyle = () => host.querySelector<HTMLElement>(".annual-gantt")!.style;
	const size = (area: string) => chartStyle().getPropertyValue(`--annual-gantt-${area}`);

	try {
		await render();
		expect(chartStyle().fontSize).toBe("12px");
		expect(size("task-font-size")).toBe("");
		expect(size("month-font-size")).toBe("");
		expect(size("header-height")).toBe("26px");
		expect(size("min-width")).toBe("460px");

		await render({ taskFontSize: 16, rowHeight: 21 });
		expect(size("task-font-size")).toBe("16px");
		expect(size("month-font-size")).toBe("");
		expect(size("row-height")).toBe("21px");

		await render({ monthFontSize: 18 });
		expect(size("task-font-size")).toBe("");
		expect(size("month-font-size")).toBe("18px");
		expect(size("row-height")).toBe("20px");

		await render({ taskFontSize: 32, monthFontSize: 32, viewMode: "scroll", monthWidth: 48, rowHeight: 20, barHeight: 14 });
		expect(chartStyle().fontSize).toBe("12px");
		expect(size("header-height")).toBe("41px");
		expect(size("row-height")).toBe("39px");
		expect(size("bar-height")).toBe("14px");
		expect(size("grid-width")).toBe("1204px");
		expect(host.querySelector<HTMLElement>(".annual-gantt__acceptance")?.style.gridColumn).toBe("12");
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});

it("shows all tasks until folding is enabled and resets it when the switch changes", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const cardData = source([
		["ERP 三期", "流程验收", 10, 12],
		["PLM 二期", "图档投用", 6, ""],
	]);
	const render = (settings?: AnnualGanttSettings) => act(async () => root.render(
		<AnnualGantt cardData={cardData} theme={getThemeTokens("light")} colors={[]} width={680} height={280} settings={settings} />,
	));
	const tasks = () => host.querySelectorAll<HTMLElement>(".annual-gantt__task");
	const group = () => host.querySelector<HTMLButtonElement>(".annual-gantt__group button");

	try {
		await render();
		expect(tasks()).toHaveLength(2);
		expect(host.querySelectorAll(".annual-gantt__group-label")).toHaveLength(2);
		expect(group()).toBeNull();
		expect(host.querySelector(".annual-gantt__group-caret, .annual-gantt__controls")).toBeNull();

		await render({ collapsible: true, defaultCollapsed: true });
		expect(tasks()).toHaveLength(0);
		expect(group()?.getAttribute("aria-expanded")).toBe("false");
		await act(async () => group()?.click());
		expect(tasks()).toHaveLength(1);
		await act(async () => tasks()[0].focus());
		expect(host.querySelector("[role=tooltip]")).toBeTruthy();

		await render({ collapsible: false, defaultCollapsed: true });
		expect(tasks()).toHaveLength(2);
		expect(group()).toBeNull();
		expect(host.querySelector(".annual-gantt__controls, [role=tooltip]")).toBeNull();

		await render({ collapsible: true, defaultCollapsed: true });
		expect(tasks()).toHaveLength(0);
		expect(group()?.getAttribute("aria-expanded")).toBe("false");
		await render({ collapsible: true });
		expect(tasks()).toHaveLength(2);
		expect(group()?.getAttribute("aria-expanded")).toBe("true");
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});

it("applies custom labels and field roles, clips bars to the viewport and reporting month, and respects visibility switches", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const cardData = source([
		["ERP 三期", "已交付", 2, 5],
		["ERP 三期", "交付中", 6, ""],
		["ERP 三期", "截止月之后启动", 8, ""],
		["PLM 二期", "区间外完成", 2, 10],
	], ["系统", "可交付项", "启动月", "完成月"]);
	const settings: AnnualGanttSettings = {
		fields: { project: "系统", task: "可交付项", start: "启动月", acceptance: "完成月" },
		labels: {
			acceptance: "完成", ongoing: "开展中", completed: "已完成", missingAcceptance: "待确认",
			leftHeader: "系统 / 可交付项", project: "系统", start: "启动月", acceptanceMonth: "完成月",
			status: "进展", countUnit: "条", monthSuffix: "月度", expandAll: "展开项目", reportCutoff: "报表截至",
		},
		startMonth: 4, endMonth: 9, reportMonth: 7,
		collapsible: true, legendFontSize: 15, tooltipFontSize: 16, ongoingFontSize: 13,
		barRadius: 0, implementationOpacity: 0, colors: { grid: "#bbb", tooltip: "#ffc" },
	};
	const render = (current: AnnualGanttSettings) => act(async () => root.render(
		<AnnualGantt cardData={cardData} theme={getThemeTokens("light")} colors={[]} width={680} height={280} settings={current} />,
	));
	const task = (name: string) => host.querySelector<HTMLElement>(`[data-annual-gantt-task='${name}']`)!;
	const acceptanceBar = (name: string) => task(name).querySelector<HTMLElement>(".annual-gantt__acceptance");
	const pendingBar = (name: string) => task(name).querySelector<HTMLElement>(".annual-gantt__pending");
	const chartStyle = () => host.querySelector<HTMLElement>(".annual-gantt")!.style;

	try {
		await render(settings);
		expect(Array.from(host.querySelectorAll("[role=columnheader]"), (cell) => cell.textContent))
			.toEqual(["系统 / 可交付项", "4 月度", "5 月度", "6 月度", "7 月度", "8 月度", "9 月度"]);
		expect(host.querySelector(".annual-gantt__legend-labels")?.textContent).toBe("实施完成开展中（报表截至 7 月度）");
		expect(host.querySelector(".annual-gantt__group-count")?.textContent).toBe("3 条");
		expect(host.querySelector(".annual-gantt__group-status")?.textContent).toBe("已完成 1 · 开展中 2");
		expect(host.querySelector(".annual-gantt__controls button")?.textContent).toBe("展开项目");
		expect(task("已交付").querySelector<HTMLElement>(".annual-gantt__implementation")?.style.gridColumn).toBe("1 / 2");
		expect(acceptanceBar("已交付")?.style.gridColumn).toBe("2");
		expect(acceptanceBar("区间外完成")).toBeNull();
		expect(task("区间外完成").querySelector<HTMLElement>(".annual-gantt__implementation")?.style.gridColumn).toBe("1 / 7");
		expect(pendingBar("交付中")?.style.gridColumn).toBe("3 / 5");
		expect(pendingBar("交付中")?.textContent).toBe("开展中");
		expect(pendingBar("截止月之后启动")).toBeNull();
		await act(async () => task("交付中").focus());
		expect(host.querySelector("[role=tooltip]")?.textContent).toBe("交付中系统：ERP 三期启动月：6 月度完成月：待确认进展：开展中");
		expect(chartStyle().getPropertyValue("--annual-gantt-month-count")).toBe("6");
		expect(chartStyle().getPropertyValue("--annual-gantt-implementation-opacity")).toBe("0");
		expect(chartStyle().getPropertyValue("--annual-gantt-bar-radius")).toBe("0px");
		expect(chartStyle().getPropertyValue("--annual-gantt-tooltip-font-size")).toBe("16px");

		await render({ ...settings, showReportCutoff: false });
		expect(host.querySelector(".annual-gantt__legend-labels")?.textContent).toBe("实施完成开展中");
		expect(pendingBar("交付中")?.style.gridColumn).toBe("3 / 5");

		await render({
			...settings,
			columns: [{ field: "阶段事项", title: "交付事项" }, { field: "系统" }],
			showLegend: false, showGroupCounts: false, showGroupStatus: false, showTooltip: false,
			showOngoingLabel: false, showGridLines: false, showFoldControls: false, freezeColumns: false, freezeHeader: false,
		});
		expect(host.querySelector(".annual-gantt__legend, [role=tooltip]")).toBeNull();
		expect(host.querySelector("[role=columnheader]")?.textContent).toBe("交付事项");
		expect(task("交付中").querySelector("[role=rowheader]")?.textContent).toBe("交付中");
		expect(host.querySelector(".annual-gantt__group-label .annual-gantt__group-count")).toBeNull();
		expect(host.querySelector(".annual-gantt__group-status")?.textContent).toBe("");
		expect(task("交付中").getAttribute("tabindex")).toBeNull();
		expect(pendingBar("交付中")?.textContent).toBe("");
		expect(chartStyle().getPropertyValue("--annual-gantt-grid-line")).toBe("transparent");
		expect(chartStyle().getPropertyValue("--annual-gantt-frozen-position")).toBe("relative");
		expect(chartStyle().getPropertyValue("--annual-gantt-header-position")).toBe("relative");
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});

it("shows consecutive months across years and clips ongoing work at the selected reporting month", async () => {
	globalThis.IS_REACT_ACT_ENVIRONMENT = true;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const cardData = source([
		["ERP 三期", "跨年交付", "2026-11", "2027-02"],
		["ERP 三期", "持续实施", "2026-12", ""],
		["ERP 三期", "截止月之后启动", "2027-02", ""],
	]);
	const render = (settings: AnnualGanttSettings) => act(async () => root.render(
		<AnnualGantt cardData={cardData} theme={getThemeTokens("light")} colors={[]} width={320} height={250} settings={settings} />,
	));
	const monthLabels = () => Array.from(host.querySelectorAll(".annual-gantt__months [role=columnheader]"), (cell) => cell.textContent);
	const task = (name: string) => host.querySelector<HTMLElement>(`[data-annual-gantt-task='${name}']`)!;
	const bar = (name: string, kind: string) => task(name).querySelector<HTMLElement>(`.annual-gantt__${kind}`);

	try {
		await render({ periodMode: "year-month", labels: { acceptance: "完成" } });
		expect(monthLabels()).toEqual(["2026-11", "2026-12", "2027-01", "2027-02"]);
		expect(bar("跨年交付", "implementation")?.style.gridColumn).toBe("1 / 4");
		expect(bar("跨年交付", "acceptance")?.style.gridColumn).toBe("4");
		const style = host.querySelector<HTMLElement>(".annual-gantt")!.style;
		expect(Number.parseFloat(style.getPropertyValue("--annual-gantt-min-width"))).toBeGreaterThan(320);
		await act(async () => task("跨年交付").focus());
		expect(host.querySelector("[role=tooltip]")?.textContent).toContain("开始月份：2026-11完成月份：2027-02状态：已完成");

		await render({ periodMode: "year-month", startYearMonth: "2026-12", endYearMonth: "2027-03", reportYearMonth: "2027-01" });
		expect(monthLabels()).toEqual(["2026-12", "2027-01", "2027-02", "2027-03"]);
		expect(bar("跨年交付", "implementation")?.style.gridColumn).toBe("1 / 3");
		expect(bar("跨年交付", "acceptance")?.style.gridColumn).toBe("3");
		expect(bar("持续实施", "pending")?.style.gridColumn).toBe("1 / 3");
		expect(bar("截止月之后启动", "pending")).toBeNull();
		expect(host.querySelector(".annual-gantt__legend-labels")?.textContent).toContain("统计截至 2027-01");
		await render({ periodMode: "year-month", showLegend: false });
		expect(host.querySelector(".annual-gantt__legend")).toBeNull();
		expect(host.querySelector(".annual-gantt__group-status")?.textContent).toBe("已验收 1 · 进行中 2");

		await render({ periodMode: "year-month", startYearMonth: "2027-02", endYearMonth: "2026-12" });
		expect(host.querySelector("[role=alert]")?.textContent).toContain("结束");
		expect(monthLabels()).toHaveLength(0);
	} finally {
		await act(async () => root.unmount());
		host.remove();
	}
});
