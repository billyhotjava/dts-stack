// @vitest-environment jsdom
import React, { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ScreenRuntimeProvider } from "../../screens/ScreenRuntimeContext";
import type { CardData } from "../../screens/types";
import { BoardHierarchicalGanttWithModal, ProjectDetailGanttModal } from "./ProjectDetailGanttModal";
import { resolveGanttViewOptions } from "./projectGanttBoard.helpers";


vi.mock("../utils/useEquipmentDay", async (original) => ({ ...(await original<typeof import("../utils/useEquipmentDay")>()), useEquipmentDay: () => ({ now: new Date(2026, 9, 26, 12).getTime() }) }));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

const names = [
	"device_no",
	"parent_device_no",
	"seq_no",
	"device_name",
	"display_order",
	"milestone_label",
	"stage_label",
	"plan_start_date",
	"plan_finish_date",
	"actual_finish_date",
	"is_completed",
	"resp_person",
];
const row = (id: string, parent: string | null, seq: string, name: string, order: number, dates = true) => [
	id,
	parent,
	seq,
	name,
	order,
	dates ? "合同签订" : null,
	dates ? "采购" : null,
	dates ? "2026-01-01" : null,
	dates ? "2026-12-31" : null,
	null,
	false,
	"设备负责人",
];
const data = (rows: unknown[][]): CardData =>
	({ rows, cols: names.map((name) => ({ name, base_type: "type/Text" })) }) as CardData;
const rows = [
	row("EQP-01-01-004-02", "EQP-01-01-004", "4.2", "接收机", 6),
	row("EQP-01", null, "一", "测控系统设备", 1, false),
	row("EQP-01-01", "EQP-01", "（一）", "测量分系统", 2, false),
	row("EQP-01-01-004", "EQP-01-01", "4", "时统设备", 3),
	row("EQP-01-01-004-01", "EQP-01-01-004", "4.1", "GPS时统接收机", 4),
	row("EQP-01-01-004-01-01", "EQP-01-01-004-01", "4.1.1", "GPS授时天线单元", 5),
	row("EQP-02", null, "二", "测控系统设备", 7),
];
const tree = (source = data(rows)) => <BoardHierarchicalGanttWithModal cardData={source} hierarchyMode="equipment" />;
beforeEach(() => { vi.spyOn(Date, "now").mockReturnValue(new Date(2026, 9, 26, 12).getTime()); });
afterEach(() => {
 vi.restoreAllMocks();
	document.body.innerHTML = "";
});

describe("equipment hierarchy gantt", () => {
	it("keeps five equipment levels and source sequence order, with distinct IDs for duplicate names", () => {
		document.body.innerHTML = renderToStaticMarkup(tree());
		const nodes = [...document.querySelectorAll("[data-equipment-id]")];
		expect(nodes.map((n) => n.getAttribute("data-equipment-id"))).toEqual([
			"EQP-01",
			"EQP-01-01",
			"EQP-01-01-004",
			"EQP-01-01-004-01",
			"EQP-01-01-004-01-01",
			"EQP-01-01-004-02",
			"EQP-02",
		]);
		expect(nodes[4].getAttribute("aria-level")).toBe("5");
		expect(nodes[4].textContent).toContain("4.1.1");
		expect(document.body.textContent).not.toContain("重大项目");
		expect(document.body.textContent).not.toContain("子项目");
	});

	it("keeps the tree visible when equipment has no planned dates", () => {
		document.body.innerHTML = renderToStaticMarkup(
			tree(data([row("EQP-NO-DATE", null, "一", "待补节点设备", 1, false)])),
		);
		expect(document.body.textContent).toContain("待补节点设备");
		expect(document.body.textContent).toContain("暂无节点计划");
		expect(document.body.textContent).not.toContain("缺少计划日期，无法渲染");
	});

	it("has an equipment empty state", () => {
		expect(renderToStaticMarkup(tree(data([])))).toContain("当前筛选范围暂无设备");
	});

	it("does not lose orphan or cyclic devices", () => {
		document.body.innerHTML = renderToStaticMarkup(
			tree(
				data([
					row("ORPHAN", "NOT-RETURNED", "1", "筛选后的设备", 1),
					row("A", "B", "2", "异常父子设备A", 2),
					row("B", "A", "3", "异常父子设备B", 3),
				]),
			),
		);
		const ids = [...document.querySelectorAll("[data-equipment-id]")].map((n) => n.getAttribute("data-equipment-id"));
		expect(ids.sort()).toEqual(["A", "B", "ORPHAN"]);
	});

	it("collapses a branch without opening details, and opens equipment node details on row click", async () => {
		const host = document.createElement("div");
		document.body.append(host);
		const root = createRoot(host);
		try {
			await act(async () => {
				root.render(tree());
			});
			const toggle = host.querySelector<HTMLButtonElement>('[data-equipment-id="EQP-01"] button[aria-expanded]');
			expect(toggle).not.toBeNull();
			await act(async () => {
				toggle!.click();
			});
			expect(host.querySelector('[data-equipment-id="EQP-01-01"]')).toBeNull();
			expect(document.querySelector(".pgm-modal-window")).toBeNull();
			await act(async () => {
				toggle!.click();
			});
			const leaf = host.querySelector<HTMLElement>('[data-equipment-id="EQP-01-01-004-01-01"]');
			expect(leaf).not.toBeNull();
			await act(async () => {
				leaf!.click();
			});
			expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("GPS授时天线单元");
			expect(document.querySelector(".pgm-modal-window")?.textContent).toContain("设备信息");
			expect(document.querySelector(".pgm-modal-window")?.textContent).not.toContain("项目信息");
		} finally {
			await act(async () => {
				root.unmount();
			});
		}
	});
});

