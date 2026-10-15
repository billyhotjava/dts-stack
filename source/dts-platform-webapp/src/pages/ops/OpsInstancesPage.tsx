import { Button, Card, Input, Select, Space, Tabs, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import dayjs from "dayjs";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { type AirflowTaskInstance, listAirflowTaskInstances } from "@/api/platformApi";
import opsService, { type OpsInstance } from "@/api/services/opsService";
import { buildJourneyUrl, JourneyContextBar, JourneyGateEvidenceSummary } from "@/components/journey";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { PageHeader } from "@/components/page-header";
import { actionColumn, appendDetailAction, CompactTable, RecordDetailDrawer } from "@/components/table";
import { resolveInstanceActionAvailability } from "./opsInstanceActions";
import { PlanExecutionSchedulePanel } from "./PlanExecutionSchedulePanel";

const { Text } = Typography;

const STATUS_OPTIONS = [
	{ label: "全部", value: "ALL" },
	{ label: "运行中", value: "RUNNING" },
	{ label: "成功", value: "SUCCESS" },
	{ label: "失败", value: "FAILED" },
];

const ENTRY_OPTIONS = [
	{ label: "全部", value: "ALL" },
	{ label: "入湖任务", value: "INGESTION_TASK" },
	{ label: "指标/dbt 运行", value: "DBT_RUN" },
	{ label: "Airflow 调度工作流", value: "AIRFLOW_DAG" },
];

const formatDate = (value?: string) => {
	if (!value) return "-";
	const date = new Date(value);
	return Number.isNaN(date.valueOf()) ? value : date.toLocaleString();
};

const resolveSourceTaskPath = (record: OpsInstance) => {
	if (record.entryKey === "AIRFLOW_DAG") {
		return `/ops/instances?entryKey=AIRFLOW_DAG&keyword=${encodeURIComponent(record.dagId || record.artifactId || "")}`;
	}
	if (record.entryKey === "DBT_RUN") {
		return "/data-modeling/home/workspace";
	}
	if (record.entryKey === "INGESTION_TASK" && record.artifactId) {
		return `/foundation/data-sources/access/${encodeURIComponent(record.artifactId)}?tab=history`;
	}
	return "/foundation/data-sources";
};

export default function OpsInstancesPage() {
	const [records, setRecords] = useState<OpsInstance[]>([]);
	const [loading, setLoading] = useState(false);
	const [searchParams, setSearchParams] = useSearchParams();
	const activeTab = searchParams.get("tab") === "schedule" ? "schedule" : "instances";
	const urlKeyword = searchParams.get("keyword") ?? "";
	const urlEntryKey = searchParams.get("entryKey") || "ALL";
	const modelSpecId = searchParams.get("modelSpecId") || searchParams.get("modelId") || "";
	const planId = searchParams.get("planId") || "";
	const revision = searchParams.get("revision") || "";
	const implementationRevision = searchParams.get("implementationRevision") || "";
	const implementationMode = searchParams.get("implementationMode") || "";
	const modelRepairPath = (() => {
		if (!modelSpecId) return "";
		const params = new URLSearchParams({ activeStage: "implementation" });
		if (planId) params.set("planId", planId);
		if (revision) params.set("revision", revision);
		if (implementationRevision) params.set("implementationRevision", implementationRevision);
		if (implementationMode) params.set("implementationMode", implementationMode);
		params.set("modelSpecId", modelSpecId);
		return `/data-modeling/dimensions/workbench?${params.toString()}`;
	})();
	const journeyRoute = (route: string) =>
		searchParams.get("journey") === "e2e-data-product" ? buildJourneyUrl(route, searchParams) : route;
	const [keyword, setKeyword] = useState(urlKeyword);
	const [status, setStatus] = useState("ALL");
	const [entryKey, setEntryKey] = useState(urlEntryKey);
	const [taskInstances, setTaskInstances] = useState<Record<string, AirflowTaskInstance[]>>({});
	const [taskLoading, setTaskLoading] = useState<Record<string, boolean>>({});
	const [detailRow, setDetailRow] = useState<OpsInstance | null>(null);

	const { openLogPreview } = useLogPreview();
	const navigate = useNavigate();

	const fetchInstances = useCallback(async (filters: { keyword: string; status: string; entryKey: string }) => {
		setLoading(true);
		try {
			const list = await opsService.instances({
				keyword: filters.keyword.trim() || undefined,
				status: filters.status === "ALL" ? undefined : filters.status,
				entryKey: filters.entryKey === "ALL" ? undefined : filters.entryKey,
				limit: 200,
			});
			setRecords(Array.isArray(list) ? (list as OpsInstance[]) : []);
		} catch {
			// handled by global interceptor
		} finally {
			setLoading(false);
		}
	}, []);

	const loadInstances = useCallback(
		() => fetchInstances({ keyword, status, entryKey }),
		[entryKey, fetchInstances, keyword, status],
	);

	useEffect(() => {
		setKeyword(urlKeyword);
		setEntryKey(urlEntryKey);
		void fetchInstances({ keyword: urlKeyword, status, entryKey: urlEntryKey });
	}, [fetchInstances, urlEntryKey, urlKeyword]);

	const loadTaskInstances = async (record: OpsInstance) => {
		const runId = record.id;
		if (!record.dagId || !record.externalRunId) return;
		setTaskLoading((prev) => ({ ...prev, [runId]: true }));
		try {
			const result = await listAirflowTaskInstances(record.dagId, record.externalRunId);
			const instances: AirflowTaskInstance[] = Array.isArray(result?.task_instances) ? result.task_instances : [];
			setTaskInstances((prev) => ({ ...prev, [runId]: instances }));
		} catch {
			setTaskInstances((prev) => ({ ...prev, [runId]: [] }));
		} finally {
			setTaskLoading((prev) => ({ ...prev, [runId]: false }));
		}
	};

	const baseColumns: ColumnsType<OpsInstance> = [
		{ title: "任务", dataIndex: "artifactName", render: (v) => v || "-" },
		{ title: "类型", dataIndex: "entryKey", width: 140, render: (v) => <Tag>{v || "-"}</Tag> },
		{ title: "DAG", dataIndex: "dagId", width: 160, render: (v) => v || "-" },
		{ title: "状态", dataIndex: "status", width: 120, render: (v) => <Tag>{v || "-"}</Tag> },
		{
			title: "开始时间",
			dataIndex: "startedAt",
			render: (v) => formatDate(v),
			sorter: (a, b) => {
				const ta = a.startedAt ? new Date(a.startedAt as any).getTime() : 0;
				const tb = b.startedAt ? new Date(b.startedAt as any).getTime() : 0;
				return ta - tb;
			},
		},
		{
			title: "结束时间",
			dataIndex: "finishedAt",
			render: (v) => formatDate(v),
			sorter: (a, b) => {
				const ta = a.finishedAt ? new Date(a.finishedAt as any).getTime() : 0;
				const tb = b.finishedAt ? new Date(b.finishedAt as any).getTime() : 0;
				return ta - tb;
			},
		},
		{ title: "耗时(ms)", dataIndex: "durationMs", render: (v) => v ?? "-" },
		{
			title: "日志/备注",
			dataIndex: "logPath",
			render: (_, record) =>
				record.logPath ? (
					<Text type="secondary">{record.logPath}</Text>
				) : (
					<Text type="secondary">{record.message || "-"}</Text>
				),
		},
		actionColumn<OpsInstance>(
			(record) => {
				const isDbt =
					record.entryKey === "DBT_RUN" || (record.entryKey === "AIRFLOW_DAG" && record.dagId?.includes("dbt"));
				const failed = ["FAILED", "ERROR", "TIMED_OUT"].includes(String(record.status || "").toUpperCase());
				const availability = resolveInstanceActionAvailability(record.status);
				const keyword = encodeURIComponent(record.artifactName || record.artifactId || "");
				const runId = encodeURIComponent(record.externalRunId || record.id);
				return [
					{
						key: "source-task",
						label: record.entryKey === "AIRFLOW_DAG" ? "定位同类实例" : "查看源任务",
						onClick: () => navigate(journeyRoute(resolveSourceTaskPath(record))),
					},
					{
						key: "data-source",
						label: "查看数据源",
						onClick: () => navigate(`/foundation/data-sources?keyword=${keyword}`),
					},
					{
						key: "asset",
						label: "查看资产",
						onClick: () => navigate(`/catalog/assets?keyword=${keyword}`),
					},
					{
						key: "backfill",
						label: "补数",
						onClick: () =>
							navigate(
								journeyRoute(
									`/ops/backfill?dagId=${encodeURIComponent(record.dagId || "")}&runId=${runId}${modelSpecId ? `&modelSpecId=${encodeURIComponent(modelSpecId)}` : ""}`,
								),
							),
					},
					{
						key: "model-repair",
						label: "返回模型修复",
						testId: "ops-return-model-repair",
						hidden: !(isDbt && failed && modelRepairPath),
						onClick: () => navigate(modelRepairPath as string),
					},
					{
						key: "dbt-log",
						label: "查看日志",
						hidden: !(isDbt && record.externalRunId),
						onClick: () =>
							openLogPreview({
								entryKey: "AIRFLOW_DAG",
								dagId: record.dagId,
								dagRunId: record.externalRunId ?? undefined,
								taskId: "dbt_run",
								tryNumber: 1,
							}),
					},
					{
						key: "log-center",
						label: "查看日志",
						onClick: () =>
							navigate(
								journeyRoute(`/ops/logs?entryKey=${record.entryKey ?? ""}&runId=${record.externalRunId ?? record.id}`),
							),
					},
					{
						key: "retry",
						label: "重试",
						hidden: !availability.showRetry,
						disabled: true,
						tooltip: "后端重试实例接口未接入，不能在前端伪造重试",
					},
					{
						key: "abort",
						label: "终止实例",
						danger: true,
						hidden: !availability.showAbort,
						disabled: true,
						tooltip: "后端终止实例接口未接入，不能在前端伪造终止",
					},
				];
			},
			{ width: 420 },
		),
	];

	const columns = useMemo(
		() => appendDetailAction(baseColumns, (row) => setDetailRow(row)),
		// eslint-disable-next-line react-hooks/exhaustive-deps
		[],
	);

	return (
		<div className="space-y-6 px-6 py-6">
			<PageHeader title="任务实例监控" />
			<JourneyContextBar stage="evidence" />
			<JourneyGateEvidenceSummary stage="evidence" />
			<Tabs
				activeKey={activeTab}
				onChange={(key) =>
					setSearchParams((current) => {
						const next = new URLSearchParams(current);
						if (key === "schedule") next.set("tab", "schedule");
						else next.delete("tab");
						return next;
					})
				}
				items={[
					{ key: "instances", label: "任务实例" },
					{ key: "schedule", label: "调度计划" },
				]}
			/>
			{activeTab === "schedule" ? (
				<PlanExecutionSchedulePanel focusPlanId={planId || undefined} />
			) : (
			<Card
				extra={
					<Space>
						<Input placeholder="搜索任务名称..." value={keyword} onChange={(e) => setKeyword(e.target.value)} />
						<Select value={entryKey} options={ENTRY_OPTIONS} onChange={setEntryKey} style={{ width: 160 }} />
						<Select value={status} options={STATUS_OPTIONS} onChange={setStatus} style={{ width: 140 }} />
						<Button onClick={loadInstances}>刷新</Button>
					</Space>
				}
			>
				<CompactTable<OpsInstance>
					rowKey={(record) => record.id}
					columns={columns}
					dataSource={records}
					loading={loading}
					expandable={{
						rowExpandable: (record) =>
							record.entryKey === "AIRFLOW_DAG" && Boolean(record.dagId) && Boolean(record.externalRunId),
						onExpand: (expanded, record) => {
							if (expanded && !taskInstances[record.id]) {
								void loadTaskInstances(record);
							}
						},
						expandedRowRender: (record) => {
							const instances = taskInstances[record.id] ?? [];
							const isLoading = taskLoading[record.id];
							return (
								<CompactTable<AirflowTaskInstance>
									size="small"
									rowKey="task_id"
									loading={isLoading}
									pagination={false}
									dataSource={instances}
									locale={{ emptyText: "暂无 Task Instance 数据" }}
									columns={[
										{ title: "Task ID", dataIndex: "task_id", render: (v) => v || "-" },
										{
											title: "状态",
											dataIndex: "state",
											width: 110,
											render: (v) => (
												<Tag
													color={
														v === "success" ? "green" : v === "failed" ? "red" : v === "running" ? "blue" : "default"
													}
												>
													{v || "-"}
												</Tag>
											),
										},
										{
											title: "开始时间",
											dataIndex: "start_date",
											render: (v) => (v ? dayjs(v).format("MM-DD HH:mm:ss") : "-"),
										},
										{
											title: "耗时",
											dataIndex: "duration",
											width: 100,
											render: (v) => (v != null ? `${Number(v).toFixed(1)}s` : "-"),
										},
										{
											title: "尝试次数",
											dataIndex: "try_number",
											width: 90,
											render: (v) => v ?? 1,
										},
										actionColumn<AirflowTaskInstance>(
											(ti) => [
												{
													key: "log",
													label: "日志",
													onClick: () =>
														openLogPreview({
															entryKey: "AIRFLOW_DAG",
															dagId: record.dagId,
															dagRunId: record.externalRunId ?? undefined,
															taskId: ti.task_id,
															tryNumber: ti.try_number ?? 1,
															title: `${ti.task_id} — 第 ${ti.try_number ?? 1} 次`,
														}),
												},
												{
													key: "log-center",
													label: "日志中心",
													onClick: () =>
														navigate(
															`/ops/logs?entryKey=AIRFLOW_DAG&runId=${record.externalRunId ?? ""}&taskId=${ti.task_id}`,
														),
												},
											],
											{ maxActions: 2, fixed: false },
										),
									]}
								/>
							);
						},
					}}
				/>
			</Card>
			)}
			<RecordDetailDrawer<OpsInstance>
				open={detailRow !== null}
				onClose={() => setDetailRow(null)}
				record={detailRow}
				columns={baseColumns}
				title="任务实例详情"
			/>
		</div>
	);
}
