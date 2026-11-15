// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import {
	expressionFromSteps,
	expressionSteps,
	fieldExpressionIssue,
	fieldExpressionsFromSettings,
} from "./modelFieldExpressions";
import { removeFieldReferences } from "./modelFieldSources";
import { modelTransformationSettings } from "./modelTransformationSettings";
import { applyModelDraftFieldPatch, emptyModelDraft } from "./modelWorkbenchService";

const expression = () =>
	expressionFromSteps([{ function: "TRIM" }, { function: "EMPTY_TO_NULL" }, { function: "COALESCE", value: "0000" }]);
const draft = () => ({
	...(emptyModelDraft("fact", {
		domains: [],
		implementationCapabilities: {
			inputModesByModelType: { FACT: ["UPSTREAM_MODEL"] },
			loadStrategies: ["FULL"],
			materializationsByLoadStrategy: { FULL: ["table"] },
		},
	} as never) as import("./modelWorkbenchService").ModelSpecDraft),
	fields: [{ name: "code", dataType: "varchar(32)", nullable: true, role: "ATTRIBUTE" as const }],
	fieldExpressions: { version: 1 as const, fields: [{ targetField: "code", expression: expression() }] },
});
describe("text cleaning in the canonical implementation settings", () => {
	it("round trips the ordered expression without changing leading zeros", () => {
		const rule = expression();
		expect(expressionSteps(rule)).toEqual([
			{ function: "TRIM" },
			{ function: "EMPTY_TO_NULL" },
			{ function: "COALESCE", value: "0000" },
		]);
		const d = draft();
		const settings = modelTransformationSettings(d, {});
		expect(fieldExpressionsFromSettings(settings)).toEqual(d.fieldExpressions);
		expect(fieldExpressionsFromSettings(settings)).not.toBe(d.fieldExpressions);
	});
	it("does not introduce a second source field reference", () => {
		expect(JSON.stringify(expression())).not.toContain("src_");
	});
	it("moves target bindings when renamed and deletes them with the field", () => {
		const d = draft();
		const renamed = applyModelDraftFieldPatch(d, 0, { name: "new_code" });
		expect(renamed.fieldExpressions?.fields[0].targetField).toBe("new_code");
		expect(removeFieldReferences(renamed, "new_code").fieldExpressions).toBeNull();
	});
	it("blocks aggregation and missing targets instead of silently ignoring expressions", () => {
		expect(fieldExpressionIssue({ ...draft(), fields: [] })).toContain("目标字段");
		expect(
			fieldExpressionIssue({
				...draft(),
				aggregations: [{ targetField: "code", function: "COUNT", sourceField: "src_0.code", distinct: false }],
			}),
		).toContain("聚合");
	});
	it("rejects unsupported server capabilities and retains explicit deletion", () => {
		expect(() => modelTransformationSettings(draft(), {}, { settingKeys: [] } as never)).toThrow("清洗");
		expect(
			modelTransformationSettings(
				{ ...draft(), fieldExpressions: null },
				{ fieldExpressions: draft().fieldExpressions },
			),
		).not.toHaveProperty("fieldExpressions");
	});
	it("rejects malformed persisted data and keeps future function nodes readable", () => {
		expect(() => fieldExpressionsFromSettings({ fieldExpressions: { version: 2, fields: [] } })).toThrow();
		expect(expressionSteps({ kind: "CALL", function: "FUTURE", arguments: [{ kind: "INPUT" }] })).toEqual([
			{ function: "FUTURE" },
		]);
	});
});
