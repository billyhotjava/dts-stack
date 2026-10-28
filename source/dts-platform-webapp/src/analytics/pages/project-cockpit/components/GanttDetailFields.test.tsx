// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import {
	addDetailField,
	GanttDetailFieldsEditor,
	moveDetailField,
} from "../../screens/configSchema/editors/GanttDetailFieldsEditor";
import type { CardData } from "../../screens/types";
import { EquipmentDateContext } from "../utils/equipmentDateContext";
import { buildEquipmentGanttProjects } from "../utils/equipmentGanttAdapter";
import {
	formatDetailValue,
	readGanttDetailFields,
	resolveDetailFields,
	resolveGanttColumns,
} from "../utils/ganttFields";
import { ProjectDetailGanttModal } from "./ProjectDetailGanttModal";
import { ProjectGanttBoard } from "./ProjectGanttBoard";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

const DATABASE_DAY = new Date(2026, 9, 28, 12).getTime();
const COLUMNS = [
	"device_no",
	"device_name",
	"milestone_label",
	"plan_finish_date",
	"actual_finish_date",
	"delay_days",
	"resp_person",
	"contract_no",
];
const card = (rows: unknown[][]) =>
	({ cols: COLUMNS.map((name) => ({ name, display_name: name, base_type: "type/Text" })), rows }) as CardData;
const ROWS = [["E1", "主设备", "到货", "2026-10-18", null, 99, "张三", "HT-001"]];

describe("detail fields (F3-T04)", () => {
	it("reads the configured list and computes time fields from the database day", () => {
		const fields = readGanttDetailFields({
			ganttDetailFields: [
				{ column: "contract_no", label: "合同号" },
				{ column: "delay_days" },
				{ column: "@deviation" },
				{ column: "" },
				3,
			],
		});
		expect(fields).toEqual([
			{ column: "contract_no", label: "合同号" },
			{ column: "delay_days" },
			{ column: "@deviation" },
		]);

		const resolved = resolveDetailFields(fields, resolveGanttColumns(COLUMNS, "equipment"), "equipment");
		expect(resolved).toEqual([
			{ column: "contract_no", label: "合同号", kind: "raw" },
			{ column: "delay_days", label: "delay_days（按今日）", kind: "delayDays" },
			{ column: "@deviation", label: "偏差（按今日）", kind: "deviation" },
		]);
		// Without the plan/actual finish columns the model's value is all there is.
		const noDates = resolveGanttColumns(["device_no", "delay_days"], "equipment");
		expect(resolveDetailFields([{ column: "delay_days" }], noDates, "equipment")[0].kind).toBe("raw");
		expect(formatDetailValue(true)).toBe("是");
		expect(formatDetailValue(null)).toBe("--");
	});

	it("keeps query rows only when detail fields are configured", () => {
		const plain = buildEquipmentGanttProjects(card(ROWS), DATABASE_DAY);
		expect(plain[0].subprojects[0].tasks[0]).not.toHaveProperty("raw");
		const withRows = buildEquipmentGanttProjects(card(ROWS), DATABASE_DAY, {}, true);
		expect(withRows[0].subprojects[0].tasks[0].raw).toMatchObject({ contract_no: "HT-001", delay_days: 99 });
	});

	it("replaces the equipment node table columns and computes the delay from the database day", () => {
		const projects = buildEquipmentGanttProjects(card(ROWS), DATABASE_DAY, {}, true);
		const fields = resolveDetailFields(
			[{ column: "contract_no", label: "合同号" }, { column: "delay_days" }, { column: "@deviation" }],
			resolveGanttColumns(COLUMNS, "equipment"),
			"equipment",
		);
		const html = renderToStaticMarkup(
			<EquipmentDateContext.Provider value={DATABASE_DAY}>
				<ProjectGanttBoard
					hierarchyMode="equipment"
					renderMode="flat"
					tasks={projects[0].subprojects[0].tasks}
					detailFields={fields}
				/>
			</EquipmentDateContext.Provider>,
		);
		expect(html).toContain("合同号");
		expect(html).toContain("delay_days（按今日）");
		expect(html).not.toContain("计划完成</span>");
		expect(html).toMatch(/data-detail-field="contract_no"[^>]*>HT-001</);
		expect(html).toMatch(/data-detail-field="delay_days"[^>]*>10</);
		expect(html).toMatch(/data-detail-field="@deviation"[^>]*>逾期10天</);
	});

	it("replaces the project info rows with the configured columns", () => {
		const container = document.body.appendChild(document.createElement("div"));
		const root = createRoot(container);
		act(() =>
			root.render(
				<ProjectDetailGanttModal
					project={{ name: "P1", subprojects: [], raw: { 合同号: "HT-9", 负责人: null } }}
					onClose={() => undefined}
					detail={{
						fields: [
							{ column: "合同号", label: "合同", kind: "raw" },
							{ column: "负责人", label: "负责人", kind: "raw" },
						],
					}}
				/>,
			),
		);
		expect(document.body.textContent).toContain("合同HT-9");
		expect(document.body.textContent).toContain("负责人--");
		expect(document.body.textContent).not.toContain("项目经理");
		act(() => root.unmount());
		document.body.innerHTML = "";
	});
});

describe("GanttDetailFieldsEditor", () => {
	it("moves, adds and shows the defaults", () => {
		const list = [{ column: "a" }, { column: "b" }];
		expect(moveDetailField(list, 1, -1)).toEqual([{ column: "b" }, { column: "a" }]);
		expect(moveDetailField(list, 0, -1)).toBe(list);
		expect(addDetailField(list, ["a", "b", "c"])).toEqual([...list, { column: "c" }]);
		expect(addDetailField(list, ["a", "b"])).toBeNull();
		const html = renderToStaticMarkup(
			<GanttDetailFieldsEditor
				config={{ renderMode: "board-hierarchical", hierarchyMode: "equipment" }}
				onChange={() => undefined}
			/>,
		);
		expect(html).toContain("默认显示：计划开始、计划完成、实际完成、完成偏差");
		expect(html).toContain("先配置数据源并运行查询");
	});
});
