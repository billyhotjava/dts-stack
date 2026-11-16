import type {
	ModelFieldExpressionNode,
	ModelFieldExpressions,
} from "@/features/modeling/contracts/modelImplementationContract";
import type { ModelSpecDraft } from "./modelWorkbenchService";
import { readModelReferenceCodeRule } from "@/api/modelReferenceCodeApi";

export type TextCleaningStep = { function: string; value?: string };
export const DECIMAL_TEXT_FORMATS = [
	{ value: "PLAIN", label: "十进制数值（12340.50）" },
	{ value: "COMMA_GROUPED", label: "允许标准千分位（12,340.50）" },
] as const;
export const TIMESTAMP_TEXT_FORMATS = [
	{ value: "LOCAL_ISO", label: "本地日期时间（2026-11-16 10:30:00）" },
	{ value: "LOCAL_SLASH", label: "本地日期时间（2026/11/16 10:30:00）" },
	{ value: "ISO_OFFSET", label: "带偏移量的日期时间（+08:00或Z）" },
] as const;
export const DATE_TEXT_FORMATS = [
	{ value: "AUTO_YMD", label: "自动识别年月日（-、/、8位）" },
	{ value: "YYYY-MM-DD", label: "年-月-日（2026-11-16）" },
	{ value: "YYYY/MM/DD", label: "年/月/日（2026/11/16）" },
	{ value: "YYYYMMDD", label: "年月日8位（20261116）" },
] as const;

const object = (value: unknown): value is Record<string, unknown> =>
	Boolean(value) && typeof value === "object" && !Array.isArray(value);
const keys = (value: Record<string, unknown>, expected: string[]) =>
	Object.keys(value).length === expected.length && expected.every((key) => key in value);