it("shows an explicit risk legend and colors rows from their nodes rather than completion percentage", () => {
	const source = data([
		row("NORMAL", null, "1", "正常设备", 1),
		row("WARN", null, "2", "临期设备", 2),
		row("HIGH", null, "3", "逾期设备", 3),
	]);
	source.cols.push(
		...["milestone_progress_rate", "risk_level", "is_overdue_open"].map((name) => ({ name, base_type: "type/Text" })),
	);
	source.rows[0].push(99, "低", false);
	source.rows[1].push(50, "中", false);
 source.rows[1][8] = "2026-11-10";
	source.rows[2].push(90, "高", true);
 source.rows[2][8] = "2026-10-20";
	document.body.innerHTML = renderToStaticMarkup(tree(source));
	const legend = document.querySelector('[aria-label="甘特条颜色说明"]');
	expect(legend?.textContent).toContain("正常");
	expect(legend?.textContent).toContain("关注");
	expect(legend?.textContent).toContain("滞后");
	expect(legend?.textContent).not.toContain("高风险");
	expect(legend?.textContent).toContain("今日（竖线）");
	for (const [id, tone] of [
		["NORMAL", "normal"],
		["WARN", "warn"],
		["HIGH", "high"],
	]) {
		expect(
			document.querySelector(`[data-equipment-id="${id}"] [data-gantt-tone]`)?.getAttribute("data-gantt-tone"),
		).toBe(tone);
	}
});

it("applies screen-configured bar colors, backgrounds and sizes, and keeps the built-in look without them", () => {
	const source = data([row("NORMAL", null, "1", "正常设备", 1), row("HIGH", null, "2", "逾期设备", 2)]);
	source.cols.push(
		...["milestone_progress_rate", "risk_level", "is_overdue_open"].map((name) => ({ name, base_type: "type/Text" })),
	);
	source.rows[0].push(99, "低", false);
	source.rows[1].push(90, "高", true);
 source.rows[1][8] = "2026-10-20";
	const style = (selector: string) => document.querySelector(selector)?.getAttribute("style") ?? "";
	const bar = (id: string) => style(`[data-equipment-id="${id}"] [data-gantt-tone]`);
	const swatches = () =>
		[...document.querySelectorAll('[aria-label="甘特条颜色说明"] [aria-hidden="true"]')].map(
			(swatch) => swatch.getAttribute("style") ?? "",
		);

	document.body.innerHTML = renderToStaticMarkup(tree(source));
	expect(style('[data-equipment-id="HIGH"]')).toContain("height:72px");
	expect(style('[data-equipment-id="HIGH"] > div')).toContain("width:720px");
	expect(bar("HIGH")).toContain("height:28px");
	expect(bar("HIGH")).toContain("linear-gradient(90deg, #ff5b2f, #d93f1d)");
	expect(swatches()[2]).toContain("linear-gradient(90deg, #ff5b2f, #d93f1d)");

	document.body.innerHTML = renderToStaticMarkup(
		<BoardHierarchicalGanttWithModal
			cardData={source}
			hierarchyMode="equipment"
			styleOptions={{
				toneColors: { high: "#123456" },
				headerBg: "#010203",
				rowBg: "#040506",
				leftWidth: 480,
				rowHeight: 90,
				barHeight: 20,
				fontScale: 1.5,
			}}
		/>,
	);
	expect(style('[data-equipment-id="HIGH"]')).toContain("height:90px");
	expect(style('[data-equipment-id="HIGH"] > div')).toContain("width:480px");
	expect(style('[data-equipment-id="HIGH"] > div')).toContain("background:#040506");
	expect(style('[data-equipment-id="HIGH"] strong')).toContain("font-size:27px");
	expect(bar("HIGH")).toContain("top:35px");
	expect(bar("HIGH")).toContain("height:20px");
	expect(bar("HIGH")).toContain("background:#123456");
	expect(bar("NORMAL")).toContain("linear-gradient(90deg, #2f8cff, #1c74ff)");
	expect(swatches()[2]).toContain("background:#123456");
	expect(swatches()[0]).toContain("linear-gradient(90deg, #2f8cff, #1c74ff)");
	expect(document.querySelector('[role="treegrid"]')?.innerHTML).toContain("background:#010203");
});

