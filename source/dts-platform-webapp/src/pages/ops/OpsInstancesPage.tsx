import { Alert, Button, Card, Dropdown, Input, Select, Space, Switch, Tabs, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import dayjs from "dayjs";
import { useCallback, useEffect, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { type AirflowTaskInstance, listAirflowTaskInstances } from "@/api/platformApi";
import opsService, {
	getModelRunInstance,
	isModelRunDag,
	listModelRunTasks,
	type OpsInstance,
} from "@/api/services/opsService";
import { buildJourneyUrl, JourneyContextBar, JourneyGateEvidenceSummary } from "@/components/journey";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable, RecordDetailDrawer, RowActions } from "@/components/table";
import { resolveInstanceActionAvailability } from "./opsInstanceActions";
import {
	executionStepLabel,
	formatRunDuration,
	hasStartedLogStep,
	instanceStatusColor,
	instanceStatusLabel,
	instanceTaskName,
	instanceTypeLabel,
	isManagedModelDag,
	isModelRunDataResultPending,
	selectLogTask,
} from "./opsRunPresentation";
import { PlanExecutionSchedulePanel } from "./PlanExecutionSchedulePanel";

const { Text } = Typography;
const STATUS_OPTIONS = [
	{ label: "全部状态", value: "ALL" },
	{ label: "运行中", value: "RUNNING" },
	{ label: "成功", value: "SUCCESS" },
	{ label: "失败", value: "FAILED" },
];
const ENTRY_OPTIONS = [
	{ label: "全部任务类型", value: "ALL" },
	{ label: "数据接入", value: "INGESTION_TASK" },
	{ label: "模型加工", value: "DBT_RUN" },
	{ label: "调度任务", value: "AIRFLOW_DAG" },
];
const formatDate = (value?: string) => {
	if (!value) return "—";
	const date = new Date(value);
	return Number.isNaN(date.valueOf()) ? value : date.toLocaleString("zh-CN", { hour12: false });
};

const resolveSourceTaskPath = (record: OpsInstance) => {
	if (isManagedModelDag(record.dagId) || record.entryKey === "DBT_RUN") {
		return `/ops/instances?tab=schedule${record.planId ? `&planId=${encodeURIComponent(record.planId)}` : ""}`;
	}
	if (record.entryKey === "INGESTION_TASK" && record.ingestionTaskId) {
		return `/foundation/data-sources/access/${record.ingestionTaskId}?tab=history`;
	}
	if (record.entryKey === "AIRFLOW_DAG" && record.dagId) {
		return `/ops/instances?entryKey=AIRFLOW_DAG&keyword=${encodeURIComponent(record.dagId)}`;
	}
	return "";
};

export default function OpsInstancesPage() {
	const [records, setRecords] = useState<OpsInstance[]>([]);
	const [loading, setLoading] = useState(false);
	const [failure, setFailure] = useState("");
	const [actionFailure, setActionFailure] = useState("");
	const [updatedAt, setUpdatedAt] = useState("");
	const [autoRefresh, setAutoRefresh] = useState(false);
	const sequence = useRef(0);
	const [searchParams, setSearchParams] = useSearchParams();
	const activeTab = searchParams.get("tab") === "schedule" ? "schedule" : "instances";
	const urlKeyword = searchParams.get("keyword") || "";
	const urlEntryKey = searchParams.get("entryKey") || "ALL";
	const status = searchParams.get("status") || "ALL";
	const focusedRunId = searchParams.get("runId") || "";
	const focusedDagId = searchParams.get("dagId") || "";
	const exactModelRun = Boolean(focusedRunId && isModelRunDag(focusedDagId));
	const clearExactRun: Record<string, string> = exactModelRun ? { runId: "", dagId: "" } : {};
	const planId = searchParams.get("planId") || "";
	const modelSpecId = searchParams.get("modelSpecId") || searchParams.get("modelId") || "";
	const [keyword, setKeyword] = useState(urlKeyword);
	const [taskInstances, setTaskInstances] = useState<Record<string, AirflowTaskInstance[]>>({});
	const [taskLoading, setTaskLoading] = useState<Record<string, boolean>>({});
	const [taskFailures, setTaskFailures] = useState<Record<string, string>>({});
	const [expandedKeys, setExpandedKeys] = useState<React.Key[]>([]);
	const [detailRow, setDetailRow] = useState<OpsInstance | null>(null);
	const { openLogPreview } = useLogPreview();
	const navigate = useNavigate();
	const journeyRoute = (route: string) =>
		searchParams.get("journey") === "e2e-data-product" ? buildJourneyUrl(route, searchParams) : route;
	const modelRepairPath = (() => {
		if (!modelSpecId) return "";
		const params = new URLSearchParams({ activeStage: "implementation", modelSpecId });
		for (const key of ["planId", "revision", "implementationRevision", "implementationMode"]) {
			const value = searchParams.get(key);
			if (value) params.set(key, value);
		}
		return `/data-modeling/dimensions/workbench?${params.toString()}`;
	})();

	const fetchInstances = useCallback(
		async (filters: { keyword: string; status: string; entryKey: string; runId?: string; dagId?: string }) => {
			const current = ++sequence.current;
			const { runId, dagId } = filters;
			const exact = runId && isModelRunDag(dagId);
			setLoading(true);
			setFailure("");
			setActionFailure("");
			try {
				const list = exact
					? [await getModelRunInstance(dagId, runId)].filter((record): record is OpsInstance => record != null)
					: await opsService.instances({
							keyword: runId || filters.keyword.trim() || undefined,
							status: filters.status === "ALL" ? undefined : filters.status,
							entryKey: filters.entryKey === "ALL" ? undefined : filters.entryKey,
							limit: 200,
						});
				if (current !== sequence.current) return;
				const next = Array.isArray(list) ? list : [];
				setRecords(
					next.filter(
						(row) =>
							(!filters.runId || row.externalRunId === filters.runId || row.id === filters.runId) &&
							(!filters.dagId || row.dagId === filters.dagId),
					),
				);
				setTaskInstances({});
				setTaskLoading({});
				setTaskFailures({});
				setExpandedKeys([]);
				setUpdatedAt(new Date().toLocaleTimeString("zh-CN", { hour12: false }));
			} catch {
				if (current !== sequence.current) return;
				if (exact) setRecords([]);
				setFailure(
					exact
						? "本次模型加工实例读取失败，请重新读取。"
						: "任务实例读取失败，请重新读取。下方保留上次成功读取的结果。",
				);
			} finally {
				if (current === sequence.current) setLoading(false);
			}
		},
		[],
	);

	const loadInstances = useCallback(
		() =>
			fetchInstances({ keyword: urlKeyword, status, entryKey: urlEntryKey, runId: focusedRunId, dagId: focusedDagId }),
		[fetchInstances, urlKeyword, status, urlEntryKey, focusedRunId, focusedDagId],
	);
	useEffect(() => {
		setKeyword(urlKeyword);
	}, [urlKeyword]);
	useEffect(() => {
		if (activeTab === "instances") void loadInstances();
		return () => {
			sequence.current++;
		};
	}, [activeTab, loadInstances]);
	useEffect(() => {
		if (!autoRefresh || activeTab !== "instances") return;
		const timer = window.setInterval(() => {
			if (document.visibilityState === "visible") void loadInstances();
		}, 30000);
		return () => window.clearInterval(timer);
	}, [activeTab, autoRefresh, loadInstances]);

	const updateFilters = (patch: Record<string, string>) =>
		setSearchParams((current) => {
			const next = new URLSearchParams(current);
			for (const [key, value] of Object.entries(patch)) {
				if (value && value !== "ALL") next.set(key, value);
				else next.delete(key);
			}
			return next;
		});
	const loadTaskInstances = useCallback(async (record: OpsInstance) => {
		if (!record.dagId || !record.externalRunId) return undefined;
		const current = sequence.current;
		setTaskLoading((prev) => ({ ...prev, [record.id]: true }));
		setTaskFailures((prev) => ({ ...prev, [record.id]: "" }));
		try {
			const read = isModelRunDag(record.dagId) ? listModelRunTasks : listAirflowTaskInstances;
			const result = await read(record.dagId, record.externalRunId);
			if (current !== sequence.current) return undefined;
			const instances = Array.isArray(result?.task_instances) ? result.task_instances : [];
			setTaskInstances((prev) => ({ ...prev, [record.id]: instances }));
			return instances;
		} catch {
			if (current === sequence.current) {
				setTaskFailures((prev) => ({ ...prev, [record.id]: "执行步骤读取失败，请重试。" }));
			}
			return undefined;
		} finally {
			if (current === sequence.current) setTaskLoading((prev) => ({ ...prev, [record.id]: false }));
		}
	}, []);

	const openInstanceLog = async (record: OpsInstance) => {
		setActionFailure("");
		if (record.entryKey === "INGESTION_TASK" && record.ingestionTaskId && record.executionId) {
			openLogPreview({
				entryKey: "INGESTION_TASK",
				dagId: record.dagId,
				dagRunId: record.externalRunId,
				ingestionTaskId: record.ingestionTaskId,
				executionId: record.executionId,
				title: `${instanceTaskName(record)} · 运行日志`,
			});
			return;
		}
		if (record.entryKey === "DBT_RUN" && !record.dagId && record.externalRunId) {
			openLogPreview({ entryKey: "DBT_RUN", dagRunId: record.externalRunId, title: instanceTaskName(record) });
			return;
		}
		const current = sequence.current;
		const cached = taskInstances[record.id];
		const tasks = cached?.length && !isModelRunDag(record.dagId) ? cached : await loadTaskInstances(record);
		if (current !== sequence.current) return;
		if (!tasks) {
			setActionFailure("执行步骤读取失败，请重试。");
			return;
		}
		const task = selectLogTask(isModelRunDag(record.dagId) ? tasks.filter(hasStartedLogStep) : tasks);
		if (!task) {
			setActionFailure("本次运行暂无已开始的执行步骤，可稍后重新查看日志。");
			return;
		}
		openLogPreview({
			entryKey: "AIRFLOW_DAG",
			dagId: record.dagId,
			dagRunId: record.externalRunId,
			taskId: task.task_id,
			tryNumber: Math.max(1, task.try_number ?? 1),
			title: `${instanceTaskName(record)} · ${executionStepLabel(task.task_id)}`,
		});
	};

	const baseColumns: ColumnsType<OpsInstance> = [
		{
			title: "任务 / 运行编号",
			dataIndex: "artifactName",
			width: 280,
			render: (_, row) => (
				<div style={{ minWidth: 0 }}>
					<div style={{ overflow: "hidden", textOverflow: "ellipsis" }} title={row.artifactName}>
						{instanceTaskName(row)}
					</div>
					<Text type="secondary" style={{ fontSize: 12 }} title={row.externalRunId}>
						{row.externalRunId || "运行编号待同步"}
					</Text>
				</div>
			),
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 100,
			render: (value, record) => (
				<Space direction="vertical" size={0}>
					<Tag color={instanceStatusColor(value)}>{instanceStatusLabel(value)}</Tag>
					{isModelRunDataResultPending(record.status, record.platformStatus) ? (
						<Text type="secondary">数据结果待核验</Text>
					) : null}
				</Space>
			),
		},
		{
			title: "任务类型",
			dataIndex: "entryKey",
			width: 110,
			render: (value, record) => instanceTypeLabel(isManagedModelDag(record.dagId) ? "DBT_RUN" : value),
		},
		{ title: "开始时间", dataIndex: "startedAt", width: 170, render: formatDate },
		{ title: "耗时", dataIndex: "durationMs", width: 120, render: formatRunDuration },
		{
			title: "运行说明",
			dataIndex: "message",
			width: 230,
			render: (value, record) => (
				<Text type="secondary" title={value || record.errorCode}>
					{value || record.errorCode || "—"}
				</Text>
			),
		},
		{
			title: "操作",
			key: "actions",
			dataIndex: "actions",
			width: 220,
			fixed: "right",
			render: (_, record) => {
				const sourcePath = resolveSourceTaskPath(record);
				const modelRun = isManagedModelDag(record.dagId) || record.entryKey === "DBT_RUN";
				const availability = resolveInstanceActionAvailability(record.status);
				const logParams = new URLSearchParams({
					entryKey: record.entryKey || "",
					runId: record.externalRunId || record.id,
				});
				if (record.dagId) logParams.set("dagId", record.dagId);
				const more = [
					{
						key: "source",
						label: modelRun ? "前往调度计划" : "查看源任务",
						disabled: !sourcePath,
						onClick: () => navigate(journeyRoute(sourcePath)),
					},
					{
						key: "data-source",
						label: <span title={record.sourceId ? undefined : "本次运行未关联数据源"}>查看数据源</span>,
						disabled: !record.sourceId,
						onClick: () => navigate(`/foundation/data-sources/${encodeURIComponent(record.sourceId || "")}`),
					},
					{
						key: "asset",
						label: <span title={record.assetId ? undefined : "本次运行未关联资产"}>查看资产</span>,
						disabled: !record.assetId,
						onClick: () => navigate(`/catalog/datasets/${encodeURIComponent(record.assetId || "")}`),
					},
					{
						key: "backfill",
						label: <span title={modelRun ? "模型加工请在调度计划中运行" : undefined}>补数</span>,
						disabled: modelRun || !record.dagId,
						onClick: () =>
							navigate(
								journeyRoute(
									`/ops/backfill?dagId=${encodeURIComponent(record.dagId || "")}&runId=${encodeURIComponent(record.externalRunId || record.id)}`,
								),
							),
					},
					{
						key: "log-center",
						label: "日志中心",
						onClick: () => navigate(journeyRoute(`/ops/logs?${logParams.toString()}`)),
					},
					...(modelRun && availability.showRetry && modelRepairPath && focusedRunId === record.externalRunId
						? [
								{
									key: "model-repair",
									label: <span data-testid="ops-return-model-repair">返回模型修复</span>,
									onClick: () => navigate(modelRepairPath),
								},
							]
						: []),
					...(availability.showRetry
						? [{ key: "retry", label: <span title="请通过源任务或调度计划重新运行">重试</span>, disabled: true }]
						: []),
					...(availability.showAbort
						? [{ key: "abort", label: <span title="请通过源任务处理正在执行的任务">终止实例</span>, disabled: true }]
						: []),
				];
				return (
					<Space size={4}>
						<RowActions
							items={[
								{ key: "detail", label: "详情", onClick: () => setDetailRow(record) },
								{
									key: "log",
									label: "查看日志",
									disabled: !record.externalRunId && !record.executionId,
									loading: taskLoading[record.id],
									onClick: () => void openInstanceLog(record),
								},
							]}
						/>
						<Dropdown trigger={["click"]} menu={{ items: more }}>
							<Button size="small" aria-label={`${instanceTaskName(record)}的更多操作`}>
								更多
							</Button>
						</Dropdown>
					</Space>
				);
			},
		},
	];
	const detailColumns: ColumnsType<OpsInstance> = [
		...baseColumns,
		{ title: "结束时间", dataIndex: "finishedAt", render: formatDate },
		{ title: "调度标识", dataIndex: "dagId" },
		{ title: "完整运行编号", dataIndex: "externalRunId" },
		{ title: "日志位置", dataIndex: "logPath" },
	];

	const openScheduleLogCenter = (runId: string, dagId?: string) => {
		const params = new URLSearchParams({ entryKey: "AIRFLOW_DAG", runId });
		if (dagId) params.set("dagId", dagId);
		navigate(journeyRoute(`/ops/logs?${params.toString()}`));
	};

	return (
		<div className="space-y-6 px-6 py-6" style={{ minWidth: 0 }}>
			<PageHeader
				title="任务实例监控"
				actions={<Button onClick={() => navigate(journeyRoute("/ops/logs"))}>日志查看</Button>}
			/>
			<JourneyContextBar stage="evidence" />
			<JourneyGateEvidenceSummary stage="evidence" />
			<Tabs
				activeKey={activeTab}
				onChange={(key) => updateFilters({ tab: key === "schedule" ? "schedule" : "" })}
				items={[
					{ key: "instances", label: "任务实例" },
					{ key: "schedule", label: "调度计划" },
				]}
			/>
			{activeTab === "schedule" ? (
				<PlanExecutionSchedulePanel
					focusPlanId={planId || undefined}
					onOpenLogs={openScheduleLogCenter}
					onViewRun={(runId, dagId) =>
						updateFilters({ tab: "", runId, dagId: dagId || "", keyword: "", status: "", entryKey: "" })
					}
				/>
			) : (
				<Card>
					<Space wrap style={{ width: "100%", marginBottom: 16, justifyContent: "space-between" }}>
						<Space wrap>
							<Input.Search
								aria-label="任务名称或运行编号"
								placeholder="搜索任务名称或运行编号"
								allowClear
								value={keyword}
								onChange={(event) => setKeyword(event.target.value)}
								onSearch={(value) => {
									if (value === urlKeyword && !focusedRunId) void loadInstances();
									else updateFilters({ keyword: value.trim(), runId: "", dagId: "" });
								}}
								style={{ width: 280, maxWidth: "100%" }}
							/>
							<Select
								aria-label="任务类型"
								value={urlEntryKey}
								options={ENTRY_OPTIONS}
								onChange={(value) => updateFilters({ ...clearExactRun, entryKey: value })}
								style={{ width: 150 }}
							/>
							<Select
								aria-label="运行状态"
								value={status}
								options={STATUS_OPTIONS}
								onChange={(value) => updateFilters({ ...clearExactRun, status: value })}
								style={{ width: 130 }}
							/>
							<Button onClick={() => updateFilters({ keyword: "", status: "", entryKey: "", runId: "", dagId: "" })}>
								重置
							</Button>
						</Space>
						<Space wrap>
							<Switch checked={autoRefresh} onChange={setAutoRefresh} aria-label="每30秒自动刷新" />
							<Text type="secondary">自动刷新（30秒）</Text>
							<Button onClick={() => void loadInstances()}>刷新</Button>
						</Space>
					</Space>
					<Space wrap style={{ marginBottom: 12 }}>
						{exactModelRun ? null : <Text type="secondary">最近 200 条记录内查询 · 本次显示 {records.length} 条</Text>}
						{updatedAt ? <Text type="secondary">更新于 {updatedAt}</Text> : null}
						{focusedRunId ? (
							<Tag closable onClose={() => updateFilters({ runId: "", dagId: "" })}>
								指定运行
							</Tag>
						) : null}
					</Space>
					{failure ? (
						<Alert
							type="error"
							showIcon
							message={failure}
							action={
								<Button size="small" onClick={() => void loadInstances()}>
									重新读取
								</Button>
							}
							style={{ marginBottom: 12 }}
						/>
					) : null}
					{actionFailure ? (
						<Alert
							type="warning"
							showIcon
							message={actionFailure}
							closable
							onClose={() => setActionFailure("")}
							style={{ marginBottom: 12 }}
						/>
					) : null}
					<CompactTable<OpsInstance>
						key={`${urlEntryKey}:${status}:${urlKeyword}:${focusedRunId}:${focusedDagId}`}
						rowKey="id"
						columns={baseColumns}
						dataSource={
							exactModelRun
								? records.filter((record) => record.dagId === focusedDagId && record.externalRunId === focusedRunId)
								: records
						}
						loading={loading}
						scroll={{ x: 1230 }}
						locale={{
							emptyText: failure
								? "任务实例尚未读取成功"
								: exactModelRun
									? "暂未查到本次模型加工实例，可稍后刷新。"
									: "暂无符合条件的任务实例",
						}}
						expandable={{
							expandedRowKeys: expandedKeys,
							onExpandedRowsChange: (keys) => setExpandedKeys([...keys]),
							rowExpandable: (record) => Boolean(record.dagId && record.externalRunId),
							onExpand: (expanded, record) => {
								if (expanded && !taskLoading[record.id]) void loadTaskInstances(record);
							},
							expandedRowRender: (record) => (
								<div style={{ padding: "8px 0" }}>
									{taskFailures[record.id] ? (
										<Alert
											type="error"
											message={taskFailures[record.id]}
											action={
												<Button size="small" onClick={() => void loadTaskInstances(record)}>
													重新读取步骤
												</Button>
											}
											style={{ marginBottom: 8 }}
										/>
									) : null}
									<CompactTable<AirflowTaskInstance>
										rowKey="task_id"
										loading={taskLoading[record.id]}
										pagination={false}
										dataSource={taskInstances[record.id] || []}
										scroll={{ x: 800 }}
										locale={{
											emptyText: taskFailures[record.id] ? (
												"步骤读取失败"
											) : (
												<Space wrap>
													<span>暂未产生执行步骤</span>
													<Button
														size="small"
														disabled={taskLoading[record.id]}
														onClick={() => void loadTaskInstances(record)}
													>
														刷新步骤
													</Button>
												</Space>
											),
										}}
										columns={[
											{ title: "执行步骤", dataIndex: "task_id", width: 240, render: executionStepLabel },
											{
												title: "状态",
												dataIndex: "state",
												width: 100,
												render: (value) => <Tag color={instanceStatusColor(value)}>{instanceStatusLabel(value)}</Tag>,
											},
											{
												title: "开始时间",
												dataIndex: "start_date",
												width: 160,
												render: (value) => (value ? dayjs(value).format("MM-DD HH:mm:ss") : "—"),
											},
											{
												title: "耗时",
												dataIndex: "duration",
												width: 120,
												render: (value) => formatRunDuration(value == null ? undefined : Number(value) * 1000),
											},
											{ title: "执行次数", dataIndex: "try_number", width: 90, render: (value) => value ?? "—" },
											actionColumn<AirflowTaskInstance>(
												(task) => [
													{
														key: "log",
														label: "日志",
														disabled: isModelRunDag(record.dagId) && !hasStartedLogStep(task),
														onClick: () =>
															openLogPreview({
																entryKey: "AIRFLOW_DAG",
																dagId: record.dagId,
																dagRunId: record.externalRunId,
																taskId: task.task_id,
																tryNumber: Math.max(1, task.try_number ?? 1),
																title: `${executionStepLabel(task.task_id)} · 第 ${Math.max(1, task.try_number ?? 1)} 次`,
															}),
													},
												],
												{ fixed: false },
											),
										]}
									/>
								</div>
							),
						}}
					/>
				</Card>
			)}
			<RecordDetailDrawer<OpsInstance>
				open={detailRow !== null}
				onClose={() => setDetailRow(null)}
				record={detailRow}
				columns={detailColumns}
				title="任务实例详情"
			/>
		</div>
	);
}
