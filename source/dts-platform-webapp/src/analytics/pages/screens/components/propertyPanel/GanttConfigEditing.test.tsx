// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import type { ScreenComponent } from "../../types";
import { renderComponentConfigSection } from "./ComponentConfigSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

let root: Root | undefined;
afterEach(async () => {
	const mounted = root;
	root = undefined;
	if (mounted) await act(async () => mounted.unmount());
	vi.unstubAllGlobals();
	document.body.innerHTML = "";
});

it("edits the hierarchical gantt toolbar and detail legend from the style tab", async () => {
	vi.stubGlobal("matchMedia", () => ({
		matches: false,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	}));
	let component: ScreenComponent = {
		id: "gantt",
		type: "gantt-chart",
		name: "设备采购层级甘特",
		x: 0,
		y: 0,
		width: 1816,
		height: 426,
		zIndex: 1,
		locked: false,
		visible: true,
		config: { renderMode: "board-hierarchical", detailLegend: ["plan", "today"] },
	};
	const container = document.createElement("div");
	document.body.appendChild(container);
	const mounted = createRoot(container);
	root = mounted;
	const render = () =>
		mounted.render(
			renderComponentConfigSection({
				selectedComponent: component,
				hideGroups: ["advanced"],
				updateComponent: (_id, updates) => {
					component = { ...component, ...(typeof updates === "function" ? updates(component) : updates) };
					render();
				},
				isSectionCollapsed: () => false,
				toggleSection: () => undefined,
			}),
		);
	await act(async () => render());
	const header = (label: string) =>
		Array.from(container.querySelectorAll<HTMLElement>(".ant-collapse-header")).find((element) =>
			element.textContent?.includes(label),
		);
	for (const label of ["工具栏", "左侧表格", "文字", "明细弹窗"]) expect(header(label), label).toBeDefined();
	expect(container.querySelector('input[aria-label="项目与事项字号"]')).toBeNull();
	expect(container.querySelector('input[aria-label="月份表头字号"]')).toBeNull();

	await act(async () => header("明细弹窗")?.click());
	const tags = Array.from(container.querySelectorAll(".ant-select-selection-item")).map((tag) => tag.textContent);
	expect(tags).toEqual(expect.arrayContaining(["计划", "今日"]));

	await act(async () => header("工具栏")?.click());
	const label = Array.from(container.querySelectorAll("span")).find((span) => span.textContent === "隐藏时间粒度");
	expect(label).toBeDefined();
	await act(async () => label?.parentElement?.querySelector<HTMLElement>(".ant-switch")?.click());
	expect(component.config).toMatchObject({ ganttHideZoom: true, detailLegend: ["plan", "today"] });
});

