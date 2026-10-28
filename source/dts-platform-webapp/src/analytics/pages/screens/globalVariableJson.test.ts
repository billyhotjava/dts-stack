import { describe, expect, it } from "vitest";
import { checkVariablesJson, variablesJsonText } from "./globalVariableJson";
import type { ScreenComponent, ScreenGlobalVariable } from "./types";
import { findVariableReferences } from "./variableReferences";

const variables: ScreenGlobalVariable[] = [
	{ key: "dept", label: "部门", type: "string", defaultValue: "" },
	{ key: "owner", label: "责任人", type: "string", defaultValue: "" },
];
const filter = {
	id: "f",
	type: "filter-select",
	config: { variableKey: "dept" },
	dataSource: {
		type: "sql",
		sqlConfig: { databaseId: "{{DATABASE_ID}}", query: "select * from t where o = {{owner}}" },
	},
} as unknown as ScreenComponent;

const json = (value: unknown) => JSON.stringify(value);

describe("findVariableReferences", () => {
	it("finds {{name}} in strings and the keys that bind a variable, never the database placeholder", () => {
		const found = findVariableReferences([
			filter,
			{ dataSource: { sqlConfig: { parameterBindings: [{ name: "p", variableKey: "year" }] } } },
			{ config: { visibilityVariableKey: "mode", text: "{{ title }}" } },
		]);
		expect([...found].sort()).toEqual(["dept", "mode", "owner", "title", "year"]);
	});
});

describe("checkVariablesJson (F2-T02)", () => {
	it("accepts dependsOn and previews it", () => {
		const check = checkVariablesJson(variables, json([variables[0], { ...variables[1], dependsOn: "dept" }]), []);
		expect(check.errors).toEqual([]);
		expect(check.next?.[1].dependsOn).toBe("dept");
		expect(check.changes).toContain("修改 owner（上级变量 无 → dept）");
		expect(checkVariablesJson(variables, variablesJsonText(variables), []).changes).toEqual([]);
	});

	it("rejects a non-array, missing or duplicate keys", () => {
		expect(checkVariablesJson(variables, "{}", []).errors).toEqual(["内容必须是变量数组"]);
		expect(checkVariablesJson(variables, json([{ label: "x" }]), []).errors).toEqual(["第 1 个变量缺少 key"]);
		expect(checkVariablesJson(variables, json([variables[0], variables[0]]), []).errors).toEqual([
			"变量 key 重复：dept",
		]);
		expect(checkVariablesJson(variables, json([{ key: "1bad" }]), []).errors).toEqual(["变量 key 不合规：1bad"]);
	});

	it("rejects a parent that does not exist, itself, or a loop", () => {
		expect(checkVariablesJson(variables, json([{ ...variables[0], dependsOn: "nope" }]), []).errors).toEqual([
			"dept 的上级变量 nope 不存在",
		]);
		expect(checkVariablesJson(variables, json([{ ...variables[0], dependsOn: "dept" }]), []).errors).toEqual([
			"dept 不能以自己为上级变量",
		]);
		const loop = checkVariablesJson(
			variables,
			json([
				{ ...variables[0], dependsOn: "owner" },
				{ ...variables[1], dependsOn: "dept" },
			]),
			[],
		);
		expect(loop.errors).toEqual(["上级变量形成循环：dept → owner → dept"]);
	});

	it("warns when a removed variable is still used by a component", () => {
		const check = checkVariablesJson(variables, json([variables[0]]), [filter]);
		expect(check.warnings).toEqual(["删除的变量 owner 仍被组件引用，相关组件可能失效"]);
		expect(check.changes).toEqual(["删除 owner"]);
	});
});
