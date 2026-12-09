import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { parseObjectDefinitionFile } from "./objectDefinitionFile";

const delivery = new URL("../../../../../docs/delivery-v2.2.5/mdm-object-definitions/", import.meta.url);

it.each(["supplier.json", "contract.json", "project.json"])("accepts the delivered %s definition", (file) => {
	const text = readFileSync(new URL(file, delivery), "utf8");
	const result = parseObjectDefinitionFile(text);
	expect(result.objectCode).toMatch(/^[A-Z][A-Z0-9_]*$/);
	expect(result.definition.fields.some(({ code }) => code === result.definition.ownerDepartmentField)).toBe(true);
	expect(parseObjectDefinitionFile("\uFEFF" + JSON.stringify(JSON.parse(text).definition))).toEqual({
		definition: result.definition,
	});
});

it("reports invalid JSON or the field path for an invalid definition", () => {
	expect(() => parseObjectDefinitionFile("{")).toThrow("无法读取 JSON 定义");
	expect(() => parseObjectDefinitionFile(String.raw`{"name":"未闭合\"9007199254740993`)).toThrow("无法读取 JSON 定义");
	expect(() => parseObjectDefinitionFile(JSON.stringify({ name: "业务档案", businessKey: "item_code" }))).toThrow(
		"ownerDepartmentField",
	);
});

it("preserves the optional numbering rule in both registration and plain definition files", () => {
	const registration = parseObjectDefinitionFile(readFileSync(new URL("supplier.json", delivery), "utf8"));
	const codeRule = { prefix: "WL-", serialWidth: 6 };
	const definition = { ...registration.definition, codeRule };
	expect(parseObjectDefinitionFile(JSON.stringify({ ...registration, definition })).definition.codeRule).toEqual(
		codeRule,
	);
	expect(parseObjectDefinitionFile(JSON.stringify(definition)).definition.codeRule).toEqual(codeRule);
	expect(parseObjectDefinitionFile(JSON.stringify({ ...definition, codeRule: null })).definition.codeRule).toBeNull();
	expect(() =>
		parseObjectDefinitionFile(JSON.stringify({ ...definition, codeRule: { ...codeRule, serialWidth: 19 } })),
	).toThrow("codeRule.serialWidth");
});

function definitionWithConditionValue(literal: string) {
	const { definition } = parseObjectDefinitionFile(readFileSync(new URL("contract.json", delivery), "utf8"));
	return JSON.stringify({
		...definition,
		rules: [
			{
				type: "REQUIRED_WHEN",
				field: "contract_no",
				when: { field: "signed_amount_wan", op: "EQ", values: ["NUMERIC_LITERAL"] },
				message: "填写合同编号",
			},
		],
	}).replace('"NUMERIC_LITERAL"', literal);
}

it.each(["9007199254740993", "0.10000000000000001"])(
	"rejects unquoted numeric conditions that lose digits: %s",
	(literal) => {
		expect(() => parseObjectDefinitionFile(definitionWithConditionValue(literal))).toThrow("双引号");
		const parsed = parseObjectDefinitionFile(definitionWithConditionValue(JSON.stringify(literal)));
		expect(parsed.definition.rules?.[0]).toMatchObject({ when: { values: [literal] } });
	},
);

it.each(["25", "0.125"])("accepts numeric conditions with a stable decimal representation: %s", (literal) => {
	const parsed = parseObjectDefinitionFile(definitionWithConditionValue(literal));
	expect(parsed.definition.rules?.[0]).toMatchObject({ when: { values: [Number(literal)] } });
});
