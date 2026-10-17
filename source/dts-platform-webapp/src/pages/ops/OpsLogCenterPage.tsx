import { Alert, Button, Card, Input, InputNumber, Select, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import dayjs from "dayjs";
import { useCallback, useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { type AirflowTaskInstance, getDbtRunLog, listAirflowTaskInstances } from "@/api/platformApi";
import opsService, { type OpsInstance } from "@/api/services/opsService";
import { useLogPreview } from "@/components/log-preview/LogPreviewContext";
import { PageHeader } from "@/components/page-header";
import { actionColumn, appendDetailAction, CompactTable, RecordDetailDrawer } from "@/components/table";
import {
	executionStepLabel,
	formatRunDuration,
	instanceStatusColor,
	instanceStatusLabel,
	instanceTaskName,
	instanceTypeLabel,
	selectLogTask,
} from "./opsRunPresentation";

const { Text } = Typography;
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

export default function OpsLogCenterPage() {
	const [searchParams, setSearchParams] = useSearchParams();
	const entryKey = searchParams.get("entryKey") || "";
	const status = searchParams.get("status") || "";
	const focusedRunId = searchParams.get("runId") || "";
	const focusedDagId = searchParams.get("dagId") || "";
	const urlKeyword = searchParams.get("keyword") || "";
	const initialTaskId = searchParams.get("taskId") || "";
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
		setLoading(true);
		setFailure("");
		try {
			const list = await opsService.instances({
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
		} catch {
			if (current === sequence.current) setFailure("运行记录读取失败，请重新读取。");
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
		async (record: OpsInstance, selectedTaskId?: string, selectedAttempt?: number, refreshSteps = false) => {
			const key = record.id;
			if (!record.dagId || !record.externalRunId) return;
			const current = (logSequence.current[key] || 0) + 1;
			logSequence.current[key] = current;
			setLogLoading((prev) => ({ ...prev, [key]: true }));
			try {
				let tasks = refreshSteps ? undefined : logTasks[key];
				if (!tasks) {
					const result = await listAirflowTaskInstances(record.dagId, record.externalRunId);
					const observedTasks = Array.isArray(result?.task_instances) ? result.task_instances : [];
					tasks = observedTasks;
					if (current !== logSequence.current[key]) return;
					setLogTasks((prev) => ({ ...prev, [key]: observedTasks }));
				}
				const requested = selectedTaskId || logTaskId[key] || (focusedRunId ? initialTaskId : "");
				const task = requested ? tasks.find((item) => item.task_id === requested) : selectLogTask(tasks);
				if (!task) throw new Error("未找到本次运行的执行步骤，请刷新步骤后重试。");
				const tryNumber =
					selectedAttempt ??
					(refreshSteps || selectedTaskId ? task.try_number : logTryNumber[key]) ??
					task.try_number ??
					1;
				setLogTaskId((prev) => ({ ...prev, [key]: task.task_id }));
				setLogTryNumber((prev) => ({ ...prev, [key]: tryNumber }));
				const result = await getDbtRunLog(record.externalRunId, {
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
		[logTasks, logTaskId, logTryNumber, focusedRunId, initialTaskId],
	);
	useEffect(() => {
		if (!expandedRowId || logContent[expandedRowId] !== undefined || logLoading[expandedRowId]) return;
		const record = records.find((item) => item.id === expandedRowId);
		if (record) void loadLog(record);
	}, [expandedRowId, records, loadLog, logContent, logLoading]);
	useEffect(
		() => () => {
			for (const key of Object.keys(logSequence.current)) logSequence.current[key]++;
		},
		[],
	);

	const baseColumns: ColumnsType<OpsInstance> = [
		{ title: "任务名称", dataIndex: "artifactName", width: 260, render: (_, record) => instanceTaskName(record) },
		{
			title: "状态",
			dataIndex: "status",
			width: 100,
			render: (value) => <Tag color={instanceStatusColor(value)}>{instanceStatusLabel(value)}</Tag>,
		},
		{ title: "任务类型", dataIndex: "entryKey", width: 110, render: instanceTypeLabel },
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
	const columns = appendDetailAction(baseColumns, (row) => setDetailRow(row));
	return (
		<div className="space-y-6 px-6 py-6" style={{ minWidth: 0 }}>
			<PageHeader title="日志查看" />
			<Card>
				<Space wrap style={{ marginBottom: 16 }}>
					<Input.Search
						placeholder="搜索任务名称或运行编号"
						aria-label="任务名称或运行编号"
						value={keyword}
						onChange={(event) => setKeyword(event.target.value)}
						onSearch={(value) => updateFilters({ keyword: value.trim(), runId: "", dagId: "" })}
						allowClear
						style={{ width: 280, maxWidth: "100%" }}
					/>
					<Select
						aria-label="任务类型"
						value={entryKey}
						options={ENTRY_OPTIONS}
						onChange={(value) => updateFilters({ entryKey: value })}
						style={{ width: 150 }}
					/>
					<Select
						aria-label="运行状态"
						value={status}
						options={STATUS_OPTIONS}
						onChange={(value) => updateFilters({ status: value })}
						style={{ width: 130 }}
					/>
					<Button onClick={() => void loadRecords()}>刷新</Button>
					{focusedRunId ? (
						<Button onClick={() => updateFilters({ runId: "", dagId: "", taskId: "" })}>查看全部运行</Button>
					) : null}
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
					dataSource={records}
					loading={loading}
					scroll={{ x: 1200 }}
					locale={{ emptyText: failure ? "运行记录尚未读取成功" : "暂无符合条件的运行记录" }}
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
									<Space wrap style={{ marginBottom: 8 }}>
										<Text type="secondary">执行步骤</Text>
										<Select
											aria-label="执行步骤"
											value={taskId}
											options={tasks.map((task) => ({
												label: `${executionStepLabel(task.task_id)} · ${instanceStatusLabel(task.state)}`,
												value: task.task_id,
											}))}
											style={{ width: 260 }}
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
											onClick={() => void loadLog(record, undefined, undefined, true)}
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