it("starts folded when the screen asks for it and still expands one branch or everything on demand", async () => {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const ids = () => [...host.querySelectorAll("[data-equipment-id]")].map((n) => n.getAttribute("data-equipment-id"));
	const button = (label: string) => [...host.querySelectorAll("button")].find((b) => b.textContent === label);
	try {
		await act(async () => {
			root.render(<BoardHierarchicalGanttWithModal cardData={data(rows)} hierarchyMode="equipment" defaultCollapsed />);
		});
		expect(ids()).toEqual(["EQP-01", "EQP-02"]);
		await act(async () => {
			host.querySelector<HTMLButtonElement>('[data-equipment-id="EQP-01"] button[aria-expanded]')?.click();
		});
		expect(ids()).toEqual(["EQP-01", "EQP-01-01", "EQP-02"]);
		await act(async () => button("全部展开")?.click());
		expect(ids()).toHaveLength(7);
		await act(async () => button("全部收起")?.click());
		expect(ids()).toEqual(["EQP-01", "EQP-02"]);
	} finally {
		await act(async () => {
			root.unmount();
		});
	}
});

it("keeps every device expanded without the default-folded setting", () => {
	document.body.innerHTML = renderToStaticMarkup(tree());
	expect(document.querySelectorAll("[data-equipment-id]")).toHaveLength(7);
});

it("puts the zoom buttons, expand/collapse buttons and colour legend on one toolbar row", () => {
	document.body.innerHTML = renderToStaticMarkup(tree());
	const gantt = document.querySelector('[role="treegrid"]');
	const toolbar = gantt?.firstElementChild;
	expect(gantt?.children).toHaveLength(2);
	expect([...(toolbar?.querySelectorAll("button") ?? [])].map((b) => b.textContent)).toEqual([
		"日",
		"周",
		"月",
		"季度",
		"全部展开",
		"全部收起",
	]);
	expect(toolbar?.querySelector('[aria-label="甘特条颜色说明"]')).not.toBeNull();
});

it("shows 逾期时间 instead of the summed delay and no milestone rate in the equipment detail", async () => {
	const source = data([row("LEAF", null, "1", "逾期设备", 1), row("LEAF", null, "1", "逾期设备", 1)]);
	source.cols.push(...["is_overdue_open", "delay_days"].map((name) => ({ name, base_type: "type/Text" })));
	source.rows[0].push(true, 999);
 source.rows[0][8] = "2026-10-14";
	source.rows[1][5] = "完成招标";
	source.rows[1].push(true, 999);
 source.rows[1][8] = "2026-10-23";
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () => {
			root.render(<BoardHierarchicalGanttWithModal cardData={source} hierarchyMode="equipment" />);
		});
		await act(async () => {
			host.querySelector<HTMLElement>('[data-equipment-id="LEAF"]')?.click();
		});
		const labels = [...document.querySelectorAll(".pgm-modal-window aside div")];
		const tile = labels.find((element) => element.textContent === "逾期时间");
		expect(tile?.nextElementSibling?.textContent).toBe("12天");
		expect(document.querySelector(".pgm-modal-window aside")?.textContent).toContain("逾期与延期");
		expect(document.querySelector(".pgm-modal-window aside")?.textContent).not.toContain("风险与延期");
		expect(labels.some((element) => element.textContent === "累计延期")).toBe(false);
		expect(labels.some((element) => element.textContent === "里程碑")).toBe(false);
	} finally {
		await act(async () => {
			root.unmount();
		});
	}
});

