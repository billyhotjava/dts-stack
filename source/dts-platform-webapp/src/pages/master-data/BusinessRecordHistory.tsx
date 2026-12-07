import { Button, Descriptions, Tag } from "antd";
import type {
	BusinessRecordDetail,
	BusinessRecordOperation,
	BusinessRecordVersion,
} from "@/api/services/masterDataBusinessService";
import type { DefinitionStatus, DefinitionVersion, ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { formatBusinessValue } from "./BusinessRecordEditor";
import { versionTime } from "./ObjectDefinitionVersionDetails";

export const recordOperationLabels: Record<BusinessRecordOperation, string> = {
	UPSERT: "新增或修订",
	RETIRE: "退役",
	RESTORE: "恢复",
};

const workflowStates: Record<DefinitionStatus, { label: string; color?: string }> = {
	DRAFT: { label: "草稿" },
	IN_REVIEW: { label: "待审核", color: "blue" },
	APPROVED: { label: "待发布", color: "cyan" },
	REJECTED: { label: "已驳回", color: "red" },
	PUBLISHED: { label: "已发布", color: "green" },
	SUPERSEDED: { label: "历史版本" },
};

export function RecordWorkflowStatus({ status }: { status: DefinitionStatus | null }) {
	if (!status) return "—";
	return <Tag color={workflowStates[status]?.color}>{workflowStates[status]?.label ?? status}</Tag>;
}

interface FieldComparison {
	code: string;
	label: string;
	oldValue: string;
	value: string;
	changed: boolean;
}

function RecordVersionValues({
	definition,
	currentDefinition,
	selected,
	current,
}: {
	definition?: ObjectDefinition;
	currentDefinition?: ObjectDefinition;
	selected: BusinessRecordVersion;
	current?: BusinessRecordVersion;
}) {
	const showComparison = current && current.version !== selected.version;
	const fields = new Map(definition?.fields.map(({ code, label }) => [code, label]));
	for (const { code, label } of currentDefinition?.fields ?? []) {
		if (!fields.has(code)) fields.set(code, label);
	}
	for (const code of Object.keys(selected.values)) if (!fields.has(code)) fields.set(code, code);
	for (const code of Object.keys(current?.values ?? {})) if (!fields.has(code)) fields.set(code, code);
	const rows = Array.from(fields, ([code, label]) => ({
		code,
		label,
		oldValue: formatBusinessValue(current?.values[code], code === currentDefinition?.classificationField),
		value: formatBusinessValue(selected.values[code], code === definition?.classificationField),
		changed: (current?.values[code] ?? null) !== (selected.values[code] ?? null),
	}));
	const columns: CompactColumns<FieldComparison> = [
		{ title: "字段", dataIndex: "label", width: 180 },
		{ title: "字段编码", dataIndex: "code", width: 170 },
	];
	if (showComparison) columns.push({ title: "当前生效值", dataIndex: "oldValue", width: 200 });
	columns.push({
		title: showComparison ? "所选版本值" : "字段值",
		dataIndex: "value",
		width: 220,
		render: (value, row) => (
			<span className="break-all">
				{value} {showComparison && row.changed && <Tag color="orange">已变更</Tag>}
			</span>
		),
	});
	return (
		<CompactTable
			rowKey="code"
			columns={columns}
			dataSource={rows}
			autoSort={false}
			pagination={false}
			scroll={{ x: showComparison ? 770 : 570 }}
		/>
	);
}

export function BusinessRecordHistory({
	record,
	definition,
	definitionVersion,
	historyDefinitions,
	selected,
	onSelect,
}: {
	record: BusinessRecordDetail;
	definition: ObjectDefinition;
	definitionVersion: number | null;
	historyDefinitions?: DefinitionVersion[];
	selected?: BusinessRecordVersion;
	onSelect: (version: number) => void;
}) {
	const current = record.versions.find(({ version }) => version === record.currentVersion);
	const baseline = record.versions.find(({ version }) => version === selected?.baseVersion) ?? current;
	const definitionFor = (version?: number) =>
		version === definitionVersion
			? definition
			: historyDefinitions?.find((item) => item.version === version)?.definition;
	const selectedDefinition = definitionFor(selected?.definitionVersion);
	const classificationField = selectedDefinition?.fields.find(
		({ code }) => code === selectedDefinition.classificationField,
	);
	const columns: CompactColumns<BusinessRecordVersion> = [
		{ title: "版本", dataIndex: "version", width: 85, render: (version: number) => `V${version}` },
		{
			title: "变更类型",
			dataIndex: "operation",
			width: 120,
			render: (operation: BusinessRecordOperation) => recordOperationLabels[operation],
		},
		{
			title: "审核状态",
			dataIndex: "status",
			width: 110,
			render: (status: DefinitionStatus) => <RecordWorkflowStatus status={status} />,
		},
		{ title: "更新时间", dataIndex: "updatedAt", width: 160, render: versionTime },
		{ title: "发布时间", dataIndex: "publishedAt", width: 160, render: versionTime },
		{
			title: "操作",
			key: "select",
			width: 90,
			render: (_, { version }) => (
				<Button type="link" size="small" aria-label={`查看版本 V${version}`} onClick={() => onSelect(version)}>
					查看
				</Button>
			),
		},
	];
	return (
		<div className="space-y-4">
			<Descriptions size="small" bordered column={{ xs: 1, sm: 2 }}>
				<Descriptions.Item label="业务主键">{record.businessKey}</Descriptions.Item>
				<Descriptions.Item label="生效版本">
					{record.currentVersion == null ? "尚未生效" : `V${record.currentVersion}`}
				</Descriptions.Item>
			</Descriptions>
			<section aria-label="记录版本">
				<h3 className="mb-2 text-base font-semibold">版本历史</h3>
				<CompactTable
					rowKey="version"
					columns={columns}
					dataSource={record.versions}
					autoSort={false}
					scroll={{ x: 725 }}
					pagination={record.versions.length > 10 ? { pageSize: 10 } : false}
				/>
			</section>
			{selected && (
				<section aria-label="记录字段" className="space-y-3">
					<h3 className="m-0 text-base font-semibold">V{selected.version} 记录内容</h3>
					<Descriptions size="small" bordered column={{ xs: 1, sm: 2 }}>
						<Descriptions.Item label="对象定义">V{selected.definitionVersion}</Descriptions.Item>
						{selected.baseVersion != null && (
							<Descriptions.Item label="基于生效版本">V{selected.baseVersion}</Descriptions.Item>
						)}
						{selected.targetVersion != null && (
							<Descriptions.Item label="恢复来源版本">V{selected.targetVersion}</Descriptions.Item>
						)}
						<Descriptions.Item label={classificationField?.label ?? "数据密级"}>
							{formatBusinessValue(selected.classification, true)}
						</Descriptions.Item>
						{selected.authorId && (
							<Descriptions.Item label="提交人">
								<span className="break-all">{selected.authorId}</span>
							</Descriptions.Item>
						)}
						{selected.submittedAt && (
							<Descriptions.Item label="提交时间">{versionTime(selected.submittedAt)}</Descriptions.Item>
						)}
						{selected.reviewerId && (
							<Descriptions.Item label="审核人">
								<span className="break-all">{selected.reviewerId}</span>
							</Descriptions.Item>
						)}
						{selected.reviewedAt && (
							<Descriptions.Item label="审核时间">{versionTime(selected.reviewedAt)}</Descriptions.Item>
						)}
						{selected.publisherId && (
							<Descriptions.Item label="发布人">
								<span className="break-all">{selected.publisherId}</span>
							</Descriptions.Item>
						)}
						{selected.reviewComment && (
							<Descriptions.Item label="审核意见" span={2}>
								<span className="break-words">{selected.reviewComment}</span>
							</Descriptions.Item>
						)}
						{selected.changeComment && (
							<Descriptions.Item label="变更原因" span={2}>
								<span className="break-words">{selected.changeComment}</span>
							</Descriptions.Item>
						)}
					</Descriptions>
					<RecordVersionValues
						definition={selectedDefinition}
						currentDefinition={definitionFor(baseline?.definitionVersion)}
						selected={selected}
						current={baseline}
					/>
				</section>
			)}
		</div>
	);
}
