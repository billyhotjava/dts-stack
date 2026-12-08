// @vitest-environment jsdom
import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, expect, it, vi } from "vitest";
import { ProjectGanttBoard } from "./ProjectGanttBoard";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";
import { resolveGanttViewOptions } from "./projectGanttBoard.helpers";
vi.mock("../utils/useEquipmentDay", async (original) => ({ ...(await original<typeof import("../utils/useEquipmentDay")>()), useEquipmentDay: () => ({ now: new Date(2026, 9, 27, 12).getTime() }) }));
Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});
const project = (name: string, count = 2, risk = 0, delay = 0) => ({
	name,
	manager: "项目负责人",
	responsibleDept: "研发部",
	plannedDeliveryDate: "2026-12-31",
	kpi: { completionRate: 50, highRiskCount: risk, delayDays: delay },
	subprojects: [
		{
			name: "原子项目",
			tasks: Array.from({ length: count }, (_, i) => ({ name: "项目任务", planDate: i ? "2026-12-31" : "2026-01-01" })),
		},
	],
});

it.each([true, false])("keeps original project overview and empty states (dark=%s)", (dark) => {
	const html = renderToStaticMarkup(
		<ProjectGanttBoard
			renderMode="hierarchical"
			dark={dark}
			majorProjects={[project("原项目A", 2, 1), project("原项目B", 1, 0, 5), project("原项目C", 1)]}
		/>,
	);
	expect(html).toContain("重大项目");
	expect(html).toContain("原项目A");
	expect(html).toContain("子项目");
	expect(html).toContain("甘特条颜色说明");
	expect(html).toContain("overflow-x:scroll");
	expect(html).not.toContain("data-equipment-id");
	expect(renderToStaticMarkup(<ProjectGanttBoard renderMode="hierarchical" majorProjects={[]} />)).toContain(
		"暂无重大项目",
	);
	expect(
		renderToStaticMarkup(
			<ProjectGanttBoard renderMode="hierarchical" majorProjects={[{ name: "没有日期的项目", subprojects: [] }]} />,
		),
	).toContain("缺少计划日期");
});

it("keeps medium project ranges and original row keyboard/click behavior", async () => {
	const p = project("项目交互");
	p.subprojects[0].tasks[1].planDate = "2026-01-16";
	const click = vi.fn();
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(
				<ProjectGanttBoard renderMode="hierarchical" majorProjects={[p]} onProjectClick={click} defaultZoom="month" />,
			),
		);
		const row = host.querySelector<HTMLElement>('[role="button"]')!;
		await act(async () => {
			row.dispatchEvent(new MouseEvent("mouseover", { bubbles: true }));
			row.dispatchEvent(new MouseEvent("mouseout", { bubbles: true }));
			row.click();
			row.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
		});
		expect(click).toHaveBeenCalledTimes(2);
	} finally {
		await act(async () => root.unmount());
	}
});

it("supports expand all, collapse all, time zoom and equipment keyboard details", async () => {
	const cardData = {
		cols: [
			"device_no",
			"parent_device_no",
			"device_name",
			"milestone_label",
			"plan_start_date",
			"plan_finish_date",
		].map((name) => ({ name })),
		rows: [
			["R", null, "设备总类", "采购", "2026-01-01", "2026-12-31"],
			["L", "R", "设备子件", "采购", "2026-01-01", "2026-02-01"],
		],
	} as never;
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const button = (text: string) => [...host.querySelectorAll("button")].find((b) => b.textContent === text)!;
	try {
		await act(async () =>
			root.render(<BoardHierarchicalGanttWithModal hierarchyMode="equipment" cardData={cardData} />),
		);
		await act(async () => button("全部收起").click());
		expect(host.querySelector('[data-equipment-id="L"]')).toBeNull();
		await act(async () => button("全部展开").click());
		expect(host.querySelector('[data-equipment-id="L"]')).not.toBeNull();
		for (const zoom of ["日", "周", "月", "季度"]) await act(async () => button(zoom).click());
		const leaf = host.querySelector<HTMLElement>('[data-equipment-id="L"]')!;
		await act(async () => {
			leaf.dispatchEvent(new MouseEvent("mouseover", { bubbles: true }));
			leaf.dispatchEvent(new MouseEvent("mouseout", { bubbles: true }));
			leaf.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
		});
		expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("设备子件");
		await act(async () => window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" })));
		expect(document.querySelector(".pgm-modal-window")).toBeNull();
	} finally {
		await act(async () => root.unmount());
	}
});

it("keeps the existing flat task board and its task-detail callback", async () => {
	const click = vi.fn();
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () =>
			root.render(
				<ProjectGanttBoard
					tasks={[
						{
							name: "原任务",
							planDate: "2026-01-01",
							planEndDate: "2026-12-31",
							actualStartDate: "2026-01-01",
							actualDate: "2026-06-01",
						},
					]}
					onTaskClick={click}
				/>,
			),
		);
		expect(host.textContent).toContain("原任务");
		expect(host.textContent).toContain("实际");
		expect(host.querySelector("[data-equipment-id]")).toBeNull();
		expect(host.querySelector('[aria-label="甘特条颜色说明"]')).toBeNull();
		const task = host.querySelector<HTMLElement>('[role="button"][tabindex="0"]');
		expect(task).not.toBeNull();
		await act(async () => task!.click());
		expect(click).toHaveBeenCalledTimes(1);
	} finally {
		await act(async () => root.unmount());
	}
});

