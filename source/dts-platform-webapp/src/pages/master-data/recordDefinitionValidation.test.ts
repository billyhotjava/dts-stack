import { expect, it } from "vitest";
import type { ObjectDefinition, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";
import { validateRecordField } from "./recordDefinitionValidation";

const approved: ObjectDefinitionField = {
	code: "approved",
	label: "已确认",
	dataType: "BOOLEAN",
	required: false,
	maxLength: null,
	reference: null,
};
const amount: ObjectDefinitionField = {
	code: "amount",
	label: "决算金额",
	dataType: "DECIMAL",
	required: false,
	maxLength: null,
	reference: null,
	precision: 24,
	scale: 4,
	minValue: "9007199254740993.0001",
	maxValue: "9007199254740993.0003",
};
const start: ObjectDefinitionField = {
	code: "started_on",
	label: "开始日期",
	dataType: "DATE",
	required: false,
	maxLength: null,
	reference: null,
};
const end: ObjectDefinitionField = {
	...start,
	code: "ended_on",
	label: "结束日期",
	minValue: "2026-01-01",
	maxValue: "2026-12-31",
};
const definition: ObjectDefinition = {
	name: "业务台账",
	businessKey: "item_key",
	fields: [amount, approved, start, end],
	rules: [
		{
			type: "REQUIRED_WHEN",
			field: "amount",
			when: { field: "approved", op: "EQ", values: [true] },
			message: "请填写已确认条目的决算金额",
		},
		{ type: "COMPARE", left: "ended_on", op: "GE", right: "started_on", message: "结束日期不能早于开始日期" },
	],
};

it("compares decimal bounds as exact text above the JavaScript safe integer", () => {
	expect(validateRecordField(definition, amount, "9007199254740993.0002", () => null)).toBeUndefined();
	expect(validateRecordField(definition, amount, "9007199254740993.000200", () => null)).toBeUndefined();
	expect(validateRecordField(definition, amount, "9007199254740993.0004", () => null)).toContain("取值范围");
	expect(validateRecordField(definition, amount, "9007199254740993.00001", () => null)).toContain("小数位数");
});

it("checks conditions and dates from the configured rules without changing field codes", () => {
	expect(validateRecordField(definition, amount, null, () => true)).toBe("请填写已确认条目的决算金额");
	expect(validateRecordField(definition, amount, null, () => false)).toBeUndefined();
	expect(validateRecordField(definition, end, "2026-01-03", () => "2026-01-02")).toBeUndefined();
	expect(validateRecordField(definition, end, "2026-01-01", () => "2026-01-02")).toBe("结束日期不能早于开始日期");
	expect(validateRecordField(definition, end, "2027-01-01", () => null)).toContain("取值范围");
});

it("evaluates a condition against the normalized business key", () => {
	const rule = {
		type: "REQUIRED_WHEN",
		field: "amount",
		when: { field: "item_key", op: "EQ", values: ["A-001"] },
		message: "此业务项须填写决算金额",
	} as const;
	const withKeyCondition: ObjectDefinition = {
		...definition,
		rules: [{ ...rule, when: { ...rule.when, values: [...rule.when.values] } }],
	};
	expect(validateRecordField(withKeyCondition, amount, null, () => " a-001 ")).toBe("此业务项须填写决算金额");
});
