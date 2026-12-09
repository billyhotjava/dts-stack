import { Descriptions, Tag } from "antd";
import dayjs from "dayjs";
import type {
	DefinitionVersion,
	ObjectCodeRule,
	ObjectDefinitionField,
	ObjectDefinitionRule,
} from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { firstObjectCodeExample } from "./objectCodeRule";
import { FIELD_REFERENCES, FIELD_TYPES } from "./ObjectDefinitionEditor";

const detailText = (value?: string | null) => value?.trim() || "—";

export const versionTime = (value?: string | null) => (value ? dayjs(value).format("YYYY-MM-DD HH:mm") : "—");

type DisplayedField = {
	code: string;
	label: string;
	rules: string;
	reference: string;
	allowedValues: string[];
	description: string;
};

function displayField(field: ObjectDefinitionField): DisplayedField {
	const type = FIELD_TYPES.find(({ value }) => value === field.dataType)?.label ?? field.dataType;
	const rules = [type, field.required ? "必填" : "可选"];
	if (field.maxLength != null) rules.push(`最长 ${field.maxLength} 字符`);
	if (field.precision != null) rules.push(`精度 ${field.precision}`);
	if (field.scale != null) rules.push(`小数位 ${field.scale}`);
	if (field.minValue != null) rules.push(`最小值 ${field.minValue}`);
	if (field.maxValue != null) rules.push(`最大值 ${field.maxValue}`);
	if (field.pattern) rules.push(`格式 ${field.pattern}`);
	return {
		code: field.code,
		label: field.label,
		rules: rules.join(" · "),
		reference: FIELD_REFERENCES.find(({ value }) => value === field.reference)?.label ?? "—",
		allowedValues: [...(field.allowedValues ?? [])].sort(),
		description: detailText(field.description),
	};
}

const comparisonLabels = { LT: "<", LE: "≤", EQ: "=", GE: "≥", GT: ">" };
const conditionLabels = { EQ: "等于", IN: "属于", NOT_EMPTY: "非空" };
const literalText = (value: string | number | boolean) => JSON.stringify(value);

function describeRule(rule: ObjectDefinitionRule) {
	if (rule.type === "COMPARE") return `${rule.left} ${comparisonLabels[rule.op]} ${rule.right}：${rule.message}`;
	const when = rule.when;
	const values = when.op === "NOT_EMPTY" ? "" : ` ${when.values.map(literalText).join("、")}`;
	const effect = rule.type === "UNIQUE_WHEN" ? "不可重复" : "必填";
	return `当 ${when.field} ${conditionLabels[when.op]}${values} 时，${rule.field} ${effect}：${rule.message}`;
}

function ruleKey(rule: ObjectDefinitionRule) {
	if (rule.type === "COMPARE") {
		return JSON.stringify([rule.type, rule.left, rule.op, rule.right, rule.message]);
	}
	const { field, op, values } = rule.when;
	return JSON.stringify([rule.type, rule.field, field, op, values.map(literalText).sort(), rule.message]);
}

function changedRules(current: ObjectDefinitionRule[], previous: ObjectDefinitionRule[]) {
	const counts = new Map<string, number>();
	for (const rule of previous) {
		const key = ruleKey(rule);
		counts.set(key, (counts.get(key) ?? 0) + 1);
	}
	return current.map((rule) => {
		const key = ruleKey(rule);
		const count = counts.get(key) ?? 0;
		if (count === 0) return true;
		counts.set(key, count - 1);
		return false;
	});
}

type FieldRow = { code: string; current?: DisplayedField; previous?: DisplayedField };
type FieldValue = DisplayedField[keyof DisplayedField];

function sameValue(current: FieldValue, previous: FieldValue) {
	if (Array.isArray(current) && Array.isArray(previous)) {
		return current.length === previous.length && current.every((value, index) => value === previous[index]);
	}
	return current === previous;
}

function fieldValue(value?: FieldValue) {
	return Array.isArray(value) ? value.map(literalText).join("、") || "—" : (value ?? "—");
}

function diffValue(current?: FieldValue, previous?: FieldValue) {
	if (current == null || previous == null || sameValue(current, previous)) return fieldValue(current ?? previous);
	return (
		<div className="space-y-0.5">
			<div className="break-words">{fieldValue(current)}</div>
			<div className="break-words text-xs text-gray-500">原值 {fieldValue(previous)}</div>
		</div>
	);
}

const columns = [
	{ title: "字段编码", dataIndex: "code", width: 140 },
	...(
		[
			["字段名称", "label", 120],
			["字段约束", "rules", 175],
			["引用目录", "reference", 105],
			["允许值", "allowedValues", 130],
			["字段说明", "description", 180],
		] as const
	).map(([title, key, width]) => ({
		title,
		key,
		width,
		render: (_: unknown, { current, previous }: FieldRow) => diffValue(current?.[key], previous?.[key]),
	})),
] satisfies CompactColumns<FieldRow>;