it("lets a project screen rename, hide and size the left-grid columns and change the wording", () => {
	const header = () => document.querySelector(".z-30");
	const headerTexts = () => [...(header()?.children ?? [])].map((cell) => cell.textContent);
	const subprojectMentions = () => (document.body.textContent ?? "").split("子项目").length - 1;
	document.body.innerHTML = renderToStaticMarkup(
		<ProjectGanttBoard renderMode="hierarchical" majorProjects={[project("原项目A")]} />,
	);
	expect(headerTexts()).toEqual(["重大项目", "责任科室 / 经理", "完成率", "交付日期"]);
	expect(header()?.getAttribute("style")).toContain("grid-template-columns:1.5fr 1fr 0.7fr 0.8fr");
	expect(document.body.textContent).toContain("1 个重大项目");
	expect(subprojectMentions()).toBe(2);

	document.body.innerHTML = renderToStaticMarkup(
		<ProjectGanttBoard
			renderMode="hierarchical"
			majorProjects={[project("原项目A")]}
			viewOptions={resolveGanttViewOptions({
				ganttNameHeader: "项目",
				ganttHideUnitColumn: true,
				ganttRateColumnWidth: 90,
				ganttHideDateRange: true,
				ganttBarLabel: "none",
			})}
		/>,
	);
	expect(headerTexts()).toEqual(["项目", "完成率", "交付日期"]);
	expect(header()?.getAttribute("style")).toContain("grid-template-columns:1.5fr 90px 0.8fr");
	expect(document.body.textContent).not.toContain("个重大项目");
	expect(subprojectMentions()).toBe(1);
	expect(
		renderToStaticMarkup(
			<ProjectGanttBoard
				renderMode="hierarchical"
				majorProjects={[]}
				viewOptions={resolveGanttViewOptions({ ganttEmptyText: "暂无项目数据" })}
			/>,
		),
	).toContain("暂无项目数据");
});

it("applies the S10DC-216 timeline and task-column sizes only when the screen sets them", () => {
	const render = (styleOptions?: Record<string, number>) => {
		document.body.innerHTML = renderToStaticMarkup(
			<ProjectGanttBoard
				renderMode="hierarchical"
				majorProjects={[project("字号项目")]}
				defaultZoom="month"
				styleOptions={styleOptions}
			/>,
		);
		const style = (element: Element | null | undefined) => element?.getAttribute("style") ?? "";
		const row = document.querySelector('[role="button"], .flex[style*="height:64px"]');
		return {
			tick: style(document.querySelector("span.select-none")),
			header: style(document.querySelector(".sticky.z-30")),
			name: style(document.querySelector("strong")),
			sideTexts: [...(row?.querySelectorAll(":scope > div > span") ?? [])].map(style),
			bar: style(document.querySelector(".rounded-full.absolute")),
		};
	};

	const builtIn = render();
	expect(builtIn.tick).not.toContain("font-size");
	expect(builtIn.header).not.toContain("font-size");
	expect(builtIn.name).not.toContain("font-size");

	const sized = render({ axisFontSize: 17, labelFontSize: 17, fontScale: 1.5 });
	expect(sized.tick).toContain("font-size:17px");
	expect(sized.header).toContain("font-size:17px");
	expect(sized.name).toContain("font-size:17px");
	expect(sized.sideTexts.length).toBeGreaterThan(0);
	for (const text of sized.sideTexts) expect(text).toContain("font-size:17px");
	// Bar text is not part of the axis or task column and keeps following the scale (12px x 1.5).
	expect(sized.bar).toContain("font-size:18px");
});

it("renders flat gantt swimlane bars for ranged tasks, keeps horizontal scroll inside maxHeight, and avoids clipping leading quarter tick", () => {
	const html = renderToStaticMarkup(
		<ProjectGanttBoard
			maxHeight={496}
			defaultZoom="quarter"
			styleOptions={{ axisFontSize: 14, labelFontSize: 14 }}
			tasks={[
				{
					id: "t-1",
					name: "主数据同源治理验收",
					type: "里程碑节点",
					planStartDate: "2026-01-10",
					planEndDate: "2026-03-20",
					actualStartDate: "2026-01-10",
					actualDate: "2026-03-15",
					delayDays: -5,
					owner: "主数据治理岗",
					majorProjectName: "ERP 三期",
				},
				{
					id: "t-2",
					name: "年度收官验收",
					type: "建设任务",
					planStartDate: "2026-09-05",
					planEndDate: "2026-12-18",
					actualStartDate: "2026-09-05",
					actualDate: "2026-12-16",
					delayDays: -2,
					owner: "业财集成岗",
					majorProjectName: "ERP 三期",
				},
			]}
		/>,
	);
	expect(html).toContain("height:496px");
	expect(html).toContain("overflow-x:scroll");
	expect(html).toContain("2026 Q1");
	// Leading quarter label must not be positioned at negative left behind the sticky left grid.
	expect(html).not.toMatch(/left:-\d/);
	// Multi-day ranged tasks render swimlane bars (not diamond milestones) and negative delay stays blue (normal).
	expect(html).not.toContain("rotate(45deg)");
	expect(html).toContain("linear-gradient(90deg, #2f8cff, #1c74ff)");
});
