import { Alert, Button, Pagination, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import { cancelModelRun, recoverModelRun } from "@/api/modelRunPlanApi";
import {
	enablePlanExecution,
	getPlanExecutionWorkspace,
	type PlanExecutionBinding,
	type PlanOperationalRun,
	type PlanOperationalRunResult,
	pausePlanExecution,
	repairPlanExecutionBinding,
} from "@/api/modelSpecApi";
import { listWarehousePlans, type WarehousePlanHeader } from "@/api/warehousePlanApi";
import { CompactTable } from "@/components/table";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { ModelRunPlanDialog } from "./ModelRunPlanDialog";
import { formatRunDuration, instanceStatusColor, instanceStatusLabel } from "./opsRunPresentation";
import { formatSchedulePlanLabel, PlanExecutionPublicationPicker } from "./PlanExecutionPublicationPicker";
import { PlanExecutionScopeDetails } from "./PlanExecutionScopeDetails";

type ScheduleRow = { plan: WarehousePlanHeader; binding: PlanExecutionBinding };

const PAGE_SIZE = 10;
const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };
const STATE_LABELS: Record<PlanExecutionBinding["state"], { label: string; color: string }> = {
	ONLINE: { label: "已启用", color: "green" },
	DEPLOYING: { label: "部署中", color: "blue" },
	DISABLED: { label: "已部署，未启用", color: "default" },
	DEGRADED: { label: "异常", color: "red" },
	UNKNOWN: { label: "待核验", color: "orange" },
};

function scheduleTaskLabel(row: ScheduleRow, departmentNames: ReadonlyMap<string, string> | null | undefined) {
	return (
		formatSchedulePlanLabel(row.plan, departmentNames) +
		" · 任务 r" +
		row.binding.jobRevision +
		" · 编号尾号 " +
		row.binding.id.slice(-8)
	);
}

const WAITING_RUN_STATES = new Set(["PENDING", "CLAIMED", "QUEUED", "SUBMITTED", "SCHEDULED"]);
const ACTIVE_RUN_STATES = new Set([...WAITING_RUN_STATES, "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"]);

function scheduleRun({ latestOperationalRun: run, latestDagRun: dag }: PlanExecutionBinding): PlanOperationalRun {
	const status = run?.status?.toUpperCase();
	const dagStatus = dag?.state?.toUpperCase();
	const sameDagRun = run?.airflowRunId && run.airflowRunId === dag?.dagRunId ? dag : undefined;
	const lastRunTime = run?.finishedAt ?? run?.startedAt ?? run?.createdAt;
	// A scheduled run can start in Airflow before the platform records its dispatch.
	const newerDagRunning =
		!sameDagRun &&
		status &&
		!ACTIVE_RUN_STATES.has(status) &&
		dagStatus === "RUNNING" &&
		dag?.startedAt &&
		lastRunTime &&
		Date.parse(dag.startedAt) > Date.parse(lastRunTime);
	if (!status || newerDagRunning) {
		return { status: dagStatus, startedAt: dag?.startedAt, finishedAt: dag?.finishedAt, airflowRunId: dag?.dagRunId };
	}

	return {
		...run,
		status: WAITING_RUN_STATES.has(status) && sameDagRun && dagStatus === "RUNNING" ? "RUNNING" : status,
		startedAt: run.startedAt ?? sameDagRun?.startedAt,
		finishedAt: run.finishedAt ?? sameDagRun?.finishedAt,
	};
}

const formatTime = (value?: string | null) => {
	if (!value) return "—";
	const parsed = new Date(value);
	return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString("zh-CN", { hour12: false });
};

