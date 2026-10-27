// @vitest-environment jsdom
import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, expect, it, vi } from "vitest";
import { defaultEquipmentFullGrid, EquipmentDateTrack } from "./EquipmentGanttDates";
import { equipmentDateValue, resolveEquipmentTaskDates } from "./equipmentGanttDates.helpers";
import { buildTimeScale } from "./GanttTimeline";
import { BoardHierarchicalGanttWithModal } from "./ProjectDetailGanttModal";
import { ProjectGanttBoard } from "./ProjectGanttBoard";


vi.mock("../utils/useEquipmentDay", async (original) => ({ ...(await original<typeof import("../utils/useEquipmentDay")>()), useEquipmentDay: () => ({ now: new Date(2026, 9, 18, 12).getTime() }) }));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
const today = new Date(2026, 9, 18, 17).getTime();
afterEach(() => {
	vi.restoreAllMocks();
	document.body.innerHTML = "";
});

it.each([
	["2026-10-18", "按期", 0],
	["2026-10-20", "延期2天", 2],
	["2026-10-15", "提前3天", -3],
])("compares completion calendar dates (%s)", (actual, label, deviation) => {
	const dates = resolveEquipmentTaskDates({ planEndDate: "2026-10-18", actualDate: actual }, today);
	expect(dates.deviationLabel).toBe(label);
	expect(dates.deviation).toBe(deviation);
});

it.each([
	["2026-10-17", "已逾期", "逾期1天"],
	["2026-10-18", "未完成", "—"],
	["2026-10-19", "未完成", "—"],
])("does not infer execution from an absent completion date (%s)", (finish, label, deviation) => {
	const dates = resolveEquipmentTaskDates({ planEndDate: finish }, today);
	expect(dates.actualLabel).toBe(label);
	expect(dates.deviationLabel).toBe(deviation);
});

it("rejects invalid dates and avoids inventing a missing finish or a negative planned interval", () => {
	expect(equipmentDateValue("2026-02-30")).toBeNull();
	expect(equipmentDateValue("bad-date")).toBeNull();
	expect(resolveEquipmentTaskDates({ actualDate: "2026-02-30" }, today).actualLabel).toBe("日期无效");
	expect(resolveEquipmentTaskDates({ planStartDate: "2026-03-01" }, today).finish).toBeNull();
	expect(resolveEquipmentTaskDates({ planStartDate: "2026-03-31", planEndDate: "2026-03-01" }, today).invalidPlan).toBe(
		true,
	);
});

it.each(["day", "week", "month", "quarter"] as const)("places all three markers on their dates at %s zoom", (zoom) => {
	const task = {
		planStartDate: "2026-03-01",
		planEndDate: "2026-03-31",
		actualDate: "2026-04-12",
		actualStartDate: "2026-03-02",
	};
	const scale = buildTimeScale([Date.parse(task.planStartDate), Date.parse(task.actualDate)], zoom)!;
	document.body.innerHTML = renderToStaticMarkup(<EquipmentDateTrack task={task} scale={scale} />);
	for (const [kind, date] of [
		["plan-start", task.planStartDate],
		["plan-finish", task.planEndDate],
		["actual-finish", task.actualDate],
	]) {
		const marker = document.querySelector<HTMLElement>(`[data-equipment-date="${kind}"]`)!;
		expect(marker.dataset.date).toBe(date);
		expect(Number.parseFloat(marker.getAttribute("style")!.match(/(?:^|;)left:([^;]+)/)![1])).toBeCloseTo(
			scale.toPx(Date.parse(date)),
		);
	}
	expect(document.querySelector('[data-equipment-date="actual-finish"]')?.getAttribute("title")).toContain("延期12天");
});

it("draws no actual marker for unfinished nodes or interval for a missing/reversed plan", () => {
	const scale = buildTimeScale([Date.parse("2026-01-01"), Date.parse("2026-12-31")], "month")!;
	for (const task of [{ planEndDate: "2026-03-31" }, { planStartDate: "2026-04-01", planEndDate: "2026-03-31" }]) {
		document.body.innerHTML = renderToStaticMarkup(<EquipmentDateTrack task={task} scale={scale} highlighted />);
		expect(document.querySelector('[data-equipment-date="plan-range"]')).toBeNull();
		expect(document.querySelector('[data-equipment-date="actual-finish"]')).toBeNull();
		expect(document.querySelector('[data-equipment-date="plan-finish"]')?.getAttribute("style")).toContain(
			"box-shadow",
		);
	}
});

