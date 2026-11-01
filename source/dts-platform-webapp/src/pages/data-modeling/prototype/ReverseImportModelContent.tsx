import { useState } from "react";
import type { ModelSpecImportIssue, ModelSpecImportPreviewItem } from "@/api/modelSpecImportApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { Button, Modal } from "./PrototypePrimitives";
import { issueText } from "./ReverseModelingIssueText";

const record = (value: unknown): Record<string, unknown> =>
	value !== null && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
const text = (value: unknown) => (typeof value === "string" ? value : "");
const MODEL_TYPES: Record<string, string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度表",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
};
const FIELD_ROLES: Record<string, string> = { KEY: "主键", ATTRIBUTE: "属性", MEASURE: "度量", TIME: "时间" };
type FieldRow = { key: string; name: string; displayName: string; dataType: string; nullable: string; role: string };
const FIELD_COLUMNS: CompactColumns<FieldRow> = [
	{ title: "字段名称", dataIndex: "name" },
	{ title: "业务名称", dataIndex: "displayName" },
	{ title: "数据类型", dataIndex: "dataType" },
	{ title: "允许为空", dataIndex: "nullable" },
	{ title: "字段角色", dataIndex: "role" },
];

/** Retained preview data can be inspected even when the candidate transaction never saved a model. */
export function ReverseImportModelContent({
	item,
	failureIssues = [],
}: {
	item?: ModelSpecImportPreviewItem | null;
	failureIssues?: ModelSpecImportIssue[];
}) {
	const [open, setOpen] = useState(false);
	const spec = record(item?.proposedModelSpec);
	const grain = record(spec.grain);
	const name = text(spec.name) || text(spec.businessName) || item?.dbtUniqueId || "模型";
	const fields: FieldRow[] =
		open && Array.isArray(spec.fields)
			? spec.fields.map((raw, index) => {
					const field = record(raw);
					return {
						key: index + "-" + text(field.name),
						name: text(field.name) || "未命名",
						displayName: text(field.displayName) || "—",
						dataType: text(field.dataType) || "未设置",
						nullable: field.nullable === false ? "否" : field.nullable === true ? "是" : "未设置",
						role: FIELD_ROLES[text(field.role)] || text(field.role) || "未设置",
					};
				})
			: [];
	const definitions = [
		["名称", name],
		["对象类型", MODEL_TYPES[text(spec.modelType)] || text(spec.modelType) || "未设置"],
		["数仓分层", text(spec.layer) || "未设置"],
		["数据域", text(spec.domainId) || "未绑定数据域"],
		["业务定义", text(spec.description) || "未设置"],
		["粒度说明", text(grain.statement) || "未设置"],
		[
			"业务主键",
			Array.isArray(grain.keys) ? grain.keys.filter((k) => typeof k === "string").join("、") || "未设置" : "未设置",
		],
		["业务过程", text(spec.businessProcessId) || "未设置"],
		["数据集市", text(spec.dataMartId) || "未设置"],
		["主题域", text(spec.subjectDomainId) || "未设置"],
		["应用用途", text(spec.consumptionScenario) || "未设置"],
	];
	const close = () => setOpen(false);
	return (
		<>
			<Button disabled={!item?.proposedModelSpec} onClick={() => setOpen(true)}>
				查看导入内容
			</Button>
			{!item?.proposedModelSpec ? <small>预览内容不可用，请从导入历史重新打开批次。</small> : null}
			{open && item ? (
				<Modal title={"导入模型内容：" + name} onClose={close} wide footer={<Button onClick={close}>关闭</Button>}>
					<p>这里展示本次预览的模型定义；尚未成功导入的内容不会显示为已保存草稿。</p>
					{failureIssues.length ? (
						<p role="alert" className="dmx-table-issues">
							{issueText(failureIssues)}
						</p>
					) : null}
					<dl>
						{definitions.map(([label, value]) => (
							<div key={label}>
								<dt>{label}</dt>
								<dd>{value}</dd>
							</div>
						))}
					</dl>
					<h3>模型字段（{fields.length}）</h3>
					<div className="dmx-table-scroll">
						<CompactTable<FieldRow>
							columns={FIELD_COLUMNS}
							dataSource={fields}
							rowKey="key"
							pagination={{ pageSize: 20, showSizeChanger: false }}
						/>
					</div>
					{item.issues.length ? <pre className="dmx-table-issues">{issueText(item.issues)}</pre> : null}
				</Modal>
			) : null}
		</>
	);
}
