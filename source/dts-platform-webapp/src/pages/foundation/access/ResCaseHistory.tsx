import { Alert, Button, Card, Table, Tag } from "antd";
import { useEffect, useState } from "react";
import { type Revision, resCases } from "./resCases";

const labels: Record<string, string> = {
	ACCEPTED: "已登记",
	RUNNING: "写入中",
	VERIFYING: "待核验",
	VERIFIED: "已核验",
	EFFECTIVE: "当前生效",
	SUPERSEDED: "历史版本",
	FAILED: "失败",
	CANCELLED: "已撤销",
};
export function ResCaseHistory({ source, table, caseId }: { source: string; table: string; caseId: string }) {
	const [rows, setRows] = useState<Revision[]>();
	const [refresh, setRefresh] = useState(0);
	const [failed, setFailed] = useState(false);
	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh requests the current revision after a task finishes.
	useEffect(() => {
		let active = true;
		setRows(undefined);
		setFailed(false);
		resCases.history(source, table, caseId).then(
			(result) => {
				if (active) setRows(result);
			},
			() => {
				if (active) setFailed(true);
			},
		);
		return () => {
			active = false;
		};
	}, [source, table, caseId, refresh]);
	const versions = new Map(rows?.map((r) => [r.revisionId, r.version]));
	return (
		<Card
			size="small"
			title="算例版本历史"
			extra={
				<Button onClick={() => setRefresh((i) => i + 1)} loading={!rows && !failed}>
					刷新版本
				</Button>
			}
		>
			{failed ? (
				<Alert type="warning" message="无法查询版本，请核对项目和任务权限。" />
			) : (
				<Table<Revision>
					size="small"
					rowKey="revisionId"
					dataSource={rows}
					loading={!rows}
					scroll={{ x: 900 }}
					pagination={{ pageSize: 8, hideOnSinglePage: true }}
					columns={[
						{ title: "版本", width: 74, render: (_, r) => `V${r.version}` },
						{
							title: "基于",
							width: 74,
							render: (_, r) => (r.previousRevisionId ? `V${versions.get(r.previousRevisionId) ?? "?"}` : "—"),
						},
						{
							title: "状态",
							width: 112,
							render: (_, r) => (
								<Tag color={r.status === "EFFECTIVE" ? "green" : r.status === "FAILED" ? "red" : "default"}>
									{labels[r.status] ?? r.status}
								</Tag>
							),
						},
						{
							title: "原文件 / 工况",
							render: (_, r) => (
								<div style={{ overflowWrap: "anywhere" }}>
									{r.fileName}
									<br />
									{r.condition || "未填写"}
								</div>
							),
						},
						{ title: "行数", width: 83, render: (_, r) => r.rows ?? "—" },
						{
							title: "登记人 / 时间",
							width: 185,
							render: (_, r) => (
								<>
									{r.createdBy}
									<br />
									{new Date(r.createdAt).toLocaleString()}
								</>
							),
						},
						{
							title: "任务 / 执行",
							width: 146,
							render: (_, r) => (
								<>
									<a href={`/foundation/data-sources/access/${r.taskId}`}>#{r.taskId}</a>
									{r.executionId ? ` / #${r.executionId}` : ""}
								</>
							),
						},
					]}
				/>
			)}
		</Card>
	);
}
