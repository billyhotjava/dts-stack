import { Descriptions, Tag } from "antd";
import dayjs from "dayjs";
import type { DefinitionVersion, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { FIELD_REFERENCES, FIELD_TYPES } from "./ProjectArchiveDefinitionEditor";

const detailText = (value?: string | null) => value?.trim() || "—";

export const versionTime = (value?: string | null) => (value ? dayjs(value).format("YYYY-MM-DD HH:mm") : "—");

type DisplayedField = {
	code: string;
	label: string;
	rules: string;
	reference: string;
	allowedValues: string;
	description: string;
};

function displayField(field: ObjectDefinitionField): DisplayedField {
	const type = FIELD_TYPES.find(({ value }) => value === field.dataType)?.label ?? field.dataType;
	const length = field.maxLength == null ? "" : ` · 最长 ${field.maxLength} 字符`;
	return {
		code: field.code,
		label: field.label,
		rules: `${type} · ${field.required ? "必填" : "可选"}${length}`,
		reference: FIELD_REFERENCES.find(({ value }) => value === field.reference)?.label ?? "—",
		allowedValues: [...(field.allowedValues ?? [])].sort().join("、") || "—",
		description: detailText(field.description),
	};
}

type FieldRow = { code: string; current?: DisplayedField; previous?: DisplayedField };

function diffValue(current?: string, previous?: string) {
	if (current == null || previous == null || current === previous) return current ?? previous ?? "—";
	return (
		<div className="space-y-0.5">
			<div className="break-words">{current}</div>
			<div className="break-words text-xs text-gray-500">原值 {previous}</div>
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
			const changed = Object.entries(current).some(([key, value]) => previous[key as keyof DisplayedField] !== value);
			return changed ? <Tag color="gold">修改</Tag> : "—";
		},
	},
];

export function ProjectArchiveVersionDetails({
	version,
	baseline,
}: {
	version: DefinitionVersion;
	baseline?: DefinitionVersion;
}) {
	const { definition } = version;
	const previous = baseline?.definition;
	const currentFields = new Map(definition.fields.map((field) => [field.code, displayField(field)]));
	const previousFields = new Map(previous?.fields.map((field) => [field.code, displayField(field)]));
	const codes = new Set([...currentFields.keys(), ...previousFields.keys()]);
	const rows = Array.from(codes, (code) => ({
		code,
		current: currentFields.get(code),
		previous: previousFields.get(code),
	}));
	return (
		<section aria-label={`版本 ${version.version} 定义`} className="space-y-4">
			<Descriptions size="small" column={{ xs: 1, sm: 2 }} bordered>
				<Descriptions.Item label="对象名称">{diffValue(definition.name, previous?.name)}</Descriptions.Item>
				<Descriptions.Item label="业务主键">
					{diffValue(definition.businessKey, previous?.businessKey)}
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
		</section>
	);
}
