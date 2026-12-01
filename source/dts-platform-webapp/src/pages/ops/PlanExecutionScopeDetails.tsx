import { Alert, Spin, Tooltip, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useState } from "react";
import { type FixedTaskScopeEntry, getFixedTaskScope } from "@/api/planExecutionScopeApi";
import { CompactTable } from "@/components/table";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";

const columns: ColumnsType<FixedTaskScopeEntry> = [
	{ title: "模型", dataIndex: "modelName", key: "model", ellipsis: true },
	{ title: "定义修订", key: "definition", width: 100, render: (_, row) => `V${row.modelRevision}` },
	{ title: "加工修订", key: "implementation", width: 100, render: (_, row) => `V${row.implementationRevision}` },
	{ title: "任务角色", key: "role", width: 90, render: (_, row) => row.view ? "业务视图" : "写入表" },
	{ title: "产出对象", dataIndex: "targetIdentifier", key: "target", ellipsis: true },
	{
		title: "版本来源",
		key: "checksum",
		width: 120,
		render: (_, row) => (
			<Tooltip
				title={
					<>
						{row.publicationId && <div>构建/发布记录：{row.publicationId}</div>}
						<div>定义：{row.modelChecksum}</div>
						<div>加工：{row.implementationChecksum}</div>
					</>
				}
			>
				<span>{row.view ? "已核验视图版本" : row.publicationKind === "STRUCTURE_BUILD" ? "跟随最新构建" : "固定引用"}</span>
			</Tooltip>
		),
	},
];

export function PlanExecutionScopeDetails({
	planId,
	taskLabel,
	bindingId,
}: {
	planId: string;
	taskLabel: string;
	bindingId: string;
}) {
	const [rows, setRows] = useState<FixedTaskScopeEntry[]>([]);
	const [loading, setLoading] = useState(true);
	const [failure, setFailure] = useState("");
	useEffect(() => {
		let current = true;
		setRows([]);
		setFailure("");
		setLoading(true);
		void getFixedTaskScope(planId, bindingId)
			.then((scope) => {
				if (current) setRows(scope);
			})
			.catch((error) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "调度任务范围读取失败。").message);
			})
			.finally(() => {
				if (current) setLoading(false);
			});
		return () => {
			current = false;
		};
	}, [planId, bindingId]);
	return (
		<section aria-label="调度模型范围" id={`task-scope-${bindingId}`} style={{ padding: "4px 12px 12px" }}>
			<Typography.Title level={5} style={{ marginTop: 0, whiteSpace: "normal" }}>
				{taskLabel} · 调度模型范围
			</Typography.Title>
			{loading ? (
				<Spin aria-label="正在读取模型范围" />
			) : failure ? (
				<Alert type="error" showIcon message={failure} />
			) : (
				<CompactTable<FixedTaskScopeEntry>
					columns={columns}
					dataSource={rows}
					rowKey="modelSpecId"
					pagination={false}
					scroll={{ x: 850, y: 280 }}
					locale={{ emptyText: "此任务暂无可核对的模型范围" }}
				/>
			)}
		</section>
	);
}