it("uses equipment completion graphics for procurement milestones and ignores inferred actual starts/baselines", () => {
	vi.spyOn(Date, "now").mockReturnValue(today);
	document.body.innerHTML = renderToStaticMarkup(
		<ProjectGanttBoard
			hierarchyMode="equipment"
			tasks={[
				{
					name: "发布公示",
					type: "里程碑节点",
					planStartDate: "2026-03-01",
					planEndDate: "2026-03-31",
					actualDate: "2026-04-12",
					actualStartDate: "2025-01-01",
					baselineStartDate: "2024-01-01",
				},
			]}
		/>,
	);
	expect(document.querySelector('[data-equipment-date="plan-range"]')).not.toBeNull();
	expect(document.querySelector('[data-equipment-date="actual-finish"]')?.getAttribute("data-date")).toBe("2026-04-12");
	expect(document.body.textContent).toContain("计划开始");
	expect(document.body.textContent).not.toContain("2025-01-01");
	expect(document.body.textContent).not.toContain("2024-01-01");
});

it("opens equipment details with completion fields, provenance note and the equipment legend", async () => {
	vi.spyOn(Date, "now").mockReturnValue(today);
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		const cardData = {
			cols: [
				"device_no",
				"parent_device_no",
				"device_name",
				"milestone_label",
				"plan_start_date",
				"plan_finish_date",
				"actual_start_date",
				"actual_finish_date",
			].map((name) => ({ name })),
			rows: [["E1", null, "光传输设备", "设备验收", "2026-08-31", "2026-09-30", "2026-09-05", null]],
		};
		await act(async () =>
			root.render(<BoardHierarchicalGanttWithModal hierarchyMode="equipment" cardData={cardData as never} />),
		);
		await act(async () => host.querySelector<HTMLElement>('[data-equipment-id="E1"]')!.click());
		const modal = document.querySelector(".pgm-modal-window")!;
		expect(modal.textContent).toContain("计划开始（推算）");
		expect(modal.textContent).toContain("已逾期");
		expect(modal.textContent).toContain("逾期18天");
		expect(modal.querySelector('[data-equipment-date-cell="actual-finish"]')?.textContent).toBe("已逾期");
		const legend = modal.querySelector('[aria-label="设备节点时间说明"]')!;
		expect(legend.textContent).toContain("计划完成");
		expect(legend.textContent).toContain("实际完成");
		expect(legend.textContent).toContain("今日");
		expect(legend.textContent).not.toMatch(/基线|里程碑/);
		expect(modal.querySelector('[data-equipment-date="actual-finish"]')).toBeNull();
	} finally {
		await act(async () => root.unmount());
	}
});

it("gives the detail timeline the remaining width: compact grid, fitted range, switchable to every column", async () => {
	vi.spyOn(Date, "now").mockReturnValue(today);
	vi.spyOn(Element.prototype, "clientWidth", "get").mockImplementation(function (this: Element) {
		return this.hasAttribute("data-equipment-detail-scroll") ? 1120 : 0;
	});
	const device = "高精度测量雷达 [EQP-01-01-001]";
	const tasks = [
		{
			name: "发布公示",
			owner: "李明",
			subprojectName: device,
			planStartDate: "2026-05-31",
			planEndDate: "2026-06-30",
			actualDate: "2026-07-20",
		},
		{ name: "档案归档", owner: "李明", subprojectName: device, planStartDate: "2027-02-28", planEndDate: "2027-03-31" },
	];
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const header = () => host.querySelector<HTMLElement>("[data-equipment-detail-grid]")!;
	const track = () => host.querySelector<HTMLElement>('[data-equipment-task="发布公示"] > div:last-child')!;
	const button = (text: string) => [...host.querySelectorAll("button")].find((b) => b.textContent === text)!;
	try {
		await act(async () => root.render(<ProjectGanttBoard hierarchyMode="equipment" tasks={tasks} />));
		expect(header().style.width).toBe("480px");
		expect(header().textContent).not.toContain("责任人");
		expect(header().textContent).not.toContain("计划开始");
		expect(host.querySelector('[data-equipment-task="发布公示"]')?.textContent).toContain(`责任人 李明 · ${device}`);
		expect(host.querySelector('[data-equipment-date-cell="plan-start"]')).toBeNull();
		expect(button("适应").getAttribute("aria-pressed")).toBe("true");
		expect(track().style.width).toBe("640px");

		await act(async () => button("显示全部列").click());
		expect(header().style.width).toBe("660px");
		expect(header().textContent).toContain("责任人");
		expect(header().textContent).toContain("计划开始");
		expect(host.querySelector('[data-equipment-date-cell="plan-start"]')?.textContent).toBe("2026-05-31");
		expect(track().style.width).toBe("460px");

		await act(async () => button("月").click());
		expect(Number.parseFloat(track().style.width)).toBeGreaterThan(1500);
	} finally {
		await act(async () => root.unmount());
	}
	expect(defaultEquipmentFullGrid(1320)).toBe(true);
	expect(defaultEquipmentFullGrid(1319)).toBe(false);
});