it("follows the screen's grid columns, toolbar parts and wording, and keeps the built-in grid without them", () => {
	const source = data([row("A", null, "1", "接收设备", 1), row("B", null, "2", "待补设备", 2, false)]);
	const headers = () =>
		[...(document.querySelector('[role="treegrid"] .z-30')?.children ?? [])].map((cell) => cell.textContent);
	const template = (selector: string) =>
		/grid-template-columns:([^;]+)/.exec(document.querySelector(selector)?.getAttribute("style") ?? "")?.[1];

	document.body.innerHTML = renderToStaticMarkup(tree(source));
	expect(headers()).toEqual(["设备层级 / 序号", "责任单位 / 责任人", "完成率", "后墙时间"]);
	expect(template('[data-equipment-id="A"] > div')).toBe("minmax(0, 1fr) 156px 84px 104px");
	expect(document.querySelector('[data-equipment-id="A"]')?.textContent).toContain("A · 1 节点");
	expect(document.querySelectorAll('[class*="bg-red-500"]').length).toBeGreaterThan(0);

	document.body.innerHTML = renderToStaticMarkup(
		<BoardHierarchicalGanttWithModal
			cardData={source}
			hierarchyMode="equipment"
			viewOptions={resolveGanttViewOptions({
				ganttNameHeader: "设备名称",
				ganttUnitHeader: "单位",
				ganttHideRateColumn: true,
				ganttDateColumnWidth: 120,
				ganttHideSubline: true,
				ganttHideZoom: true,
				ganttHideExpandButtons: true,
				ganttLegendTitle: "颜色",
				ganttHighLabel: "逾期",
				ganttHideToday: true,
				ganttBarLabel: "name",
				ganttNoPlanText: "未排计划",
			})}
		/>,
	);
	expect(headers()).toEqual(["设备名称", "单位", "后墙时间"]);
	expect(template('[role="treegrid"] .z-30')).toBe("minmax(0, 1fr) 156px 120px");
	expect(template('[data-equipment-id="A"] > div')).toBe("minmax(0, 1fr) 156px 120px");
	const deviceA = document.querySelector('[data-equipment-id="A"]');
	expect(deviceA?.textContent).not.toContain("A · 1 节点");
	expect(deviceA?.querySelector("[data-gantt-tone]")?.textContent).toBe("接收设备");
	expect(deviceA?.querySelectorAll("span[hidden]")).toHaveLength(1);
	expect(document.querySelector('[data-equipment-id="B"]')?.textContent).toContain("未排计划");
	const toolbar = document.querySelector('[role="treegrid"]')?.firstElementChild;
	expect(toolbar?.querySelectorAll("button")).toHaveLength(0);
	// Title, the three tones and no today entry.
	expect(toolbar?.querySelector('[aria-label="甘特条颜色说明"]')?.textContent).toBe("颜色正常关注逾期");
	expect(toolbar?.textContent).toMatch(/\d{4}-\d{2}-\d{2} ~ \d{4}-\d{2}-\d{2}/);
	expect(document.querySelectorAll('[class*="bg-red-500"]')).toHaveLength(0);
});

it("applies the screen's header, grid text, line, bar text, today and toolbar colors", () => {
	const style = (selector: string) => document.querySelector(selector)?.getAttribute("style") ?? "";
	document.body.innerHTML = renderToStaticMarkup(
		<BoardHierarchicalGanttWithModal
			cardData={data(rows)}
			hierarchyMode="equipment"
			viewOptions={resolveGanttViewOptions({
				ganttHeaderTextColor: "#111111",
				ganttTextColor: "#222222",
				ganttLineColor: "#333333",
				ganttBarTextColor: "#444444",
				ganttTodayColor: "#555555",
				ganttToolbarTextColor: "#666666",
			})}
		/>,
	);
	expect(style('[role="treegrid"] .z-30')).toContain("color:#111111");
	expect(style('[data-equipment-id="EQP-02"] strong')).toContain("color:#222222");
	// Completion and date take the grid text color while 侧边文字色 is unset.
	expect(style('[data-equipment-id="EQP-02"] .font-bold')).toContain("color:#222222");
	expect(style('[data-equipment-id="EQP-02"]')).toContain("border-bottom:1px solid #333333");
	expect(style('[data-equipment-id="EQP-02"] [data-gantt-tone]')).toContain("color:#444444");
	expect(style('[data-equipment-id="EQP-02"] [class*="bg-red-500"]')).toContain("background:#555555");
	expect(style('[aria-label="甘特条颜色说明"]')).toContain("color:#666666");
	const swatches = [...document.querySelectorAll('[aria-label="甘特条颜色说明"] [aria-hidden="true"]')];
	expect(swatches[3]?.getAttribute("style")).toContain("background:#555555");
});

