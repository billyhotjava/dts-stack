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
	expect(() => parseObjectDefinitionFile(JSON.stringify({ name: "业务档案", businessKey: "item_code" }))).toThrow(
		"ownerDepartmentField",
	);
});