it("persists named annual gantt columns, bars, and display settings through the property panel", async () => {
	vi.stubGlobal("matchMedia", () => ({
		matches: false,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	}));
	const header = ["项目", "阶段事项", "开始月份", "验收月份", "成果类型", "完成月", "任务说明"];
	const data = [["ERP", "阶段一", 2, 5, "成果交付", 6, "确认接口"]];
	let component: ScreenComponent = {
		id: "annual-gantt",
		type: "gantt-chart",
		name: "年度里程碑",
		x: 0,
		y: 0,
		width: 1816,
		height: 426,
		zIndex: 1,
		locked: false,
		visible: true,
		config: {
			renderMode: "annual-month",
			header,
			data,
		},
	};
	const container = document.createElement("div");
	document.body.appendChild(container);
	const mounted = createRoot(container);
	root = mounted;
	const render = () =>
		mounted.render(
			renderComponentConfigSection({
				selectedComponent: component,
				hideGroups: ["advanced"],
				updateComponent: (_id, updates) => {
					component = { ...component, ...(typeof updates === "function" ? updates(component) : updates) };
					render();
				},
				isSectionCollapsed: () => false,
				toggleSection: () => undefined,
			}),
		);
	await act(async () => render());

	const settings = container.querySelector<HTMLElement>('[data-testid="annual-gantt-settings"]')!;
	const taskFont = settings.querySelector<HTMLInputElement>('input[aria-label="项目与事项字号"]')!;
	const monthFont = settings.querySelector<HTMLInputElement>('input[aria-label="月份表头字号"]')!;
	expect(taskFont.placeholder).toBe("自动");
	expect(monthFont.placeholder).toBe("自动");
	const enterNumber = async (input: HTMLInputElement, value: string) => {
		await act(async () => {
			input.focus();
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await act(async () => input.blur());
	};
	await enterNumber(taskFont, "18");
	await enterNumber(monthFont, "22");
	expect(component.config.annualGantt).toMatchObject({ taskFontSize: 18, monthFontSize: 22 });
	await enterNumber(taskFont, "");
	expect(taskFont.value).toBe("");
	expect(monthFont.value).toBe("22");
	expect(component.config.annualGantt).toMatchObject({ taskFontSize: undefined, monthFontSize: 22 });

	const foldOption = (label: string) =>
		Array.from(settings.querySelectorAll<HTMLLabelElement>('section[aria-label="提示与折叠"] > label'))
			.find((item) => item.textContent?.trim() === label)!
			.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
	const foldToggle = foldOption("允许折叠");
	const defaultFold = foldOption("默认全部收起");
	expect(foldToggle.checked).toBe(false);
	expect(defaultFold.disabled).toBe(true);
	await act(async () => foldToggle.click());
	expect(defaultFold.disabled).toBe(false);
	await act(async () => defaultFold.click());
	await act(async () => foldToggle.click());
	expect(foldToggle.checked).toBe(false);
	expect(defaultFold.disabled).toBe(true);
	expect(defaultFold.checked).toBe(true);

	const choose = async (label: string, value: string) => {
		const select = settings.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`)!;
		await act(async () => {
			select.value = value;
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
	};
	await choose("时间轴宽度", "scroll");
	expect(settings.querySelector('input[aria-label="月宽"]')).toBeTruthy();
	await choose("添加左侧列", "成果类型");

	const extraColumn = settings.querySelector<HTMLElement>('[data-annual-gantt-column="成果类型"]')!;
	await act(async () => extraColumn.querySelector<HTMLButtonElement>('button[aria-label="上移"]')!.click());
	await act(async () => extraColumn.querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	await act(async () => settings.querySelector<HTMLInputElement>('fieldset input[type="checkbox"]')!.click());

	const color = settings.querySelector<HTMLInputElement>('input[aria-label="验收条色"]')!;
	await act(async () => {
		color.focus();
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(color, "#2461C1");
		color.dispatchEvent(new Event("input", { bubbles: true }));
	});
	await act(async () => color.blur());
	await act(async () => foldToggle.click());
	expect(defaultFold.disabled).toBe(false);
	expect(defaultFold.checked).toBe(true);
	const enterText = async (label: string, value: string) => {
		const input = settings.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!;
		await act(async () => {
			input.focus();
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, value);
			input.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await act(async () => input.blur());
	};
	await enterText("验收图例文字", "已 完成");
	await enterNumber(
		settings.querySelector<HTMLInputElement>('[data-annual-gantt-column="阶段事项"] input[aria-label="列宽"]')!,
		"180",
	);
	const openSection = (title: string) => {
		const section = Array.from(settings.querySelectorAll("details")).find(
			(item) => item.querySelector("summary")?.textContent === title,
		)!;
		section.open = true;
	};
	openSection("字段对应");
	await enterText("验收或完成月份字段", "开始月份");
	expect(settings.querySelector('[role="alert"]')?.textContent).toContain("该字段已用于其他列");
	await enterText("事项字段", "任务说明");
	await enterText("验收或完成月份字段", "完成月");
	expect(settings.querySelector('[role="alert"]')).toBeNull();
	openSection("时间范围");
	const reportMonth = settings.querySelector<HTMLInputElement>('input[aria-label="统计截至月"]')!;
	await enterNumber(reportMonth, "9");
	const legend = Array.from(settings.querySelectorAll("label"))
		.find((label) => label.textContent?.trim() === "显示图例")!
		.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
	await act(async () => legend.click());
	expect(component.config).toMatchObject({
		header,
		data,
		annualGantt: {
			collapsible: true,
			defaultCollapsed: true,
			viewMode: "scroll",
			monthFontSize: 22,
			reportMonth: 9,
			fields: { task: "任务说明", acceptance: "完成月" },
			labels: { acceptance: "已 完成" },
			showLegend: false,
			columns: [
				{ field: "成果类型", hidden: true },
				{ field: "任务说明", width: 180 },
			],
			tooltipFields: ["成果类型"],
			colors: { acceptance: "#2461C1" },
		},
	});
	await choose("周期模式", "year-month");
	expect(settings.querySelector('input[aria-label="统计截至月"]')).toBeNull();
	await enterText("显示起始年月", "2026-11");
	await enterText("显示结束年月", "2027-02");
	await enterText("统计截至年月", "2027-01");
	await enterText("显示结束年月", "2027-13");
	expect(settings.querySelector('[role="alert"]')?.textContent).toContain("YYYY-MM");
	expect(component.config.annualGantt).toMatchObject({
		periodMode: "year-month",
		startYearMonth: "2026-11",
		endYearMonth: "2027-02",
		reportYearMonth: "2027-01",
		reportMonth: 9,
	});
	expect(component.config.header).toBe(header);
	expect(component.config.data).toBe(data);
	await choose("周期模式", "month");
	expect(settings.querySelector<HTMLInputElement>('input[aria-label="统计截至月"]')?.value).toBe("9");
	await choose("周期模式", "year-month");
	expect(settings.querySelector<HTMLInputElement>('input[aria-label="显示结束年月"]')?.value).toBe("2027-02");
});
