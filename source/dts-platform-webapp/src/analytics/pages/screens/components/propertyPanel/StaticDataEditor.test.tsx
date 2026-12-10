// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { resolveBoundTableData } from "../../renderers/shared/tableUtils";
import type { ScreenComponent } from "../../types";
import { StaticDataEditor } from "./StaticDataEditor";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

describe("StaticDataEditor for imported tables", () => {
	let container: HTMLDivElement;
	let root: ReturnType<typeof createRoot>;
	const update = vi.fn();

	beforeEach(() => {
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		update.mockReset();
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});

	async function render(config: ScreenComponent["config"], type: ScreenComponent["type"] = "table") {
		const component = { id: "fr-active-table", type, config } as ScreenComponent;
		await act(async () => root.render(<StaticDataEditor component={component} updateComponent={update} />));
	}

	const inputs = (section: string) => Array.from(container.querySelectorAll<HTMLInputElement>(`${section} input`));

	it("uses the configured annual Gantt bindings for new static data aliases and hints", async () => {
		await render(
			{
				renderMode: "annual-month",
				annualGantt: {
					fields: { project: "系统", start: "启动月", acceptance: "完成月" },
					labels: { ongoing: "实施中" },
				},
			},
			"gantt-chart",
		);
		expect(inputs("thead").map((input) => input.value)).toEqual(["系统", "阶段事项", "启动月", "完成月"]);
		expect(container.textContent).toContain("完成月留空表示实施中");
	});

	it("offers a valid cross-year sample with an uncompleted row", async () => {
		await render(
			{
				renderMode: "annual-month",
				annualGantt: { periodMode: "year-month", fields: { start: "启动月", acceptance: "完成月" } },
			},
			"gantt-chart",
		);
		expect(inputs("thead").map((input) => input.value)).toEqual(["项目", "阶段事项", "启动月", "完成月"]);
		expect(inputs("tbody").map((input) => input.value)).toEqual([
			"系统建设",
			"流程验收",
			"2026-11",
			"2027-02",
			"系统建设",
			"报表投用",
			"2027-01",
			"",
		]);
		expect(container.textContent).toContain("启动月和完成月按 YYYY-MM 填写");
		expect(container.textContent).toContain("完成月留空表示进行中");
	});

	it("seeds all imported table columns before the first inline edit", async () => {
		const columns = [
			{ source: "项目型号", alias: "项目型号", width: 110 },
			{ source: "研究室", alias: "研究部门", width: 150 },
			{ key: "总经费", label: "总经费", align: "right" },
			{ source: "项目属性", alias: "项目属性" },
		];
		await render({ columns, _sourceColumns: [{ name: "旧字段" }] });
		expect(inputs("thead").map((input) => input.value)).toEqual(["项目型号", "研究室", "总经费", "项目属性"]);
		expect(inputs("tbody").map((input) => input.value)).toEqual(["", "", "", ""]);

		const field = inputs("tbody")[3];
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(field, "已验收");
			field.dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(update).toHaveBeenLastCalledWith("fr-active-table", {
			config: {
				columns,
				header: ["项目型号", "研究室", "总经费", "项目属性"],
				data: [["", "", "", "已验收"]],
				_sourceColumns: undefined,
			},
		});
	});

	it("keeps authored headers and makes every cell of a short row editable", async () => {
		await render({ header: ["项目名称", "备注", "状态"], data: [["A", null]] }, "scroll-board");
		expect(inputs("thead").map((input) => input.value)).toEqual(["项目名称", "备注", "状态"]);
		expect(inputs("tbody").map((input) => input.value)).toEqual(["A", "", ""]);
	});

	it.each(["table", "scroll-board"] as const)("opens %s in configured JSON mode and keeps column bindings on apply", async (type) => {
		const columns = [
			{ source: "项目", alias: "项目名称", width: "180px" },
			{ source: "数量", alias: "完成数", align: "right" },
		];
		await render({
			staticEditMode: "json",
			header: ["项目", "数量"],
			data: [["巡检", "12"]],
			columns,
			_sourceColumns: [{ name: "旧查询列" }],
		}, type);

		const textarea = container.querySelector("textarea")!;
		expect(textarea).not.toBeNull();
		expect(JSON.parse(textarea.value)).toEqual([["项目", "数量"], ["巡检", "12"]]);

		const applyButton = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "应用 JSON");
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(
				textarea,
				JSON.stringify([["数量", "项目"], [18, "维修"]]),
			);
			textarea.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await act(async () => applyButton!.click());

		const config = update.mock.lastCall?.[1].config;
		expect(config).toMatchObject({ columns, _sourceColumns: undefined, staticEditMode: "json" });
		expect(resolveBoundTableData(config)).toMatchObject({
			header: ["项目名称", "完成数"],
			data: [["维修", "18"]],
			columnMeta: [{ widthCss: "180px" }, { align: "right" }],
		});
	});

	it("opens in formatted JSON mode when staticEditMode is json and infers axis headers", async () => {
		await render(
			{
				staticEditMode: "json",
				xAxisField: "月份",
				series: [{ field: "运维支撑" }, { field: "安全检查" }],
				data: [["1月", "42", "14"]],
			},
			"combo-chart",
		);
		const textarea = container.querySelector("textarea") as HTMLTextAreaElement | null;
		expect(textarea).not.toBeNull();
		expect(textarea?.value).toContain('"月份"');
		expect(textarea?.value).toContain('"运维支撑"');
		expect(textarea?.value).toContain('"42"');

		const resetBtn = Array.from(container.querySelectorAll("button")).find((b) => b.textContent?.includes("重置模板"));
		expect(resetBtn).toBeDefined();
		await act(async () => {
			resetBtn!.click();
		});
		expect((container.querySelector("textarea") as HTMLTextAreaElement).value).toContain('"柱系列"');
	});

	it("keeps wide multi-column tables horizontally scrollable with readable column widths and modal table editing", async () => {
		const headers = ["所属系统", "业务模块", "里程碑事项", "节点类型", "计划开始日", "计划完成日", "实际开始日", "实际验收日", "责任岗位", "偏差天数"];
		await render(
			{
				staticEditMode: "table",
				header: headers,
				data: [["ERP三期", "主数据", "同源治理", "建设任务", "2026-01-10", "2026-03-20", "2026-01-10", "2026-03-15", "主数据岗", "-5"]],
			},
			"gantt-chart",
		);
		const table = container.querySelector("table") as HTMLTableElement;
		expect(table).not.toBeNull();
		expect(table.style.width).toBe("max-content");
		const headerCells = Array.from(container.querySelectorAll<HTMLTableCellElement>("thead th")).slice(1, -1);
		expect(headerCells).toHaveLength(10);
		expect(headerCells.every((cell) => Number.parseInt(cell.style.minWidth, 10) >= 120)).toBe(true);
		const modalBtn = Array.from(container.querySelectorAll("button")).find((b) => b.textContent?.includes("表格弹窗"));
		expect(modalBtn).toBeDefined();
	});
});
