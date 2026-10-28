// @vitest-environment jsdom
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { mergeItemLabel } from "../../importMergeLabels";
import { GanttFieldMapEditor, withGanttField } from "./GanttFieldMapEditor";

const sourceColumns = (names: string[]) => names.map((name) => ({ name, displayName: name }));
const render = (config: Record<string, unknown>) =>
	renderToStaticMarkup(<GanttFieldMapEditor config={config} onChange={vi.fn()} />);

describe("GanttFieldMapEditor (F3-T02)", () => {
	it("asks for a query first", () => {
		expect(render({ renderMode: "board-hierarchical" })).toContain("先配置数据源并运行查询");
	});

	it("lists only the fields of the current gantt mode with the column each one uses", () => {
		const equipment = render({
			renderMode: "board-hierarchical",
			hierarchyMode: "equipment",
			_sourceColumns: sourceColumns(["task_no", "task_name", "plan_finish_date"]),
		});
		expect(equipment).toContain("后墙时间");
		expect(equipment).not.toContain("项目经理");
		expect(equipment).toContain("当前取到：task_no");
		expect(equipment).toContain("未找到");

		const project = render({ renderMode: "board-hierarchical", _sourceColumns: sourceColumns(["重大项目"]) });
		expect(project).toContain("项目经理");
		expect(project).not.toContain("后墙时间");
	});

	it("warns when the chosen column is not in the query result", () => {
		const html = render({
			renderMode: "board-hierarchical",
			hierarchyMode: "equipment",
			ganttFields: { planEnd: "plan_end" },
			_sourceColumns: sourceColumns(["device_no", "plan_finish_date"]),
		});
		expect(html).toContain("查询结果没有 plan_end，已按默认列 plan_finish_date 取数");
	});

	it("removes the key for 自动 and the whole mapping when nothing is left", () => {
		expect(withGanttField({}, "name", "设备全称")).toEqual({ name: "设备全称" });
		expect(withGanttField({ name: "设备全称", id: "编号" }, "name", "")).toEqual({ id: "编号" });
		expect(withGanttField({ name: "设备全称" }, "name", "")).toBeUndefined();
	});

	it("names gantt field changes in the import merge drawer", () => {
		expect(
			mergeItemLabel({
				key: "component:g:config.ganttFields.planEnd",
				scope: "component",
				targetId: "g",
				targetName: "甘特",
				path: "config.ganttFields.planEnd",
				category: "data",
				kind: "property",
				base: undefined,
				local: "a",
				incoming: "b",
				decision: "conflict",
			}),
		).toBe("数据·字段对应·计划完成");
	});
});