const comparisonColumns: CompactColumns<FieldRow> = [
	...columns,
	{
		title: "变更",
		key: "change",
		width: 90,
		render: (_, { current, previous }) => {
			if (!previous) return <Tag color="green">新增</Tag>;
			if (!current) return <Tag color="red">删除</Tag>;
			const changed = Object.entries(current).some(
				([key, value]) => !sameValue(value, previous[key as keyof DisplayedField]),
			);
			return changed ? <Tag color="gold">修改</Tag> : "—";
		},
	},
];

export function ObjectDefinitionVersionDetails({
	version,
	baseline,
}: {
	version: DefinitionVersion;
	baseline?: DefinitionVersion;
}) {
	const { definition } = version;
	const previous = baseline?.definition;
	const codeMode = (rule?: ObjectCodeRule | null) =>
		rule
			? `自动取号 · 前缀 ${rule.prefix} · ${rule.serialWidth} 位流水 · 示例 ${firstObjectCodeExample(rule)}`
			: "手工录入";
	const currentFields = new Map(definition.fields.map((field) => [field.code, displayField(field)]));
	const previousFields = new Map(previous?.fields.map((field) => [field.code, displayField(field)]));
	const codes = new Set([...currentFields.keys(), ...previousFields.keys()]);
	const rows = Array.from(codes, (code) => ({
		code,
		current: currentFields.get(code),
		previous: previousFields.get(code),
	}));
	const currentRules = definition.rules ?? [];
	const previousRules = previous?.rules ?? [];
	const added = previous ? changedRules(currentRules, previousRules) : [];
	const deleted = previous ? changedRules(previousRules, currentRules) : [];
	const removed = previousRules.filter((_, index) => deleted[index]);
	const roleValue = (code?: string | null) => detailText(code);
	return (
		<section aria-label={`版本 ${version.version} 定义`} className="space-y-4">
			<Descriptions size="small" column={{ xs: 1, sm: 2 }} bordered>
				<Descriptions.Item label="对象名称">{diffValue(definition.name, previous?.name)}</Descriptions.Item>
				<Descriptions.Item label="业务主键">
					{diffValue(definition.businessKey, previous?.businessKey)}
				</Descriptions.Item>
				<Descriptions.Item label="业务编码方式">
					{diffValue(codeMode(definition.codeRule), previous ? codeMode(previous.codeRule) : undefined)}
				</Descriptions.Item>
				<Descriptions.Item label="归口部门字段">
					{diffValue(roleValue(definition.ownerDepartmentField), previous && roleValue(previous.ownerDepartmentField))}
				</Descriptions.Item>
				<Descriptions.Item label="密级字段">
					{diffValue(roleValue(definition.classificationField), previous && roleValue(previous.classificationField))}
				</Descriptions.Item>
				<Descriptions.Item label="对象说明" span={2}>
					{diffValue(detailText(definition.description), previous ? detailText(previous.description) : undefined)}
				</Descriptions.Item>
				{version.authorId && (
					<Descriptions.Item label="草稿作者">
						<span className="break-all">{version.authorId}</span>
					</Descriptions.Item>
				)}
				{version.submittedAt && (
					<Descriptions.Item label="提交时间">{versionTime(version.submittedAt)}</Descriptions.Item>
				)}
				{version.reviewerId && (
					<Descriptions.Item label="审核账号">
						<span className="break-all">{version.reviewerId}</span>
					</Descriptions.Item>
				)}
				{version.reviewedAt && (
					<Descriptions.Item label="审核时间">{versionTime(version.reviewedAt)}</Descriptions.Item>
				)}
				{version.reviewComment && (
					<Descriptions.Item label="审核意见" span={2}>
						{version.reviewComment}
					</Descriptions.Item>
				)}
			</Descriptions>
			<CompactTable
				rowKey="code"
				columns={baseline ? comparisonColumns : columns}
				dataSource={rows}
				autoSort={false}
				pagination={rows.length > 10 ? { defaultPageSize: 10 } : false}
				scroll={{ x: baseline ? 940 : 850 }}
				locale={{ emptyText: "此版本没有字段" }}
			/>
			<section aria-label="版本校验规则" className="space-y-2">
				<h4 className="m-0 text-sm font-semibold">校验规则</h4>
				{currentRules.length === 0 && removed.length === 0 && (
					<p className="m-0 text-sm text-gray-500">此版本没有校验规则</p>
				)}
				{currentRules.map((rule, index) => (
					<div key={`current-${index}`} className="break-words">
						{added[index] && <Tag color="green">新增</Tag>}
						{describeRule(rule)}
					</div>
				))}
				{removed.map((rule, index) => (
					<div key={`previous-${index}`} className="break-words">
						<Tag color="red">删除</Tag>
						{describeRule(rule)}
					</div>
				))}
			</section>
		</section>
	);
}
