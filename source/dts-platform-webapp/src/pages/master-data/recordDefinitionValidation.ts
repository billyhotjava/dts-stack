import type { BusinessRecordValues } from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";

type RecordValue = BusinessRecordValues[string] | undefined;
const integerFormat = /^-?[0-9]{1,38}$/;
const decimalFormat = /^-?[0-9]{1,38}(?:\.[0-9]{1,38})?$/;
const dateFormat = /^[0-9]{4}-[0-9]{2}-[0-9]{2}$/;

export const normalizeRecordValue = (value: RecordValue) =>
	typeof value === "string" ? value.trim() || null : (value ?? null);

function compareFieldValues(field: ObjectDefinitionField, left: string, right: string) {
	if (field.dataType === "DATE") {
		return dateFormat.test(left) && dateFormat.test(right) ? left.localeCompare(right) : undefined;
	}
	const format = field.dataType === "INTEGER" ? integerFormat : decimalFormat;
	if (!format.test(left) || !format.test(right)) return undefined;
	const [leftWhole, leftFraction = ""] = left.split(".");
	const [rightWhole, rightFraction = ""] = right.split(".");
	const scale = Math.max(leftFraction.length, rightFraction.length);
	const first = BigInt(leftWhole + leftFraction.padEnd(scale, "0"));
	const second = BigInt(rightWhole + rightFraction.padEnd(scale, "0"));
	return first < second ? -1 : first > second ? 1 : 0;
}

export function validateRecordField(
	definition: ObjectDefinition,
	field: ObjectDefinitionField,
	input: RecordValue,
	readValue: (code: string) => RecordValue,
): string | undefined {
	const value = normalizeRecordValue(input);
	if (value == null) {
		if (field.required || field.code === definition.businessKey) return `请填写${field.label}`;
		for (const rule of definition.rules ?? []) {
			if (rule.type !== "REQUIRED_WHEN" || rule.field !== field.code) continue;
			const sourceValue = normalizeRecordValue(readValue(rule.when.field));
			const actual =
				rule.when.field === definition.businessKey && typeof sourceValue === "string"
					? sourceValue.toUpperCase()
					: sourceValue;
			if (actual == null) continue;
			if (rule.when.op === "NOT_EMPTY") return rule.message;
			const conditionField = definition.fields.find(({ code }) => code === rule.when.field);
			const numeric = conditionField?.dataType === "INTEGER" || conditionField?.dataType === "DECIMAL";
			if (
				rule.when.values.some((expected) =>
					numeric ? compareFieldValues(conditionField, String(actual), String(expected)) === 0 : actual === expected,
				)
			)
				return rule.message;
		}
		return;
	}

	const text = String(value);
	if (field.dataType === "INTEGER" && !integerFormat.test(text)) return `${field.label}须填写整数`;
	if (field.dataType === "DECIMAL") {
		if (!decimalFormat.test(text)) return `${field.label}须填写十进制小数`;
		const [whole, rawFraction = ""] = text.replace(/^-/, "").split(".");
		const fraction = rawFraction.replace(/0+$/, "");
		const precision = field.precision ?? 38;
		const scale = field.scale ?? Math.min(18, precision);
		const integerDigits = whole.replace(/^0+/, "").length;
		const significantDigits = Math.max(1, (whole + fraction).replace(/^0+/, "").length);
		if (fraction.length > scale || significantDigits > precision || integerDigits > precision - (field.scale ?? 0)) {
			return `${field.label}超出定义的小数精度或小数位数`;
		}
	}
	if (field.dataType === "DATE" && !dateFormat.test(text)) return `${field.label}须填写有效日期`;
	const minimum = field.minValue == null ? undefined : compareFieldValues(field, text, field.minValue);
	const maximum = field.maxValue == null ? undefined : compareFieldValues(field, text, field.maxValue);
	if ((minimum !== undefined && minimum < 0) || (maximum !== undefined && maximum > 0))
		return `${field.label}超出定义的取值范围`;

	for (const rule of definition.rules ?? []) {
		if (rule.type !== "COMPARE" || rule.left !== field.code) continue;
		const right = normalizeRecordValue(readValue(rule.right));
		const order = right == null ? undefined : compareFieldValues(field, text, String(right));
		if (
			order !== undefined &&
			!{ LT: order < 0, LE: order <= 0, EQ: order === 0, GE: order >= 0, GT: order > 0 }[rule.op]
		) {
			return rule.message;
		}
	}
}