it("fits the whole range into the visible track when the screen's default zoom is 适应", async () => {
	vi.spyOn(Element.prototype, "clientWidth", "get").mockReturnValue(1722);
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	try {
		await act(async () => {
			root.render(<BoardHierarchicalGanttWithModal cardData={data(rows)} hierarchyMode="equipment" defaultZoom="fit" />);
		});
		const fit = [...host.querySelectorAll("button")].find((button) => button.textContent === "适应");
		expect(fit?.getAttribute("aria-pressed")).toBe("true");
		// 1722px scroll area - 720px grid - 2px = a 1000px track.
		expect(host.querySelector<HTMLElement>('[role="treegrid"] > div:nth-child(2) > div')?.style.width).toBe("1720px");
	} finally {
		await act(async () => {
			root.unmount();
		});
	}
});

it("keeps ordinary project sidebar labels unchanged", async () => {
 const host = document.createElement("div");
 document.body.append(host);
 const root = createRoot(host);
 try {
  await act(async () => root.render(<ProjectDetailGanttModal
   project={{ name: "项目A", subprojects: [], kpi: { delayDays: 12 } }}
   onClose={() => undefined}
  />));
  const sidebar = document.querySelector(".pgm-modal-window aside");
  expect(sidebar?.textContent).toContain("累计延期");
  expect(sidebar?.textContent).toContain("风险与延期");
  expect(sidebar?.textContent).not.toContain("逾期时间");
  expect(sidebar?.textContent).not.toContain("逾期与延期");
 } finally {
  await act(async () => root.unmount());
 }
});

it.each(["project", "equipment"] as const)("shows unit short names in the %s board and its details", async (preset) => {
	const equipment = preset === "equipment";
	const cols = equipment
		? ["device_no", "device_name", "milestone_label", "plan_finish_date", "unit_col", "resp_person"]
		: ["重大项目", "子项目", "任务", "计划日期", "unit_col", "项目经理"];
	const source = {
		cols: cols.map((name) => ({ name, base_type: "type/Text" })),
		rows: [["P1", "子项", "到货", "2026-12-31", "研发管理中心、外协单位", "张三"]],
	} as CardData;
	const host = document.body.appendChild(document.createElement("div"));
	const root = createRoot(host);
	const aliases = new Map([["研发管理中心", "研发"], ["张三", "勿替换"]]);
	try {
		await act(async () => root.render(
			<ScreenRuntimeProvider orgShortNameMap={aliases}>
				<BoardHierarchicalGanttWithModal cardData={source}
					hierarchyMode={equipment ? "equipment" : undefined}
					fieldOverrides={{ unit: "unit_col" }}
					detailFields={[{ column: "unit_col", label: "执行单位" }]} />
			</ScreenRuntimeProvider>,
		));
		const row = host.querySelector<HTMLElement>(equipment ? "[data-equipment-id]" : '[role="button"]');
		expect(row?.textContent).toContain("研发、外协单位 · 张三");
		await act(async () => row!.click());
		const modal = document.querySelector(".pgm-modal-window");
		expect(modal?.querySelector("h2 + span")?.textContent).toContain("研发、外协单位 · 张三");
		if (equipment) {
			expect(modal?.querySelector("aside")?.textContent).toContain("责任单位研发、外协单位");
			expect(modal?.querySelector('[data-detail-field="unit_col"]')?.textContent).toBe("研发、外协单位");
		} else {
			expect(modal?.querySelector("aside")?.textContent).toContain("执行单位研发、外协单位");
		}
		expect(source.rows[0][4]).toBe("研发管理中心、外协单位");
	} finally {
		await act(async () => root.unmount());
	}
});
