import { Alert, Button, Card, Input, InputNumber, Select, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import dayjs from "dayjs";
import { useCallback, useEffect, useRef, useState } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { type AirflowTaskInstance, getDbtRunLog, listAirflowTaskInstances } from "@/api/platformApi";
import opsService, {
	getModelRunInstance,
	getModelRunTaskLog,
	isModelRunDag,
	listModelRunTasks,
	type OpsInstance,
} from "@/api/services/opsService";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { PageHeader } from "@/components/page-header";
import { actionColumn, appendDetailAction, CompactTable, RecordDetailDrawer } from "@/components/table";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { OPS_MENUS } from "@/utils/menuRouteAccess";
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

const { Text } = Typography;
const CLEAR_LOG_FOCUS = { runId: "", dagId: "", taskId: "", tryNumber: "" };
const ENTRY_OPTIONS = [
	{ label: "全部任务类型", value: "" },
	{ label: "调度任务", value: "AIRFLOW_DAG" },
	{ label: "数据接入", value: "INGESTION_TASK" },
	{ label: "模型加工", value: "DBT_RUN" },
];
const STATUS_OPTIONS = [
	{ label: "全部状态", value: "" },
	{ label: "运行中", value: "RUNNING" },
	{ label: "成功", value: "SUCCESS" },
	{ label: "失败", value: "FAILED" },
];

function formatRunLoadFailure(error: unknown): string {
	const status = Number((error as { response?: { status?: unknown } } | null)?.response?.status ?? 0);
	if (status === 401) {
		return "运行记录读取失败：请重新登录后再试。";
	}
	if (status === 403) {
		return "运行记录读取失败：当前账号无权查看该运行记录，请联系管理员确认权限。";
	}
	if (status === 404) {
		return "运行记录读取失败：未找到对应运行记录。";
	}
	if (status === 502 || status === 503 || status === 504) {
		return "运行记录读取失败：调度或运行服务暂不可用，请稍后重新读取。";
	}
	return "运行记录读取失败，请重新读取。";
}

export default function OpsLogCenterPage() {
	const navigate = useNavigate();
	const canAccessRoute = useMenuRouteAccess();
	const location = useLocation();
	const [searchParams, setSearchParams] = useSearchParams();
	const entryKey = searchParams.get("entryKey") || "";
	const status = searchParams.get("status") || "";
	const focusedRunId = searchParams.get("runId") || "";
	const focusedDagId = searchParams.get("dagId") || "";
	const exactModelRun = Boolean(focusedRunId && isModelRunDag(focusedDagId));
	const clearExactRun: Record<string, string> = exactModelRun ? CLEAR_LOG_FOCUS : {};
	const urlKeyword = searchParams.get("keyword") || "";
	const initialTaskId = searchParams.get("taskId") || "";
	const linkedAttempt = Number(searchParams.get("tryNumber"));
	const initialAttempt = Number.isSafeInteger(linkedAttempt) && linkedAttempt > 0 ? linkedAttempt : undefined;
	const [keyword, setKeyword] = useState(urlKeyword);
	const [records, setRecords] = useState<OpsInstance[]>([]);
	const [loading, setLoading] = useState(false);
	const [failure, setFailure] = useState("");
	const [expandedRowId, setExpandedRowId] = useState<string | null>(null);
	const [logContent, setLogContent] = useState<Record<string, string>>({});
	const [logLoading, setLogLoading] = useState<Record<string, boolean>>({});
	const [logTasks, setLogTasks] = useState<Record<string, AirflowTaskInstance[]>>({});
	const [logTaskId, setLogTaskId] = useState<Record<string, string>>({});
	const [logTryNumber, setLogTryNumber] = useState<Record<string, number>>({});
	const [detailRow, setDetailRow] = useState<OpsInstance | null>(null);
	const sequence = useRef(0);
	const logSequence = useRef<Record<string, number>>({});
	const { openLogPreview } = useLogPreview();

	const updateFilters = (patch: Record<string, string>) =>
		setSearchParams((current) => {
			const next = new URLSearchParams(current);
			for (const [key, value] of Object.entries(patch)) {
				if (value) next.set(key, value);
				else next.delete(key);
			}
			return next;
		});
	const loadRecords = useCallback(async () => {
		const current = ++sequence.current;
		const exact = focusedRunId && isModelRunDag(focusedDagId);
		setLoading(true);
		setFailure("");
		try {
			const list = exact
				? [await getModelRunInstance(focusedDagId, focusedRunId)].filter(
						(record): record is OpsInstance => record != null,
					)
				: await opsService.instances({
						entryKey: entryKey || undefined,
						status: status || undefined,
						keyword: focusedRunId || urlKeyword.trim() || undefined,
						limit: 200,
					});
			if (current !== sequence.current) return;
			const next = (Array.isArray(list) ? list : []).filter(
				(record) =>
					(!focusedRunId || record.externalRunId === focusedRunId || record.id === focusedRunId) &&
					(!focusedDagId || record.dagId === focusedDagId),
			);
			setRecords(next);
			if (focusedRunId)
				setExpandedRowId(
					next.find((record) => record.entryKey !== "INGESTION_TASK" && record.dagId && record.externalRunId)?.id ||
						null,
				);
		} catch (error) {
			if (current !== sequence.current) return;
			if (exact) {
				setRecords([]);
				setExpandedRowId(null);
			}
			setFailure(formatRunLoadFailure(error));
		} finally {
			if (current === sequence.current) setLoading(false);
		}
	}, [entryKey, status, focusedRunId, focusedDagId, urlKeyword]);
	useEffect(() => {
		setKeyword(urlKeyword);
	}, [urlKeyword]);
	useEffect(() => {
		void loadRecords();
		return () => {
			sequence.current++;
		};
	}, [loadRecords]);

	const loadLog = useCallback(
		async (record: OpsInstance, selectedTaskId?: string, refreshSteps = false) => {
			const key = record.id;
			if (!record.dagId || !record.externalRunId) return;
			const modelRun = isModelRunDag(record.dagId);
			const current = (logSequence.current[key] || 0) + 1;
			logSequence.current[key] = current;
			setLogLoading((prev) => ({ ...prev, [key]: true }));
			try {
				let tasks = refreshSteps ? undefined : logTasks[key];
				if (!tasks?.length) {
					const read = modelRun ? listModelRunTasks : listAirflowTaskInstances;
					const result = await read(record.dagId, record.externalRunId);
					const returnedTasks = Array.isArray(result?.task_instances) ? result.task_instances : [];
					const observedTasks = modelRun ? returnedTasks.filter(hasStartedLogStep) : returnedTasks;
					tasks = observedTasks;
					if (current !== logSequence.current[key]) return;
					setLogTasks((prev) => ({ ...prev, [key]: observedTasks }));
				}
				if (tasks.length === 0) {
					setLogContent((prev) => ({ ...prev, [key]: "暂无已开始的执行步骤，可稍后刷新步骤。" }));
					return;
				}
				const requested = selectedTaskId || logTaskId[key] || (focusedRunId ? initialTaskId : "");
				const task = requested ? tasks.find((item) => item.task_id === requested) : selectLogTask(tasks);
				if (!task) throw new Error("未找到本次运行的执行步骤，请刷新步骤后重试。");
				const previousAttempt = refreshSteps || selectedTaskId ? undefined : logTryNumber[key];
				const linkedAttempt = !refreshSteps && !selectedTaskId && focusedRunId ? initialAttempt : undefined;
				const tryNumber = Math.max(1, previousAttempt ?? linkedAttempt ?? task.try_number ?? 1);
				setLogTaskId((prev) => ({ ...prev, [key]: task.task_id }));
				setLogTryNumber((prev) => ({ ...prev, [key]: tryNumber }));
				const result = modelRun
					? await getModelRunTaskLog(record.dagId, record.externalRunId, task.task_id, tryNumber)
					: await getDbtRunLog(record.externalRunId, {
							dagId: record.dagId,
							taskId: task.task_id,
							tryNumber,
						});
				if (current !== logSequence.current[key]) return;
				const content = typeof result === "string" ? result : (result as { log?: string })?.log || "";
				setLogContent((prev) => ({ ...prev, [key]: content || "此执行步骤暂未产生可读取的日志。" }));
			} catch (error) {
				if (current === logSequence.current[key]) {
					setLogContent((prev) => ({
						...prev,
						[key]: `[读取失败] ${(error as Error)?.message || "日志暂不可用，请重试。"}`,
					}));
				}
			} finally {
				if (current === logSequence.current[key]) setLogLoading((prev) => ({ ...prev, [key]: false }));
			}
		},
		[logTasks, logTaskId, logTryNumber, focusedRunId, initialTaskId, initialAttempt],
	);
	useEffect(() => {
		if (!expandedRowId || logContent[expandedRowId] !== undefined || logLoading[expandedRowId]) return;
		const record = records.find((item) => item.id === expandedRowId);
		if (record && (!exactModelRun || (record.dagId === focusedDagId && record.externalRunId === focusedRunId))) {
			void loadLog(record);
		}
	}, [expandedRowId, records, loadLog, logContent, logLoading, exactModelRun, focusedDagId, focusedRunId]);
	useEffect(() => {
		setLogContent({});
		setLogLoading({});
		setLogTasks({});
		setLogTaskId({});
		setLogTryNumber({});
		return () => {
			for (const key of Object.keys(logSequence.current)) logSequence.current[key]++;
		};
	}, [focusedDagId, focusedRunId, initialTaskId, initialAttempt]);

	const baseColumns: ColumnsType<OpsInstance> = [
		{ title: "任务名称", dataIndex: "artifactName", width: 260, render: (_, record) => instanceTaskName(record) },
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
		{
			title: "开始时间",
			dataIndex: "startedAt",
			width: 170,
			render: (value) => (value ? dayjs(value).format("MM-DD HH:mm:ss") : "—"),
		},
		{ title: "耗时", dataIndex: "durationMs", width: 120, render: formatRunDuration },
		{ title: "运行编号", dataIndex: "externalRunId", width: 240 },
		actionColumn<OpsInstance>(
			(record) => [
				{
					key: "log",
					label: expandedRowId === record.id ? "收起日志" : "查看日志",
					disabled: !record.externalRunId,
					onClick: () => {
						if (record.entryKey === "INGESTION_TASK" && record.ingestionTaskId && record.executionId) {
							openLogPreview({
								entryKey: "INGESTION_TASK",
								dagId: record.dagId,
								dagRunId: record.externalRunId,
								ingestionTaskId: record.ingestionTaskId,
								executionId: record.executionId,
								title: instanceTaskName(record),
							});
						} else if (record.entryKey === "DBT_RUN" && !record.dagId && record.externalRunId) {
							openLogPreview({ entryKey: "DBT_RUN", dagRunId: record.externalRunId, title: instanceTaskName(record) });
						} else setExpandedRowId((current) => (current === record.id ? null : record.id));
					},
				},
			],
			{ width: 200, fixed: "right" },
		),
	];
	const handleBack = useCallback(() => {
		const historyState = window.history.state as { idx?: unknown } | null;
		const canStepBack =
			typeof historyState?.idx === "number"
				? historyState.idx > 0
				: location.key !== "default" && window.history.length > 1;
		if (canStepBack) {
			navigate(-1);
			return;
		}
		const instancesPath = "/ops/instances";
		const fallback = canAccessRoute(instancesPath) ? instancesPath : (OPS_MENUS.find(canAccessRoute) ?? "/workbench");
		navigate(fallback === instancesPath && exactModelRun ? `${fallback}?tab=schedule` : fallback);
	}, [canAccessRoute, exactModelRun, location.key, navigate]);

	const columns = appendDetailAction(baseColumns, (row) => setDetailRow(row));
	return (
		<div className="space-y-6 px-6 py-6" style={{ minWidth: 0 }}>
			<PageHeader title="日志查看" onBack={handleBack} />
			<Card>
				<Space wrap style={{ marginBottom: 16 }}>
					<Input.Search
						placeholder="搜索任务名称或运行编号"
						aria-label="任务名称或运行编号"
						value={keyword}
						onChange={(event) => setKeyword(event.target.value)}
						onSearch={(value) => updateFilters({ ...CLEAR_LOG_FOCUS, keyword: value.trim() })}
						allowClear
						style={{ width: 280, maxWidth: "100%" }}
					/>
					<Select
						aria-label="任务类型"
						value={entryKey}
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
					<Button onClick={() => void loadRecords()}>刷新</Button>
					{focusedRunId ? <Button onClick={() => updateFilters(CLEAR_LOG_FOCUS)}>查看全部运行</Button> : null}
				</Space>
				{failure ? (
					<Alert
						type="error"
						message={failure}
						action={<Button onClick={() => void loadRecords()}>重新读取</Button>}
						style={{ marginBottom: 12 }}
					/>
				) : null}
				<CompactTable<OpsInstance>
					key={`${entryKey}:${status}:${urlKeyword}:${focusedRunId}:${focusedDagId}`}
					rowKey="id"
					columns={columns}
					dataSource={
						exactModelRun
							? records.filter((record) => record.dagId === focusedDagId && record.externalRunId === focusedRunId)
							: records
					}
					loading={loading}
					scroll={{ x: 1200 }}
					locale={{
						emptyText: failure
							? "运行记录尚未读取成功"
							: exactModelRun
								? "暂未查到本次模型加工实例，可稍后刷新。"
								: "暂无符合条件的运行记录",
					}}
					expandable={{
						expandedRowKeys: expandedRowId ? [expandedRowId] : [],
						showExpandColumn: false,
						expandedRowRender: (record) => {
							const key = record.id;
							const tasks = logTasks[key] || [];
							const taskId = logTaskId[key];
							const observed = tasks.find((item) => item.task_id === taskId)?.try_number;
							return (
								<div style={{ padding: "8px 0" }}>
									<Space
										wrap
										style={{ marginBottom: 8, maxWidth: exactModelRun ? "100%" : undefined }}
										styles={exactModelRun ? { item: { minWidth: 0, maxWidth: "100%" } } : undefined}
									>
										<Text type="secondary">执行步骤</Text>
										<Select
											aria-label="执行步骤"
											value={taskId}
											options={tasks.map((task) => ({
												label: `${executionStepLabel(task.task_id)} · ${instanceStatusLabel(task.state)}`,
												value: task.task_id,
											}))}
											style={{ width: 260, maxWidth: exactModelRun ? "100%" : undefined }}
											disabled={logLoading[key]}
											onChange={(value) => void loadLog(record, value)}
										/>
										<Text type="secondary">执行次数</Text>
										<InputNumber
											aria-label="日志执行次数"
											min={1}
											max={Math.max(observed || 1, 1)}
											value={logTryNumber[key] || 1}
											disabled={logLoading[key]}
											onChange={(value) => {
												if (value) setLogTryNumber((prev) => ({ ...prev, [key]: value }));
											}}
										/>
										<Button
											size="small"
											disabled={logLoading[key]}
											onClick={() => void loadLog(record, undefined, true)}
										>
											刷新步骤
										</Button>
										<Button size="small" loading={logLoading[key]} onClick={() => void loadLog(record)}>
											重新加载
										</Button>
									</Space>
									<pre
										style={{
											background: "#1e1e1e",
											color: "#d4d4d4",
											fontFamily: "monospace",
											fontSize: 12,
											lineHeight: 1.6,
											padding: 16,
											borderRadius: 6,
											maxHeight: 400,
											overflow: "auto",
											whiteSpace: "pre-wrap",
											wordBreak: "break-word",
											margin: 0,
										}}
									>
										{logLoading[key] ? "正在读取日志…" : logContent[key] || "请选择执行步骤查看日志"}
									</pre>
								</div>
							);
						},
					}}
				/>
			</Card>
			<RecordDetailDrawer<OpsInstance>
				open={detailRow !== null}
				onClose={() => setDetailRow(null)}
				record={detailRow}
				columns={[
					...baseColumns,
					{ title: "调度标识", dataIndex: "dagId" },
					{ title: "结束时间", dataIndex: "finishedAt" },
				]}
				title="运行详情"
			/>
		</div>
	);
}