export function PlanExecutionSchedulePanel({
	focusPlanId,
	onViewRun,
}: {
	focusPlanId?: string;
	onViewRun?: (runId: string, dagId?: string) => void;
}) {
	const [page, setPage] = useState(1);
	const [total, setTotal] = useState(0);
	const [visiblePlans, setVisiblePlans] = useState<WarehousePlanHeader[]>([]);
	const [departmentNames, setDepartmentNames] = useState<Map<string, string> | null>();
	const [departmentRefreshKey, setDepartmentRefreshKey] = useState(0);
	const sequence = useRef(0);
	const previousFocus = useRef(focusPlanId);
	const [rows, setRows] = useState<ScheduleRow[]>([]);
	const [loading, setLoading] = useState(false);
	const [failure, setFailure] = useState("");
	const [partial, setPartial] = useState(0);
	const [busyBinding, setBusyBinding] = useState("");
	const [notice, setNotice] = useState("");
	const [submittedRun, setSubmittedRun] = useState<PlanOperationalRunResult | null>(null);
	const [expandedScopeId, setExpandedScopeId] = useState<string | null>(null);
	const [runScope, setRunScope] = useState<ScheduleRow | null>(null);
	const recoveryKeys = useRef<Record<string, string>>({});

	// biome-ignore lint/correctness/useExhaustiveDependencies: the refresh button explicitly reloads the department directory.
	useEffect(() => {
		let current = true;
		void getModelingAuthorization().then(
			({ departments }) => {
				if (current) setDepartmentNames(new Map(departments.map(({ code, name }) => [code, name])));
			},
			() => {
				if (current) setDepartmentNames(null);
			},
		);
		return () => {
			current = false;
		};
	}, [departmentRefreshKey]);

	const load = useCallback(async () => {
		const current = ++sequence.current;
		setLoading(true);
		setFailure("");
		try {
			const plans = await listWarehousePlans();
			const ordered = focusPlanId
				? [...plans.filter((plan) => plan.id === focusPlanId), ...plans.filter((plan) => plan.id !== focusPlanId)]
				: plans;
			const visible = ordered.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);
			const next: ScheduleRow[] = [];
			let unreadable = 0;
			for (let offset = 0; offset < visible.length; offset += 3) {
				const batch = await Promise.all(
					visible.slice(offset, offset + 3).map(async (plan) => {
						try {
							const workspace = await getPlanExecutionWorkspace(plan.id);
							return workspace.bindings.map((binding) => ({ plan, binding }));
						} catch {
							return null;
						}
					}),
				);
				if (current !== sequence.current) return;
				for (const result of batch) {
					if (result) next.push(...result);
					else unreadable++;
				}
			}
			if (current !== sequence.current) return;
			setTotal(plans.length);
			setVisiblePlans(visible);
			setRows(next);
			setPartial(unreadable);
		} catch (error) {
			if (current !== sequence.current) return;
			setFailure(normalizeModelingRequestFailure(error, "调度计划读取失败。").message);
		} finally {
			if (current === sequence.current) setLoading(false);
		}
	}, [focusPlanId, page]);

	useEffect(() => {
		if (previousFocus.current === focusPlanId) return;
		previousFocus.current = focusPlanId;
		setPage(1);
	}, [focusPlanId]);
	useEffect(() => {
		void load();
		return () => {
			sequence.current++;
		};
	}, [load]);

	const cancelRun = useCallback(
		async (row: ScheduleRow) => {
			const group = row.binding.latestOperationalRun.pipelineRunGroupId;
			if (!group) return;
			setBusyBinding(row.binding.id);
			setNotice("");
			try {
				await cancelModelRun(row.plan.id, row.binding.id, group);
			} catch (error) {
				setNotice(normalizeModelingRequestFailure(error, "停止请求提交失败").message);
				return;
			} finally {
				setBusyBinding("");
			}
			setNotice("已提交停止请求，实例状态将在执行器确认后更新。");
			await load();
		},
		[load],
	);

	const recoverRun = useCallback(
		async (row: ScheduleRow) => {
			const group = row.binding.latestOperationalRun.pipelineRunGroupId;
			if (!group) return;
			setBusyBinding(row.binding.id);
			setNotice("");
			try {
				const key = recoveryKeys.current[group] || crypto.randomUUID();
				recoveryKeys.current[group] = key;
				await recoverModelRun(row.plan.id, row.binding.id, group, key);
				delete recoveryKeys.current[group];
			} catch (error) {
				setNotice(normalizeModelingRequestFailure(error, "恢复确认请求提交失败").message);
				return;
			} finally {
				setBusyBinding("");
			}
			setNotice("已提交恢复确认请求，将核对进程和已提交结果，不重新执行数据加工。");
			await load();
		},
		[load],
	);

	const repair = useCallback(
		async (row: ScheduleRow) => {
			setSubmittedRun(null);
			setBusyBinding(row.binding.id);
			setNotice("");
			try {
				await repairPlanExecutionBinding(row.plan.id, row.binding.id, row.binding.version);
				setNotice(`「${row.plan.name}」已提交部署修复。`);
				await load();
			} catch (error) {
				setNotice(normalizeModelingRequestFailure(error, "运行计划部署修复未能启动。").message);
			} finally {
				setBusyBinding("");
			}
		},
		[load],
	);

	const enable = useCallback(
		async (row: ScheduleRow) => {
			setSubmittedRun(null);
			setBusyBinding(row.binding.id);
			try {
				await enablePlanExecution(row.plan.id, row.binding.id, row.binding.version);
				setNotice("运行计划已启用。");
				await load();
			} catch (error) {
				setNotice(normalizeModelingRequestFailure(error, "启用失败。").message);
			} finally {
				setBusyBinding("");
			}
		},
		[load],
	);

	const pause = useCallback(
		async (row: ScheduleRow) => {
			setBusyBinding(row.binding.id);
			setNotice("");
			try {
				await pausePlanExecution(row.plan.id, row.binding.id, row.binding.version);
			} catch (error) {
				setNotice(normalizeModelingRequestFailure(error, "暂停失败。").message);
				return;
			} finally {
				setBusyBinding("");
			}
			setNotice("已暂停后续触发，正在运行的实例继续执行。");
			await load();
		},
		[load],
	);

	const columns = useMemo<ColumnsType<ScheduleRow>>(
		() => [
			{
				title: "建模规划",
				key: "plan",
				width: 184,
				render: (_, row) => {
					const name = formatSchedulePlanLabel(row.plan, departmentNames);
					return (
						<Space direction="vertical" size={0}>
							<strong style={{ whiteSpace: "normal" }}>{name}</strong>
							<Typography.Text type="secondary" title={row.binding.id} style={{ fontSize: 12 }}>
								编号尾号 {row.binding.id.slice(-8)}
							</Typography.Text>
						</Space>
					);
				},
			},
			{
				title: "任务版本与模型",
				key: "jobRevision",
				width: 160,
				render: (_, { binding }) => {
					const expanded = expandedScopeId === binding.id;
					return (
						<Space direction="vertical" size={0}>
							<span>任务 r{binding.jobRevision}</span>
							{binding.defaultBinding ? <Tag color="blue">默认加工任务</Tag> : null}
							<Button
								type="link"
								size="small"
								style={{ paddingInline: 0 }}
								aria-expanded={expanded}
								aria-controls={expanded ? `task-scope-${binding.id}` : undefined}
								onClick={() => setExpandedScopeId(expanded ? null : binding.id)}
							>
								{expanded ? "收起模型范围" : "查看模型范围"}（{binding.modelCount}）
							</Button>
						</Space>
					);
				},
			},
			{
				title: "环境与调度",
				key: "environment",
				width: 112,
				render: (_, { binding }) => (
					<Space direction="vertical" size={0}>
						<span>{ENVIRONMENT_LABELS[binding.environment] || binding.environment}</span>
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							{binding.scheduleMode === "CRON_ENABLED"
								? binding.effectiveSchedule || binding.desiredSchedule || "定时"
								: "仅手动运行"}
						</Typography.Text>
					</Space>
				),
			},
			{
				title: "任务时间",
				key: "task-time",
				width: 188,
				render: (_, { binding }) => (
					<Space direction="vertical" size={0}>
						<Typography.Text style={{ fontSize: 12 }}>
							创建{" "}
							{binding.createdAt ? (
								<time dateTime={binding.createdAt}>{formatTime(binding.createdAt)}</time>
							) : (
								"暂无记录"
							)}
						</Typography.Text>
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							最近部署{" "}
							{binding.lastDeploymentAt ? (
								<time dateTime={binding.lastDeploymentAt}>{formatTime(binding.lastDeploymentAt)}</time>
							) : (
								"暂无记录"
							)}
						</Typography.Text>
					</Space>
				),
			},
			{
				title: "任务状态",
				key: "state",
				width: 168,
				render: (_, row) => {
					const state = STATE_LABELS[row.binding.state];
					return (
						<Space direction="vertical" size={0}>
							<Tag color={state.color}>{state.label}</Tag>
							{row.binding.primaryBlocker ? (
								<Typography.Text type="danger" style={{ fontSize: 12, whiteSpace: "normal" }}>
									{row.binding.primaryBlocker.code === "MODEL_RUN_POLICY_STALE"
										? "当前任务版本需要重新确认定时运行配置，请在「重新计算」中保存增量配置。"
										: row.binding.primaryBlocker.message}
								</Typography.Text>
							) : null}
						</Space>
					);
				},
			},
			{
				title: "最近运行",
				key: "latest-run",
				width: 200,
				render: (_, row) => {
					const run = scheduleRun(row.binding);
					if (!run.status) return <Typography.Text type="secondary">暂无运行记录</Typography.Text>;
					// A model can finish before the other models in the run have finished.
					const finishedAt = ACTIVE_RUN_STATES.has(run.status) ? null : run.finishedAt;
					const statusLabel =
						run.status === "SUBMITTED"
							? "已提交"
							: run.status === "CLAIMED"
								? "正在准备"
								: instanceStatusLabel(run.status);
					return (
						<Space direction="vertical" size={0}>
							<Tag color={instanceStatusColor(run.status)}>{statusLabel}</Tag>
							{run.startedAt || run.createdAt ? (
								<Typography.Text type="secondary" style={{ fontSize: 12 }}>
									{run.startedAt ? "开始" : "发起"}{" "}
									<time dateTime={run.startedAt || run.createdAt || undefined}>
										{formatTime(run.startedAt || run.createdAt)}
									</time>
								</Typography.Text>
							) : run.status === "RUNNING" ? (
								<Typography.Text type="secondary" style={{ fontSize: 12 }}>
									开始时间待同步
								</Typography.Text>
							) : null}
							{finishedAt ? (
								<Typography.Text type="secondary" style={{ fontSize: 12 }}>
									结束 <time dateTime={finishedAt}>{formatTime(finishedAt)}</time>
								</Typography.Text>
							) : null}
							{finishedAt && run.startedAt ? (
								<Typography.Text type="secondary" style={{ fontSize: 12 }}>
									耗时 {formatRunDuration(Date.parse(finishedAt) - Date.parse(run.startedAt))}
								</Typography.Text>
							) : null}
							{run.errorCode ? (
								<Typography.Text
									type="secondary"
									ellipsis={{ tooltip: run.errorCode }}
									style={{ fontSize: 12, maxWidth: 194 }}
								>
									{run.errorCode}
								</Typography.Text>
							) : null}
							{run.errorCode === "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE" ? (
								<Typography.Text type="danger" style={{ fontSize: 12, whiteSpace: "normal" }}>
									全量重算已停止，所选接入批次未覆盖来源表中的全部记录。
								</Typography.Text>
							) : null}
						</Space>
					);
				},
			},
			{
				title: "操作",
				key: "actions",
				width: 340,
				onCell: () => ({ style: { maxWidth: "none" } }),
				render: (_, row) => {
					const { airflowRunId, status } = scheduleRun(row.binding);
					return (
						<Space size={6} style={{ whiteSpace: "nowrap" }}>
							{airflowRunId && onViewRun ? (
								<Button size="small" onClick={() => onViewRun(airflowRunId, row.binding.airflowDagId || undefined)}>
									查看实例
								</Button>
							) : null}
							{row.binding.allowedActions.includes("PAUSE") ? (
								<Button size="small" disabled={!!busyBinding} onClick={() => void pause(row)}>
									暂停后续触发
								</Button>
							) : null}
							{row.binding.allowedActions.includes("ENABLE") ? (
								<Button size="small" disabled={Boolean(busyBinding)} onClick={() => void enable(row)}>
									启用运行
								</Button>
							) : null}
							{row.binding.allowedActions.includes("RUN_NOW") ? (
								<Button
									disabled={Boolean(busyBinding) || status === "RUNNING"}
									loading={busyBinding === row.binding.id}
									onClick={() => setRunScope(row)}
									size="small"
									type="primary"
								>
									重新计算
								</Button>
							) : null}
							{row.binding.allowedActions.includes("REPAIR_DEPLOYMENT") ? (
								<Button
									disabled={Boolean(busyBinding)}
									loading={busyBinding === row.binding.id}
									onClick={() => void repair(row)}
									size="small"
								>
									修复部署
								</Button>
							) : null}
							{row.binding.allowedActions.includes("STOP_RUN") &&
							row.binding.latestOperationalRun.pipelineRunGroupId ? (
								<Button size="small" danger disabled={Boolean(busyBinding)} onClick={() => void cancelRun(row)}>
									停止本次运行
								</Button>
							) : null}
							{row.binding.allowedActions.includes("RECOVER_RUN") ? (
								<Button size="small" disabled={Boolean(busyBinding)} onClick={() => void recoverRun(row)}>
									重新确认停止
								</Button>
							) : null}
						</Space>
					);
				},
			},
		],
		[busyBinding, departmentNames, expandedScopeId, repair, enable, pause, onViewRun, cancelRun, recoverRun],
	);

	return (
		<section aria-label="调度计划">
			{failure ? (
				<Alert
					showIcon
					type="error"
					message={failure}
					action={<Button onClick={() => void load()}>重新读取</Button>}
					style={{ marginBottom: 12 }}
				/>
			) : null}
			{partial ? (
				<Alert
					showIcon
					type="warning"
					message={`有 ${partial} 个建模规划的调度状态读取失败，其余已显示。`}
					style={{ marginBottom: 12 }}
				/>
			) : null}
			{notice ? (
				<Alert
					showIcon
					type="info"
					message={notice}
					action={
						submittedRun?.airflowRunId && onViewRun ? (
							<Button onClick={() => onViewRun(submittedRun.airflowRunId, submittedRun.airflowDagId)}>
								查看本次实例
							</Button>
						) : undefined
					}
					closable
					onClose={() => setNotice("")}
					style={{ marginBottom: 12 }}
				/>
			) : null}
			<PlanExecutionPublicationPicker
				plans={visiblePlans}
				departmentNames={departmentNames}
				onDeployed={load}
				onRefresh={() => {
					setDepartmentRefreshKey((key) => key + 1);
					void load();
				}}
				refreshKey={rows}
			/>
			<Pagination
				current={page}
				pageSize={PAGE_SIZE}
				total={total}
				onChange={setPage}
				showSizeChanger={false}
				showLessItems
				responsive
				style={{ flexWrap: "wrap", rowGap: 8 }}
				showTotal={(count) => `共 ${count} 个规划`}
			/>
			<CompactTable<ScheduleRow>
				pagination={false}
				scroll={{ x: 1352 }}
				expandable={{
					showExpandColumn: false,
					expandedRowKeys: expandedScopeId ? [expandedScopeId] : [],
					expandedRowRender: (row, _, __, expanded) =>
						expanded ? (
							<PlanExecutionScopeDetails
								key={`${row.binding.id}:${row.binding.version}`}
								planId={row.plan.id}
								taskLabel={scheduleTaskLabel(row, departmentNames)}
								bindingId={row.binding.id}
							/>
						) : null,
				}}
				columns={columns}
				dataSource={rows}
				loading={loading}
				rowKey={(row) => row.binding.id}
				rowClassName={(row) => (focusPlanId && row.plan.id === focusPlanId ? "ops-schedule-focus" : "")}
				locale={{ emptyText: "暂无已部署的加工任务" }}
			/>
			{runScope ? (
				<ModelRunPlanDialog
					key={runScope.binding.id}
					planId={runScope.plan.id}
					planName={scheduleTaskLabel(runScope, departmentNames)}
					bindingId={runScope.binding.id}
					initialMode="INITIALIZE"
					onPolicySaved={() => {
						setRunScope(null);
						setNotice("定时运行配置已保存，将读取所选接入任务最新已提交批次，并沿用已确认的日期范围和预算。");
						void load();
					}}
					onClose={() => setRunScope(null)}
					onSubmitted={(run) => {
						setRunScope(null);
						setSubmittedRun(run);
						setNotice("运行已提交，可在任务实例查看进度和结果。");
						void load();
					}}
				/>
			) : null}
		</section>
	);
}