const nodeIssue = (value: unknown, depth = 0): string | null => {
	if (depth > 8) return "清洗规则最多支持8层函数";
	if (!object(value)) return "清洗表达式格式无效";
	if (value.kind === "INPUT" && keys(value, ["kind"])) return null;
	if (
		value.kind !== "CALL" ||
		!keys(value, ["kind", "function", "arguments"]) ||
		typeof value.function !== "string" ||
		!Array.isArray(value.arguments) ||
		value.arguments.length < 1 ||
		value.arguments.length > 2
	)
		return "清洗表达式格式无效";
	const inputIssue = nodeIssue(value.arguments[0], depth + 1);
	if (inputIssue) return inputIssue;
	if (value.arguments.length === 2) {
		const literal = value.arguments[1];
		if (
			!object(literal) ||
			!keys(literal, ["kind", "value"]) ||
			literal.kind !== "LITERAL" ||
			typeof literal.value !== "string" ||
			literal.value.length > (value.function === "MAP_REFERENCE_CODE" ? 262144 : 1024) ||
			literal.value.includes("\u0000") ||
			/\{[{%#]/.test(literal.value)
		)
			return "清洗默认文本无效，不能包含模板标记，且最多1024个字符";
	}
	return null;
};
const configIssue = (value: unknown): string | null => {
	if (
		!object(value) ||
		!keys(value, ["version", "fields"]) ||
		value.version !== 1 ||
		!Array.isArray(value.fields) ||
		!value.fields.length ||
		value.fields.length > 200
	)
		return "已保存的字段清洗格式或版本无效";
	const seen = new Set<string>();
	for (const binding of value.fields) {
		if (
			!object(binding) ||
			!keys(binding, ["targetField", "expression"]) ||
			typeof binding.targetField !== "string" ||
			!/^[A-Za-z_][A-Za-z0-9_]*$/.test(binding.targetField) ||
			seen.has(binding.targetField)
		)
			return "清洗目标字段无效或重复";
		seen.add(binding.targetField);
		const issue = nodeIssue(binding.expression);
		if (issue) return `${binding.targetField}：${issue}`;
	}
	return null;
};
export const fieldExpressionsFromSettings = (settings?: Record<string, unknown>): ModelFieldExpressions | null => {
	const value = settings?.fieldExpressions;
	if (value == null) return null;
	const issue = configIssue(value);
	if (issue) throw new Error(issue);
	return JSON.parse(JSON.stringify(value)) as ModelFieldExpressions;
};
export const fieldExpressionIssue = (draft: ModelSpecDraft): string | null => {
	if (!draft.fieldExpressions) return null;
	const issue = configIssue(draft.fieldExpressions);
	if (issue) return issue;
	if (draft.aggregations.length) return "字段清洗暂不支持与聚合同时配置，请先拆成独立模型";
	if (draft.implementationInputMode === "GENERATED") return "生成类输入暂不支持字段清洗";
	const names = new Set(draft.fields.map((field) => field.name));
	if (draft.fieldExpressions.fields.some((binding) => !names.has(binding.targetField)))
		return "清洗目标字段不存在，请调整规则";
	for (const binding of draft.fieldExpressions.fields) {
		const steps = expressionSteps(binding.expression);
		if (steps?.some((step) => step.function === "MAP_REFERENCE_CODE")) {
			if (steps.some((step) => step.function === "MAP_REFERENCE_CODE" && !readModelReferenceCodeRule(step.value)))
				return `字段 ${binding.targetField} 请先固定参考码表版本与映射`;
			const field = draft.fields.find((item) => item.name === binding.targetField);
			const source =
				draft.fieldMappings.find((mapping) => mapping.targetField === binding.targetField)?.sourceField ??
				binding.targetField;
			const cast = draft.casts[binding.targetField] ?? draft.casts[source];
			if (
				!field ||
				!/^(string|text|varchar(?:\s*\(\s*[0-9]+\s*\))?|character varying(?:\s*\(\s*[0-9]+\s*\))?)$/i.test(
					field.dataType.trim(),
				) ||
				(cast && cast !== "string")
			)
				return `字段 ${binding.targetField} 的标准编码须保存为文本，避免丢失前导零`;
		}
		if (
			!steps?.some(
				(step) =>
					step.function === "PARSE_DATE" || step.function === "PARSE_DECIMAL" || step.function === "PARSE_TIMESTAMP",
			)
		)
			continue;
		const field = draft.fields.find((item) => item.name === binding.targetField);
		if (!field) continue;
		const type = field.dataType.trim().toLowerCase().replace(/\s+/g, " ");
		const supported =
			/^(string|text|varchar(?:\s*\(\s*[0-9]+\s*\))?|character varying(?:\s*\(\s*[0-9]+\s*\))?|date|timestamp(?: without time zone)?|datetime)$/.test(
				type,
			);
		const source =
			draft.fieldMappings.find((mapping) => mapping.targetField === binding.targetField)?.sourceField ??
			binding.targetField;
		const cast = draft.casts[binding.targetField] ?? draft.casts[source];
		for (const step of steps.filter((item) => item.function === "PARSE_TIMESTAMP")) {
			const offset = step.value === "ISO_OFFSET";
			const textType = /^(string|text|varchar(?:\s*\(\s*[0-9]+\s*\))?|character varying(?:\s*\(\s*[0-9]+\s*\))?)$/.test(
				type,
			);
			const timeType = offset
				? /^(timestamptz|timestamp with time zone)$/.test(type)
				: /^(timestamp(?: without time zone)?|datetime)$/.test(type);
			if ((!textType && !timeType) || (cast && !(offset ? ["string"] : ["string", "timestamp"]).includes(cast))) {
				return `字段 ${binding.targetField} 的日期时间格式、目标时区类型与转换不一致`;
			}
		}
		if (
			steps.some((step) => step.function === "PARSE_DATE") &&
			(!supported || (cast && !["string", "date", "timestamp"].includes(cast)))
		)
			return `字段 ${binding.targetField} 的日期解析需要文本、日期或不带时区的时间类型及对应转换`;
		if (
			steps.some((step) => step.function === "PARSE_DECIMAL") &&
			(!/^(string|text|varchar(?:\s*\(\s*[0-9]+\s*\))?|character varying(?:\s*\(\s*[0-9]+\s*\))?|(?:decimal|numeric)(?:\s*\(\s*[0-9]+\s*,\s*[0-9]+\s*\))?)$/.test(
				type,
			) ||
				(cast && !["string", "decimal"].includes(cast)))
		)
			return `字段 ${binding.targetField} 的金额解析需要文本或十进制数值类型及对应转换`;
	}
	return null;
};
export const expressionFromSteps = (steps: TextCleaningStep[]): ModelFieldExpressionNode =>
	steps.reduce<ModelFieldExpressionNode>(
		(expression, step) => ({
			kind: "CALL",
			function: step.function,
			arguments:
				step.function === "COALESCE" || step.function === "MAP_REFERENCE_CODE"
					? [expression, { kind: "LITERAL", value: step.value ?? "" }]
					: step.function === "PARSE_DATE"
						? [expression, { kind: "LITERAL", value: step.value ?? "AUTO_YMD" }]
						: step.function === "PARSE_DECIMAL"
							? [expression, { kind: "LITERAL", value: step.value ?? "PLAIN" }]
							: step.function === "PARSE_TIMESTAMP"
								? [expression, { kind: "LITERAL", value: step.value ?? "LOCAL_ISO" }]
								: [expression],
		}),
		{ kind: "INPUT" },
	);
export const expressionSteps = (node: ModelFieldExpressionNode): TextCleaningStep[] | null => {
	if (nodeIssue(node)) return null;
	if (node.kind === "INPUT") return [];
	if (node.kind !== "CALL") return null;
	const before = expressionSteps(node.arguments[0]);
	if (!before) return null;
	if (node.arguments.length === 2) {
		const literal = node.arguments[1];
		if (literal.kind !== "LITERAL") return null;
		if (
			node.function === "COALESCE" ||
			node.function === "MAP_REFERENCE_CODE" ||
			(node.function === "PARSE_DATE" && DATE_TEXT_FORMATS.some((format) => format.value === literal.value)) ||
			(node.function === "PARSE_DECIMAL" && DECIMAL_TEXT_FORMATS.some((format) => format.value === literal.value)) ||
			(node.function === "PARSE_TIMESTAMP" && TIMESTAMP_TEXT_FORMATS.some((format) => format.value === literal.value))
		)
			return [...before, { function: node.function, value: literal.value }];
		return null;
	}
	return node.function === "COALESCE" ||
		node.function === "MAP_REFERENCE_CODE" ||
		node.function === "PARSE_DATE" ||
		node.function === "PARSE_DECIMAL" ||
		node.function === "PARSE_TIMESTAMP"
		? null
		: [...before, { function: node.function }];
};
export const replaceFieldExpression = (
	config: ModelFieldExpressions | null | undefined,
	targetField: string,
	expression: ModelFieldExpressionNode | null,
): ModelFieldExpressions | null => {
	const fields = (config?.fields || []).filter((binding) => binding.targetField !== targetField);
	if (expression) fields.push({ targetField, expression });
	return fields.length ? { version: 1, fields } : null;
};
