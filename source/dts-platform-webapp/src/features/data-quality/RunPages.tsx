import { qualityDiagnosticText } from "./qualityExecutionContract";
import { SearchOutlined } from "@ant-design/icons";
import { Alert, Button, Card, Descriptions, Input, Progress, Radio, Select, Space, Tabs, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router";
import { toast } from "sonner";
import {
	cancelQualityWorkflow,
	getQualityRun,
	getQualityWorkflow,
	listCleansingFunctions,
	listFailingRows,
	listIssues,
	listQualityRules,
	listQualityRuns,
	listQualityWorkflows,
	type QualityCleansingFunction,
	retryQualityWorkflow,
} from "@/api/platformApi";
import { actionColumn, CompactTable } from "@/components/table";
import { qualityLabel } from "@/utils/customerDisplayLabels";
import { formatTime } from "@/utils/textUtils";
import { QualityCleansingModal } from "./QualityCleansingModal";
import {
	QualityAlertStatus,
	QualityEmpty,
	QualityMetric,
	QualityPageHeading,
	QualityStatus,
	UnavailableCapability,
} from "./QualityShared";
import {
	hasRetryCapacity,
	isActiveWorkflow,
	isRetryableWorkflow,
	QualityWorkflowEvidenceDrawer,
	workflowTriggerLabel,
} from "./QualityWorkflowEvidenceDrawer";
import { qualityPath } from "./qualityRoutes";
import {
	displayName,
	getQualityRunCounts,
	type QualityRule,
	type QualityRun,
	type QualityWorkflowRun,
	qualityRuleNameLabel,
	selectWorkflowAlertRun,
	toList,
} from "./qualityTypes";
import type { RunIssue } from "./runIssueDisposition";
import { RunIssueDisposition } from "./RunIssueDisposition";
import { useDefaultLakeDatasets } from "./useDefaultLakeDatasets";
import { useQualityMaintainerAccess } from "./useQualityAccess";

type RunListView = "workflow" | "legacy" | "issues" | "cleansing";

function extractSuggestedColumnsFromRule(rule?: QualityRule): string[] {
	if (!rule) return [];
	const cols = new Set<string>();
	const addCols = (raw: unknown) => {
		if (!raw) return;
		if (Array.isArray(raw)) {
			raw.forEach((item) => addCols(item));
			return;
		}
		for (const part of String(raw).split(",")) {
			const trimmed = part.trim();
			if (trimmed) cols.add(trimmed);
		}
	};
	addCols(rule.bindings?.[0]?.fieldRefs);
	const rawDef = rule.latestVersion?.definition ?? rule.definition;
	if (rawDef) {
		try {
			const def = (typeof rawDef === "string" ? JSON.parse(rawDef) : rawDef) as Record<string, unknown>;
			if (def && typeof def === "object") {
				addCols(def.fieldRefs);
				addCols(def.targetColumns);
				addCols(def.column);
				addCols(def.columns);
				if (def.params && typeof def.params === "object") {
					const params = def.params as Record<string, unknown>;
					addCols(params.column);
					addCols(params.columns);
				}
			}
		} catch {
			// ignore invalid JSON definition
		}
	}
	return Array.from(cols);
}

function resolveRunListView(tabParam: string | null, canManage: boolean, defaultView?: RunListView): RunListView {
	if (tabParam === "cleansing") return "cleansing";
	if (tabParam === "issues" || tabParam === "my-issues") return "issues";
	if (tabParam === "legacy") return "legacy";
	if (tabParam === "workflow") return "workflow";
	if (defaultView) return defaultView;
	return canManage ? "workflow" : "issues";
}

export function IssueListPage() {
	return <RunListPage defaultView="issues" />;
}

export function RunListPage({ defaultView }: { defaultView?: RunListView } = {}) {
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const canManage = useQualityMaintainerAccess();
	const { datasets } = useDefaultLakeDatasets();
	const [runs, setRuns] = useState<QualityRun[]>([]);
	const [workflows, setWorkflows] = useState<QualityWorkflowRun[]>([]);
	const [rules, setRules] = useState<QualityRule[]>([]);
	const [issues, setIssues] = useState<RunIssue[]>([]);
	const [issuesError, setIssuesError] = useState("");
	const [issueScope, setIssueScope] = useState<"mine" | "all">("mine");
	const [issueStatusFilter, setIssueStatusFilter] = useState<string>();
	const [selectedWorkflow, setSelectedWorkflow] = useState<QualityWorkflowRun>();
	const [workflowLoading, setWorkflowLoading] = useState(false);
	const [actingId, setActingId] = useState("");
	const [loading, setLoading] = useState(true);
	const [status, setStatus] = useState<string>();
	const [keyword, setKeyword] = useState("");
	const [view, setView] = useState<RunListView>(() =>
		resolveRunListView(searchParams.get("tab"), canManage, defaultView),
	);
	const [cleansingFunctions, setCleansingFunctions] = useState<QualityCleansingFunction[]>([]);
	const [cleansingRunId, setCleansingRunId] = useState<string>("");

	const load = useCallback(
		async (silent = false) => {
			if (!silent) setLoading(true);
			setIssuesError("");
			try {
				const issueParams: Record<string, unknown> = {
					assignedTo: canManage && issueScope === "all" ? undefined : "me",
					limit: 100,
				};
				if (issueStatusFilter) {
					issueParams.status = issueStatusFilter;
				}
				const [workflowResponse, runResponse, ruleResponse, cleansingResponse, issueResponse] = await Promise.all([
					canManage ? listQualityWorkflows({ limit: 200 }).catch(() => []) : Promise.resolve([]),
					canManage ? listQualityRuns({ limit: 300 }) : Promise.resolve([]),
					listQualityRules().catch(() => []),
					listCleansingFunctions().catch(() => []),
					listIssues(issueParams).catch((err) => {
						setIssuesError(err instanceof Error ? err.message : "问题工单加载失败");
						return [];
					}),
				]);
				setWorkflows(toList<QualityWorkflowRun>(workflowResponse));
				const loadedRuns = toList<QualityRun>(runResponse);
				setRuns(loadedRuns);
				setRules(toList<QualityRule>(ruleResponse));
				setCleansingFunctions(toList<QualityCleansingFunction>(cleansingResponse));
				setIssues(toList<RunIssue>(issueResponse));
				setCleansingRunId((prev) => prev || loadedRuns[0]?.id || "");
			} catch (error) {
				if (!silent && canManage) toast.error(error instanceof Error ? error.message : "运行记录加载失败");
			} finally {
				if (!silent) setLoading(false);
			}
		},
		[canManage, issueScope, issueStatusFilter],
	);

	useEffect(() => {
		void load();
	}, [load]);

	const ruleNames = useMemo(
		() => new Map(rules.map((item) => [item.id, qualityRuleNameLabel(item.name || item.id)])),
		[rules],
	);
	const datasetNames = useMemo(() => new Map(datasets.map((item) => [item.id, item.name])), [datasets]);
	const alertRunByJob = useMemo(() => {
		const map = new Map<string, QualityRun>();
		for (const run of runs) {
			if (!run.jobId) continue;
			const alertStatus = String(run.alertStatus || "").toUpperCase();
			if (alertStatus === "ALERTED") {
				const existing = map.get(run.jobId);
				if (!existing || String(existing.alertStatus || "").toUpperCase() !== "ALERTED") {
					map.set(run.jobId, run);
				}
			} else if (alertStatus === "RESOLVED" && !map.has(run.jobId)) {
				map.set(run.jobId, run);
			}
		}
		return map;
	}, [runs]);
	const filteredRuns = useMemo(() => {
		const query = keyword.trim().toLowerCase();
		return runs
			.filter((run) => !run.jobId)
			.filter((run) => !status || String(run.status || "").toUpperCase() === status)
			.filter(
				(run) =>
					!query ||
					[run.id, ruleNames.get(String(run.ruleId)), datasetNames.get(String(run.datasetId))].some((value) =>
						String(value || "")
							.toLowerCase()
							.includes(query),
					),
			);
	}, [datasetNames, keyword, ruleNames, runs, status]);
	const filteredWorkflows = useMemo(() => {
		const query = keyword.trim().toLowerCase();
		return workflows
			.filter((workflow) => !status || String(workflow.status || "").toUpperCase() === status)
			.filter(
				(workflow) =>
					!query ||
					[datasetNames.get(String(workflow.datasetId)), workflowTriggerLabel(workflow.triggerType)].some((value) =>
						String(value || "")
							.toLowerCase()
							.includes(query),
					),
			);
	}, [datasetNames, keyword, status, workflows]);
	const filteredIssues = useMemo(() => {
		const query = keyword.trim().toLowerCase();
		return issues.filter(
			(item) =>
				!query ||
				[
					item.title,
					item.summary,
					item.assignedTo,
					item.runSummary?.ruleName,
					item.runSummary?.datasetName,
					datasetNames.get(String(item.datasetId)),
				].some((value) =>
					String(value || "")
						.toLowerCase()
						.includes(query),
				),
		);
	}, [datasetNames, issues, keyword]);

	const openWorkflow = useCallback(async (workflowId: string, silent = false) => {
		if (!silent) setWorkflowLoading(true);
		try {
			setSelectedWorkflow((await getQualityWorkflow(workflowId)) as QualityWorkflowRun);
		} catch (error) {
			if (!silent) toast.error(error instanceof Error ? error.message : "验证详情加载失败");
		} finally {
			if (!silent) setWorkflowLoading(false);
		}
	}, []);

	useEffect(() => {
		const workflowId = searchParams.get("workflowId");
		if (workflowId) void openWorkflow(workflowId);
	}, [openWorkflow, searchParams]);

	const hasActiveWorkflow = workflows.some((workflow) => isActiveWorkflow(workflow.status));
	useEffect(() => {
		if (!hasActiveWorkflow && !isActiveWorkflow(selectedWorkflow?.status)) return undefined;
		const timer = window.setInterval(() => {
			void load(true);
			if (selectedWorkflow?.id) void openWorkflow(selectedWorkflow.id, true);
		}, 5_000);
		return () => window.clearInterval(timer);
	}, [hasActiveWorkflow, load, openWorkflow, selectedWorkflow?.id, selectedWorkflow?.status]);

	const selectWorkflow = (workflowId: string) => {
		const next = new URLSearchParams(searchParams);
		next.set("workflowId", workflowId);
		setSearchParams(next);
	};

	const closeWorkflow = () => {
		setSelectedWorkflow(undefined);
		const next = new URLSearchParams(searchParams);
		next.delete("workflowId");
		setSearchParams(next, { replace: true });
	};

	const retryWorkflow = async (workflow: QualityWorkflowRun) => {
		if (!canManage || !isRetryableWorkflow(workflow.status) || !hasRetryCapacity(workflow)) return;
		setActingId(workflow.id);
		try {
			const retried = (await retryQualityWorkflow(
				workflow.id,
				`quality-workflow:retry:${workflow.id}`,
			)) as QualityWorkflowRun;
			toast.success("重新验证已启动");
			await load();
			setSelectedWorkflow(retried);
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "重新验证启动失败");
		} finally {
			setActingId("");
		}
	};

	const cancelWorkflow = async (workflow: QualityWorkflowRun) => {
		if (!canManage || !isActiveWorkflow(workflow.status)) return;
		setActingId(workflow.id);
		try {
			const cancelled = (await cancelQualityWorkflow(workflow.id)) as QualityWorkflowRun;
			toast.success("本次质量验证已取消，已生成的规则证据继续保留");
			await load(true);
			setSelectedWorkflow(cancelled);
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "取消质量验证失败");
		} finally {
			setActingId("");
		}
	};

	const columns: ColumnsType<QualityRun> = [
		{
			title: "运行 ID",
			dataIndex: "id",
			minWidth: 190,
			ellipsis: true,
			render: (value, row) => (
				<Button type="link" onClick={() => navigate(qualityPath("run-detail", { runId: row.id }))}>
					{displayName(value)}
				</Button>
			),
		},
		{ title: "状态", dataIndex: "status", width: 110, render: (value) => <QualityStatus status={value} /> },
		{ title: "触发方式", dataIndex: "triggerType", width: 110, render: (value) => <Tag>{displayName(value)}</Tag> },
		{
			title: "规则",
			dataIndex: "ruleId",
			minWidth: 160,
			ellipsis: true,
			render: (value) => ruleNames.get(String(value)) || displayName(value),
		},
		{
			title: "数据资产",
			dataIndex: "datasetId",
			minWidth: 160,
			ellipsis: true,
			render: (value) => datasetNames.get(String(value)) || displayName(value),
		},
		{ title: "开始时间", dataIndex: "startedAt", width: 180, render: formatTime },
		{
			title: "耗时",
			dataIndex: "durationMs",
			width: 110,
			render: (value) => (value == null ? "-" : `${Number(value).toLocaleString()} 毫秒`),
		},
		{
			title: "失败行数",
			dataIndex: "failingRowCount",
			width: 110,
			render: (_value, run) =>
				getQualityRunCounts(run).hasStatistics ? getQualityRunCounts(run).failed.toLocaleString() : "暂无统计",
		},
		{
			title: "告警状态",
			key: "alertStatus",
			width: 180,
			render: (_value, run) => (
				<QualityAlertStatus
					alertStatus={run.alertStatus}
					alertOwnerLogin={run.alertOwnerLogin}
					alertRecoveredAt={run.alertRecoveredAt}
				/>
			),
		},
	];
	const workflowColumns: ColumnsType<QualityWorkflowRun> = [
		{ title: "触发方式", dataIndex: "triggerType", width: 150, render: workflowTriggerLabel },
		{ title: "状态", dataIndex: "status", width: 110, render: (value) => <QualityStatus status={value} /> },
		{
			title: "数据资产",
			dataIndex: "datasetId",
			minWidth: 180,
			ellipsis: true,
			render: (value) => datasetNames.get(String(value)) || "当前数据资产",
		},
		{
			title: "规则进度",
			width: 120,
			render: (_, row) => `${row.completedRunCount || 0}/${row.expectedRunCount || 0}`,
		},
		{
			title: "告警状态",
			key: "alertStatus",
			width: 180,
			render: (_, row) => {
				const fallbackAlertRun = alertRunByJob.get(row.id);
				const alertRun = selectWorkflowAlertRun([
					...(row.ruleRuns || []),
					...(fallbackAlertRun ? [fallbackAlertRun] : []),
				]);
				return (
					<QualityAlertStatus
						alertStatus={alertRun?.alertStatus}
						alertOwnerLogin={alertRun?.alertOwnerLogin}
						alertRecoveredAt={alertRun?.alertRecoveredAt}
					/>
				);
			},
		},
		{ title: "开始时间", dataIndex: "startedAt", width: 180, render: formatTime },
		{ title: "完成时间", dataIndex: "finishedAt", width: 180, render: formatTime },
		actionColumn<QualityWorkflowRun>(
			(row) => [
				{ key: "view", label: "查看", onClick: () => selectWorkflow(row.id) },
				{
					key: "cancel",
					label: "取消",
					danger: true,
					hidden: !isActiveWorkflow(row.status),
					disabled: !canManage,
					confirm: "确认取消本次质量验证？已生成的规则记录会保留。",
					loading: actingId === row.id,
					onClick: () => void cancelWorkflow(row),
				},
				{
					key: "retry",
					label: "重新验证",
					disabled: !canManage || !isRetryableWorkflow(row.status) || !hasRetryCapacity(row),
					loading: actingId === row.id,
					onClick: () => void retryWorkflow(row),
				},
			],
			{ width: 220, fixed: false },
		),
	];

	const issueColumns: ColumnsType<RunIssue> = [
		{
			title: "工单标题",
			dataIndex: "title",
			minWidth: 220,
			ellipsis: true,
			render: (value, row) => {
				const isQualityRunSource = String(row.sourceType || "").toUpperCase() === "QUALITY_RUN" && Boolean(row.sourceId);
				return isQualityRunSource && row.sourceId ? (
					<Button type="link" onClick={() => navigate(qualityPath("run-detail", { runId: row.sourceId as string }))}>
						{value || row.id}
					</Button>
				) : (
					value || row.id
				);
			},
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 110,
			render: (value) => <QualityStatus status={value} />,
		},
		{
			title: "优先级 / 严重性",
			key: "priority",
			width: 160,
			render: (_, row) => (
				<Space size={4}>
					<Tag>{displayName(row.priority)}</Tag>
					<Tag>{displayName(row.severity)}</Tag>
				</Space>
			),
		},
		{
			title: "规则 / 数据资产",
			key: "summary",
			minWidth: 200,
			ellipsis: true,
			render: (_, row) => {
				const ruleLabel = row.runSummary?.ruleName || "-";
				const dsLabel =
					row.runSummary?.datasetName ||
					datasetNames.get(String(row.datasetId)) ||
					displayName(row.datasetId);
				return `${ruleLabel} / ${dsLabel}`;
			},
		},
		{
			title: "责任人",
			dataIndex: "assignedTo",
			width: 120,
			render: (value) => value || "待认领",
		},
		{
			title: "处置时限",
			dataIndex: "dueAt",
			width: 210,
			render: (value, row) => (
				<Space size={4}>
					<Tag color={row.overdue ? "red" : "green"}>{row.overdue ? "已逾期" : "未逾期"}</Tag>
					<span>{formatTime(value)}</span>
				</Space>
			),
		},
		actionColumn<RunIssue>(
			(row) => {
				const isQualityRunSource = String(row.sourceType || "").toUpperCase() === "QUALITY_RUN" && Boolean(row.sourceId);
				return [
					{
						key: "dispose",
						label: "查看与处置",
						hidden: !isQualityRunSource,
						onClick: () => {
							if (isQualityRunSource && row.sourceId) {
								navigate(qualityPath("run-detail", { runId: row.sourceId }));
							}
						},
					},
				];
			},
			{ width: 130, fixed: false },
		),
	];

	const selectedCleansingRun = useMemo(
		() => runs.find((item) => String(item.id) === cleansingRunId),
		[cleansingRunId, runs],
	);
	const selectedCleansingRule = useMemo(
		() => rules.find((item) => String(item.id) === String(selectedCleansingRun?.ruleId || "")),
		[rules, selectedCleansingRun?.ruleId],
	);
	const selectedCleansingColumns = useMemo(
		() => extractSuggestedColumnsFromRule(selectedCleansingRule),
		[selectedCleansingRule],
	);
	const cleansingRunOptions = useMemo(
		() =>
			runs.map((item) => {
				const ds = datasetNames.get(String(item.datasetId)) || item.datasetId || "未知资产";
				const rn = ruleNames.get(String(item.ruleId)) || item.ruleId || "未知规则";
				return {
					value: String(item.id),
					label: `${ds} · ${rn} · ${displayName(item.status)} (${formatTime(item.startedAt)})`,
				};
			}),
		[datasetNames, ruleNames, runs],
	);

	return (
		<div className="dq-page">
			<QualityPageHeading
				title="运行记录与规则清洗"
				actions={
					<Button loading={loading} onClick={() => void load()}>
						刷新
					</Button>
				}
			/>
			<QualityWorkflowEvidenceDrawer
				workflow={selectedWorkflow}
				loading={workflowLoading}
				canManage={canManage}
				retrying={Boolean(selectedWorkflow && actingId === selectedWorkflow.id)}
				cancelling={Boolean(selectedWorkflow && actingId === selectedWorkflow.id)}
				ruleNames={ruleNames}
				onClose={closeWorkflow}
				onRetry={(workflow) => void retryWorkflow(workflow)}
				onCancel={(workflow) => void cancelWorkflow(workflow)}
			/>
			{!selectedWorkflow ? (
				<>
					{view !== "cleansing" ? (
						<Card size="small">
							<Space wrap>
								<Input
									prefix={<SearchOutlined />}
									allowClear
									placeholder={view === "issues" ? "搜索工单标题、规则或数据资产" : "搜索运行、规则或数据资产"}
									value={keyword}
									onChange={(event) => setKeyword(event.target.value)}
									style={{ width: 360 }}
								/>
								{view === "issues" ? (
									<>
										<Select
											allowClear
											placeholder="全部工单状态"
											value={issueStatusFilter}
											onChange={setIssueStatusFilter}
											style={{ width: 160 }}
											options={["OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"].map((value) => ({
												value,
												label: displayName(value),
											}))}
										/>
										{canManage ? (
											<Radio.Group
												optionType="button"
												buttonStyle="solid"
												value={issueScope}
												onChange={(event) => setIssueScope(event.target.value)}
												options={[
													{ label: "指派给我的", value: "mine" },
													{ label: "全部工单", value: "all" },
												]}
											/>
										) : null}
									</>
								) : (
									<Select
										allowClear
										placeholder="全部状态"
										value={status}
										onChange={setStatus}
										style={{ width: 160 }}
										options={["QUEUED", "RUNNING", "PASSED", "SUCCEEDED", "FAILED", "BLOCKED", "CANCELLED", "SKIPPED"].map(
											(value) => ({
												value,
												label: displayName(value),
											}),
										)}
									/>
								)}
							</Space>
						</Card>
					) : null}
					<Tabs
						activeKey={view}
						onChange={(key) => {
							const nextView = key as RunListView;
							setView(nextView);
							setStatus(undefined);
							const next = new URLSearchParams(searchParams);
							next.set("tab", nextView);
							setSearchParams(next, { replace: true });
						}}
						items={[
							{
								key: "workflow",
								label: `验证工作流（${workflows.length}）`,
								children: !canManage ? (
									<Alert
										showIcon
										type="info"
										message="当前角色仅开放「我的问题工单」处置视图"
										description="完整质量验证工作流记录需治理维护者权限。"
									/>
								) : (
									<CompactTable
										rowKey="id"
										loading={loading}
										columns={workflowColumns}
										dataSource={filteredWorkflows}
										pagination={{ pageSize: 10 }}
									/>
								),
							},
							{
								key: "legacy",
								label: `历史规则运行（${runs.filter((run) => !run.jobId).length}）`,
								children: !canManage ? (
									<Alert
										showIcon
										type="info"
										message="当前角色仅开放「我的问题工单」处置视图"
										description="历史规则运行明细需治理维护者权限。"
									/>
								) : (
									<CompactTable
										rowKey="id"
										loading={loading}
										columns={columns}
										dataSource={filteredRuns}
										pagination={{ pageSize: 10 }}
									/>
								),
							},
							{
								key: "issues",
								label: `我的问题工单（${filteredIssues.length}）`,
								children: issuesError ? (
									<Alert
										showIcon
										type="error"
										message="问题工单加载失败"
										description={issuesError}
										action={<Button onClick={() => void load()}>重试</Button>}
									/>
								) : (
									<CompactTable<RunIssue>
										rowKey="id"
										loading={loading}
										columns={issueColumns}
										dataSource={filteredIssues}
										pagination={{ pageSize: 10 }}
									/>
								),
							},
							{
								key: "cleansing",
								label: `规则清洗工作台（${cleansingFunctions.length} 个清洗模型）`,
								children: !canManage ? (
									<Alert
										showIcon
										type="info"
										message="当前角色仅开放「我的问题工单」处置视图"
										description="数据清洗执行工作台需治理维护者权限。"
									/>
								) : (
									<Space direction="vertical" size={16} style={{ width: "100%" }}>
										<Card
											size="small"
											title="按质量规则匹配清洗模型"
											extra={
												<Tag color="blue">{cleansingFunctions.length} 个已注册清洗模型</Tag>
											}
										>
											<Space direction="vertical" size={12} style={{ width: "100%" }}>
												<Alert
													showIcon
													type="info"
													message="支持按质量检测运行自动匹配对应清洗模型并输出至加工层"
													description="选择任意质量运行记录后，系统会自动按规则定义/模板匹配适用清洗模型，经只读预览和校验和确认后执行清洗，源表保持原样。"
												/>
												<div>
													<div className="mb-1 text-xs font-medium text-slate-600">选择待清洗的质量运行记录</div>
													<Select
														showSearch
														allowClear
														optionFilterProp="label"
														style={{ width: "100%" }}
														placeholder="选择质量检测运行记录"
														value={cleansingRunId || undefined}
														onChange={(val) => setCleansingRunId(val || "")}
														options={cleansingRunOptions}
													/>
												</div>
											</Space>
										</Card>
										{cleansingRunId ? (
											<QualityCleansingModal
												open={Boolean(cleansingRunId)}
												runId={cleansingRunId}
												canManage={canManage}
												datasetName={
													selectedCleansingRun?.datasetId
														? datasetNames.get(String(selectedCleansingRun.datasetId)) ||
															String(selectedCleansingRun.datasetId)
														: undefined
												}
												suggestedColumns={selectedCleansingColumns}
												ruleDefinition={
													selectedCleansingRule?.latestVersion?.definition ??
													selectedCleansingRule?.definition
												}
												onClose={() => setCleansingRunId("")}
												onExecuted={() => void load(true)}
											/>
										) : null}
										<Card size="small" title="内置数据清洗模型目录">
											<CompactTable<QualityCleansingFunction>
												rowKey="code"
												size="small"
												dataSource={cleansingFunctions}
												pagination={{ pageSize: 10 }}
												columns={[
													{ title: "模型编码", dataIndex: "code", width: 180 },
													{ title: "模型名称", dataIndex: "name", width: 180 },
													{
														title: "分类",
														dataIndex: "category",
														width: 120,
														render: (v?: string) => (v ? <Tag color="blue">{v}</Tag> : "-"),
													},
													{
														title: "参数要求",
														key: "params",
														width: 180,
														render: (_: unknown, fn) =>
															fn.parameterless === false && fn.requiredParams?.length ? (
																<Tag color="orange">{fn.requiredParams.join(", ")}</Tag>
															) : (
																<Tag color="green">免参数</Tag>
															),
													},
													{ title: "说明", dataIndex: "description", ellipsis: true, render: (v?: string) => v || "-" },
												]}
											/>
										</Card>
									</Space>
								),
							},
						]}
					/>
				</>
			) : null}
		</div>
	);
}

