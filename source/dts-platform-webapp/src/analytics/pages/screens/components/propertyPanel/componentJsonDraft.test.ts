import { describe, expect, it } from "vitest";
import type { ScreenComponent } from "../../types";
import { checkComponentJson, componentJsonText, componentUpdates } from "./componentJsonDraft";

const gantt: ScreenComponent = {
	id: "eqp-gantt",
	type: "gantt-chart",
	name: "设备采购甘特",
	x: 52,
	y: 330,
	width: 1200,
	height: 360,
	zIndex: 3,
	locked: false,
	visible: true,
	config: { ganttLeftWidth: 600, title: "甘特" },
};

const edit = (patch: (draft: Record<string, unknown>) => void) => {
	const draft = JSON.parse(componentJsonText(gantt)) as Record<string, unknown>;
	patch(draft);
	return JSON.stringify(draft, null, 2);
};

describe("component JSON draft (F2-T01)", () => {
	it("shows the component without id and type", () => {
		const shown = JSON.parse(componentJsonText(gantt));
		expect(shown).not.toHaveProperty("id");
		expect(shown).not.toHaveProperty("type");
		expect(shown.config.ganttLeftWidth).toBe(600);
	});

	it("reports a syntax error with its line and column", () => {
		const check = checkComponentJson(gantt, '{\n  "name": "x",\n  oops\n}');
		expect(check.errors[0]).toMatch(/JSON 格式错误：第 3 行第 \d+ 列/);
		expect(check.next).toBeUndefined();
	});

	it("refuses to change id or type here", () => {
		expect(
			checkComponentJson(
				gantt,
				edit((draft) => (draft.type = "bar-chart")),
			).errors,
		).toEqual(["type 不能在这里修改"]);
		expect(checkComponentJson(gantt, "[1]").errors).toEqual(["内容必须是一个 JSON 对象"]);
	});

	it("previews the changes and hints at config keys the editor does not know", () => {
		const check = checkComponentJson(
			gantt,
			edit((draft) => {
				(draft.config as Record<string, unknown>).ganttLeftWidth = 520;
				(draft.config as Record<string, unknown>).ganttFoo = 1;
				draft.actions = [{ type: "jump-url", jumpUrlTemplate: "/x" }];
			}),
		);
		expect(check.errors).toEqual([]);
		expect(check.changes).toEqual(
			expect.arrayContaining([
				expect.objectContaining({ path: "config.ganttLeftWidth", oldValue: 600, newValue: 520 }),
				expect.objectContaining({ path: "config.ganttFoo", newValue: 1 }),
				expect.objectContaining({ path: "actions" }),
			]),
		);
		expect(check.unknownKeys).toEqual(["ganttFoo"]);
		expect(checkComponentJson(gantt, componentJsonText(gantt)).changes).toEqual([]);
	});

	it("applies the whole object and clears top-level keys that were removed", () => {
		const withGroup = { ...gantt, groupId: "g1" };
		const check = checkComponentJson(
			withGroup,
			edit((draft) => (draft.name = "设备甘特")),
		);
		const next = check.next as ScreenComponent;
		const updates = componentUpdates({ ...withGroup, groupId: "g1" }, { ...next, groupId: undefined });
		expect(updates).toMatchObject({ id: "eqp-gantt", type: "gantt-chart", name: "设备甘特" });
		expect("groupId" in updates && updates.groupId === undefined).toBe(true);
	});
});
