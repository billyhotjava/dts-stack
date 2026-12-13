// @vitest-environment jsdom
import { expect, it, vi } from "vitest";
import type { FillTargetColumn } from "@/api/fillingApi";
import { fieldsFromColumns, mappingError } from "./FillFormEditor";

vi.mock("@/api/apiClient", () => ({ default: {} }));

const columns: FillTargetColumn[] = [
	{ name: "id", type: "NUMBER", sqlType: "int8", required: false, writable: false, hasDefault: true },
	{
		name: "title",
		label: "项目名称",
		type: "STRING",
		sqlType: "varchar",
		required: true,
		writable: true,
		hasDefault: false,
	},
	{ name: "amount", type: "NUMBER", sqlType: "numeric", required: false, writable: true, hasDefault: false },
];
it("仅生成可写字段，重命名填报字段时保留目标列", () => {
	const fields = fieldsFromColumns(columns);
	expect(fields.map((field) => field.name)).toEqual(["title", "amount"]);
	expect(fields[0]).toMatchObject({ label: "项目名称", targetColumn: "title", required: true });
	expect(mappingError([{ ...fields[0], name: "project", type: "ENUM" }], columns)).toBe("");
});
it("阻止重复、漏填、改名失效和类型不匹配的映射", () => {
	const [title, amount] = fieldsFromColumns(columns);
	expect(mappingError([title, title], columns)).toContain("重复");
	expect(mappingError([amount], columns)).toContain("缺少");
	expect(mappingError([{ ...title, required: false }], columns)).toContain("必填");
	expect(mappingError([{ ...title, type: "DATE" }], columns)).toContain("不匹配");
	expect(mappingError([{ ...title, targetColumn: "removed" }], columns)).toContain("可写");
});