export function RunDetailPage() {
	const { runId = "" } = useParams();
	const navigate = useNavigate();
	const canManage = useQualityMaintainerAccess();
	const { datasets } = useDefaultLakeDatasets();
	const [run, setRun] = useState<QualityRun>();
	const [runRule, setRunRule] = useState<QualityRule>();
	const [fallbackIssue, setFallbackIssue] = useState<RunIssue>();
	const [forbiddenRunAccess, setForbiddenRunAccess] = useState(false);
	const [failingRows, setFailingRows] = useState<Array<Record<string, unknown>>>([]);
	const [failingPage, setFailingPage] = useState(1);
	const [failingPageSize, setFailingPageSize] = useState(20);
	const [failingTotal, setFailingTotal] = useState(0);
	const [failingLoading, setFailingLoading] = useState(false);
	const [loading, setLoading] = useState(true);
	const [loadError, setLoadError] = useState("");
	const [cleansingOpen, setCleansingOpen] = useState(false);
	const loadSequence = useRef(0);
	const activeRunId = useRef(runId);
	activeRunId.current = runId;

	const loadFailingPage = useCallback(
		async (requestedRunId: string, page: number, pageSize: number, detailFallback?: QualityRun) => {
			const sequence = loadSequence.current;
			setFailingLoading(true);
			try {
				const response = await listFailingRows(requestedRunId, { page: page - 1, size: pageSize });
				if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
				const content = toList<Record<string, unknown>>(response);
				const rawTotal =
					response && typeof response === "object" && !Array.isArray(response)
						? Number((response as { totalElements?: unknown }).totalElements)
						: NaN;
				const nextTotal = Number.isFinite(rawTotal) && rawTotal >= 0 ? rawTotal : content.length;
				setFailingRows(content);
				setFailingTotal(nextTotal);
				setFailingPage(page);
				setFailingPageSize(pageSize);
			} catch {
				if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
				const fallbackSample = detailFallback?.failingRowsSample || [];
				setFailingRows(fallbackSample);
				setFailingTotal(fallbackSample.length);
			} finally {
				if (sequence === loadSequence.current && activeRunId.current === requestedRunId) {
					setFailingLoading(false);
				}
			}
		},
		[],
	);

	const load = useCallback(async () => {
		const requestedRunId = runId;
		const sequence = ++loadSequence.current;
		setLoading(true);
		setLoadError("");
		setForbiddenRunAccess(false);
		setRun(undefined);
		setRunRule(undefined);
		setFallbackIssue(undefined);
		setFailingRows([]);
		setFailingPage(1);
		setFailingTotal(0);
		try {
			const detail = (await getQualityRun(requestedRunId, !canManage ? { silent: true } : undefined)) as QualityRun;
			if (!detail?.id || String(detail.id) !== requestedRunId) throw new Error("未找到该质量运行");
			if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
			setRun(detail);
			if (detail.ruleId) {
				void listQualityRules()
					.then((response) => {
						if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
						const matched = toList<QualityRule>(response).find(
							(item) => String(item.id) === String(detail.ruleId),
						);
						setRunRule(matched);
					})
					.catch(() => {
						// ignore rule metadata fetch errors
					});
			}
			await loadFailingPage(requestedRunId, 1, failingPageSize, detail);
		} catch (error) {
			if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
			const message = error instanceof Error ? error.message : "运行详情加载失败";
			const statusCode = (error as { response?: { status?: number } })?.response?.status;
			if (!canManage || statusCode === 403 || /无权|权限|403|forbidden/i.test(message)) {
				setForbiddenRunAccess(true);
				setLoadError("");
			} else {
				setLoadError(message);
			}
		} finally {
			if (sequence === loadSequence.current && activeRunId.current === requestedRunId) setLoading(false);
		}
	}, [canManage, failingPageSize, loadFailingPage, runId]);

	useEffect(() => {
		void load();
	}, [load]);

	const { total, passed, failed, passRate, hasStatistics } = getQualityRunCounts(run);
	const datasetName = datasets.find((item) => item.id === run?.datasetId)?.name || run?.datasetId;
	const suggestedColumns = useMemo(
		() =>
			Array.from(
				new Set([
					...extractSuggestedColumnsFromRule(runRule),
					...failingRows
						.map((row) => String(row.columnName || "").trim())
						.filter(Boolean),
				]),
			),
		[failingRows, runRule],
	);
	const sampleColumns = useMemo<ColumnsType<Record<string, unknown>>>(() => {
		const rawKeys = Array.from(
			new Set(
				failingRows.flatMap((row) =>
					row.rowData && typeof row.rowData === "object" ? Object.keys(row.rowData as Record<string, unknown>) : [],
				),
			),
		).slice(0, 10);
		return [
			{ title: "行标识", dataIndex: "rowId", key: "rowId", width: 120, ellipsis: true },
			{ title: "字段", dataIndex: "columnName", key: "columnName", width: 140, ellipsis: true },
			{ title: "实际值", dataIndex: "actualValue", key: "actualValue", width: 140, ellipsis: true },
			{ title: "失败原因", dataIndex: "failReason", key: "failReason", width: 180, ellipsis: true },
			...rawKeys.map((key) => ({
				title: key,
				key: `rowData.${key}`,
				ellipsis: true,
				render: (_: unknown, row: Record<string, unknown>) =>
					displayName((row.rowData as Record<string, unknown> | undefined)?.[key]),
			})),
		];
	}, [failingRows]);

	if (!loading && forbiddenRunAccess) {
		const summary = fallbackIssue?.runSummary;
		return (
			<div className="dq-page">
				<QualityPageHeading
					title="质量问题处置"
					actions={[
						<Button key="back" onClick={() => navigate(`${qualityPath("run-records")}?tab=issues`)}>
							返回我的问题工单
						</Button>,
						<Button key="reload" loading={loading} onClick={() => void load()}>
							刷新
						</Button>,
					]}
				/>
				<Alert
					showIcon
					type="info"
					message="当前账号仅具备质量问题工单处置权限"
					description="出于数据权限隔离要求，暂不展示完整 SQL 与样本行明细；您可基于受控运行摘要完成认领、记录处理结论及状态流转。"
				/>
				{summary ? (
					<Card title="受限运行摘要（来自问题工单）" size="small">
						<Descriptions column={{ xs: 1, md: 3 }} size="small">
							<Descriptions.Item label="规则名称">
								{summary.ruleName || displayName(summary.ruleId)}
							</Descriptions.Item>
							<Descriptions.Item label="数据资产">
								{summary.datasetName || displayName(summary.datasetId)}
							</Descriptions.Item>
							<Descriptions.Item label="运行状态">
								<QualityStatus status={summary.status} />
							</Descriptions.Item>
							<Descriptions.Item label="扫描行数">
								{summary.rowsTotal != null ? Number(summary.rowsTotal).toLocaleString() : "暂无统计"}
							</Descriptions.Item>
							<Descriptions.Item label="失败行数">
								{summary.failingRowCount != null ? Number(summary.failingRowCount).toLocaleString() : "暂无统计"}
							</Descriptions.Item>
							<Descriptions.Item label="通过率">
								{summary.statisticsStatus === "EXACT" &&
								summary.executionOutcome === "OK" &&
								summary.passRate != null
									? `${Number(summary.passRate).toFixed(2)}%`
									: "暂无统计"}
							</Descriptions.Item>
							<Descriptions.Item label="告警状态">
								<QualityAlertStatus
									alertStatus={summary.alertStatus}
									alertOwnerLogin={summary.alertOwnerLogin}
								/>
							</Descriptions.Item>
							<Descriptions.Item label="完成时间">{formatTime(summary.finishedAt)}</Descriptions.Item>
						</Descriptions>
					</Card>
				) : null}
				<RunIssueDisposition runId={runId} existingOnly onIssueLoaded={setFallbackIssue} />
			</div>
		);
	}

	if (!loading && loadError) {
		return (
			<div className="dq-page">
				<QualityEmpty description={`运行详情加载失败：${loadError}`} />
				<RunIssueDisposition runId={runId} existingOnly onIssueLoaded={setFallbackIssue} />
			</div>
		);
	}

	return (
		<div className="dq-page">
			<QualityPageHeading
				title="运行详情"
				actions={[
					<Button key="back" onClick={() => navigate(qualityPath("run-records"))}>
						返回运行记录
					</Button>,
					run?.jobId ? (
						<Button
							key="workflow"
							onClick={() =>
								navigate(`${qualityPath("run-records")}?workflowId=${encodeURIComponent(run.jobId || "")}`)
							}
						>
							查看完整验证
						</Button>
					) : null,
					<Button key="reload" loading={loading} onClick={() => void load()}>
						刷新
					</Button>,
				]}
			/>
			{run?.status && ["FAILED", "ERROR"].includes(run.status.toUpperCase()) ? (
				<Alert
					showIcon
					type="error"
					message="质量检测未通过"
					description={run.message || qualityLabel(run.errorCategory, "请检查失败样本与执行 SQL。")}
				/>
			) : null}
			{String(run?.alertStatus || "").toUpperCase() === "ALERTED" ? (
				<Alert
					showIcon
					type="warning"
					message="已触发质量告警"
					description={
						run?.alertOwnerLogin
							? `告警已通知负责人：${run.alertOwnerLogin}，请及时核查并处理。`
							: "该次质量检测已触发告警，请及时核查并处理。"
					}
				/>
			) : String(run?.alertStatus || "").toUpperCase() === "RESOLVED" ? (
				<Alert
					showIcon
					type="success"
					message="质量告警已恢复"
					description={
						run?.alertRecoveredAt
							? `恢复时间：${formatTime(run.alertRecoveredAt)}。`
							: "该次质量运行的告警状态已恢复。"
					}
				/>
			) : null}
			{run?.outcome ? <Card title="检测结论">
                <p>业务结论：{run.outcome.qualityOutcome === "PASSED" ? "检查通过" : run.outcome.qualityOutcome === "VIOLATION" ? "发现违规数据" : "暂无有效结论"}</p>
                <p>执行状态：{run.outcome.executionOutcome === "OK" ? "正常完成" : "执行未完成"}</p>
                {run.outcome.violationOccurrences != null && run.outcome.qualityOutcome === "VIOLATION" ? <p>已确认违规记录次数：{run.outcome.violationOccurrences}（多语句可能重复）</p> : null}
                {run.outcome.statisticsStatus !== "EXACT" ? <p>精确统计不可用，不计入通过率和质量评分。</p> : null}
                {run.outcome.diagnostics.map((item, index) => <p key={index}>{qualityDiagnosticText(item)}</p>)}
            </Card> : null}
			<div className="dq-metric-grid">
				<QualityMetric label="扫描行数" value={hasStatistics ? total.toLocaleString() : "暂无统计"} />
				<QualityMetric label="通过行数" value={hasStatistics ? passed.toLocaleString() : "暂无统计"} color="#52c41a" />
				<QualityMetric label="失败行数" value={hasStatistics ? failed.toLocaleString() : "暂无统计"} color="#ff4d4f" />
				<QualityMetric
					label="通过率"
					value={hasStatistics ? `${passRate}%` : "暂无统计"}
					note={hasStatistics ? <Progress percent={passRate} showInfo={false} size="small" /> : undefined}
					color="#13c2c2"
				/>
			</div>
			<Card
				loading={loading}
				title={
					<Space>
						执行上下文 <QualityStatus status={run?.status} />
					</Space>
				}
			>
				<Descriptions column={{ xs: 1, md: 2, xl: 3 }} size="small">
					<Descriptions.Item label="运行编号">{runId}</Descriptions.Item>
					<Descriptions.Item label="规则编号">{displayName(run?.ruleId)}</Descriptions.Item>
					<Descriptions.Item label="数据资产">{displayName(datasetName)}</Descriptions.Item>
					<Descriptions.Item label="触发方式">{displayName(run?.triggerType)}</Descriptions.Item>
					<Descriptions.Item label="开始时间">{formatTime(run?.startedAt)}</Descriptions.Item>
					<Descriptions.Item label="完成时间">{formatTime(run?.finishedAt)}</Descriptions.Item>
					<Descriptions.Item label="耗时">{run?.durationMs == null ? "-" : `${run.durationMs} 毫秒`}</Descriptions.Item>
					<Descriptions.Item label="错误分类">{displayName(run?.errorCategory)}</Descriptions.Item>
					<Descriptions.Item label="告警状态">
						<QualityAlertStatus
							alertStatus={run?.alertStatus}
							alertOwnerLogin={run?.alertOwnerLogin}
							alertRecoveredAt={run?.alertRecoveredAt}
						/>
					</Descriptions.Item>
					<Descriptions.Item label="告警负责人">{displayName(run?.alertOwnerLogin)}</Descriptions.Item>
				</Descriptions>
			</Card>
			{run?.executedSql ? (
				<Card title="执行 SQL">
					<pre className="dq-code-block">{run.executedSql}</pre>
				</Card>
			) : null}
			{run && (
				<RunIssueDisposition
					runId={runId}
					datasetId={run.datasetId}
					ruleId={run.ruleId}
					bindingId={run.bindingId}
					runStatus={run.status}
					defaultAssignee={run.alertOwnerLogin}
					onIssueLoaded={setFallbackIssue}
					onRetestTriggered={(workflowId) =>
						navigate(
							workflowId
								? `${qualityPath("run-records")}?workflowId=${encodeURIComponent(workflowId)}`
								: qualityPath("run-records"),
						)
					}
				/>
			)}
			<Card
				title={
					<Space>
						数据修复与清洗
						{run?.cleansingApplied ? <Tag color="success">已执行清洗</Tag> : null}
					</Space>
				}
			>
				<Alert
					showIcon
					type="info"
					message="受控数据清洗已开放（需先只读预览并确认校验和）；自由 SQL 修复暂未开放"
				/>
				<Space wrap style={{ marginTop: 16 }}>
					<Button disabled>执行 SQL 修复（暂未开放）</Button>
					<Button
						type="primary"
						disabled={!canManage || !run}
						onClick={() => setCleansingOpen(true)}
					>
						执行数据清洗
					</Button>
				</Space>
			</Card>
			<QualityCleansingModal
				open={cleansingOpen}
				runId={runId}
				canManage={canManage}
				datasetName={datasetName ? String(datasetName) : undefined}
				suggestedColumns={suggestedColumns}
				ruleDefinition={runRule?.latestVersion?.definition ?? runRule?.definition}
				onClose={() => setCleansingOpen(false)}
				onExecuted={() => void load()}
			/>
			<Card
				title={
					hasStatistics && failed > failingTotal
						? `失败样本（已采样 ${failingTotal.toLocaleString()} 条，总违规 ${failed.toLocaleString()} 行）`
						: `失败样本（${failingTotal.toLocaleString()}）`
				}
			>
				<CompactTable
					rowKey={(row, index) => String(row.id || row.rowId || index)}
					loading={failingLoading}
					columns={sampleColumns}
					dataSource={failingRows}
					pagination={{
						current: failingPage,
						pageSize: failingPageSize,
						total: failingTotal,
						showSizeChanger: true,
						pageSizeOptions: [10, 20, 50, 100],
						onChange: (nextPage, nextSize) => {
							void loadFailingPage(runId, nextPage, nextSize || failingPageSize, run);
						},
					}}
				/>
			</Card>
		</div>
	);
}

export function NoiseManagementPage() {
	return (
		<div className="dq-page">
			<QualityPageHeading title="去噪管理" />
			<UnavailableCapability capability="noise-management" title="去噪管理暂未开放" />
		</div>
	);
}
