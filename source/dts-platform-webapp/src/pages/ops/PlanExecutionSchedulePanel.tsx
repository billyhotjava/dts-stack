import { Alert, Button, Pagination, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { cancelModelRun, recoverModelRun } from "@/api/modelRunPlanApi";
import {
	enablePlanExecution,
	getPlanExecutionWorkspace,
	type PlanExecutionBinding,
	type PlanOperationalRunResult,
	pausePlanExecution,
	repairPlanExecutionBinding,
} from "@/api/modelSpecApi";
import { listWarehousePlans, type WarehousePlanHeader } from "@/api/warehousePlanApi";
import { CompactTable } from "@/components/table";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { ModelRunPlanDialog } from "./ModelRunPlanDialog";
import { instanceStatusColor, instanceStatusLabel } from "./opsRunPresentation";
import { PlanExecutionPublicationPicker } from "./PlanExecutionPublicationPicker";
import { PlanExecutionScopeDialog } from "./PlanExecutionScopeDialog";

type ScheduleRow = { plan: WarehousePlanHeader; binding: PlanExecutionBinding };

const PAGE_SIZE = 10;
const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };
const STATE_LABELS: Record<PlanExecutionBinding["state"], { label: string; color: string }> = {
	ONLINE: { label: "运行正常", color: "green" },
	DEPLOYING: { label: "部署中", color: "blue" },
	DISABLED: { label: "已部署，未启用", color: "default" },
	DEGRADED: { label: "异常", color: "red" },
	UNKNOWN: { label: "待核验", color: "orange" },
};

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
	const sequence = useRef(0);
	const previousFocus = useRef(focusPlanId);
	const [rows, setRows] = useState<ScheduleRow[]>([]);
	const [loading, setLoading] = useState(false);
	const [failure, setFailure] = useState("");
	const [partial, setPartial] = useState(0);
	const [busyBinding, setBusyBinding] = useState("");
	const [notice, setNotice] = useState("");
	const [submittedRun, setSubmittedRun] = useState<PlanOperationalRunResult | null>(null);
	const [fixedScope, setFixedScope] = useState<ScheduleRow | null>(null);
	const [runScope, setRunScope] = useState<ScheduleRow | null>(null);
	const recoveryKeys = useRef<Record<string, string>>({});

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
				render: (_, row) => (
					<Space direction="vertical" size={0}>
						<strong>{row.plan.name}</strong>
						<Typography.Text type="secondary" style={{ fontSize: 12 }}>
							{row.binding.airflowDagId || "DAG 待生成"}
						</Typography.Text>
					</Space>
				),
			},
			{
				title: "任务版本与范围",
				key: "jobRevision",
				render: (_, row) => (
					<span>
						任务 r{row.binding.jobRevision} · {row.binding.modelCount} 个模型
					</span>
				),
			},
			{
				title: "环境",
				key: "environment",
				render: (_, row) => ENVIRONMENT_LABELS[row.binding.environment] || row.binding.environment,
			},
			{
				title: "调度",
				key: "schedule",
				render: (_, row) =>
					row.binding.scheduleMode === "CRON_ENABLED"
						? row.binding.effectiveSchedule || row.binding.desiredSchedule || "定时"
						: "仅手动运行",
			},
			{
				title: "状态",
				key: "state",
				render: (_, row) => {
					const state = STATE_LABELS[row.binding.state];
					return (
						<Space direction="vertical" size={0}>
							<Tag color={state.color}>{state.label}</Tag>
							{row.binding.primaryBlocker ? (
								<Typography.Text type="danger" style={{ fontSize: 12 }}>
									{row.binding.primaryBlocker.message}
								</Typography.Text>
							) : null}
						</Space>
					);
				},
			},
			{
				title: "最近运行",
				key: "latest-run",
				render: (_, row) => {
					const run = row.binding.latestOperationalRun;
					if (!run?.status) return "—";
					return (
						<Space direction="vertical" size={0}>
							<Tag color={instanceStatusColor(run.status)}>{instanceStatusLabel(run.status)}</Tag>
							<Typography.Text type="secondary" style={{ fontSize: 12 }}>
								{formatTime(run.finishedAt || run.startedAt || run.createdAt)}
								{run.errorCode ? ` · ${run.errorCode}` : ""}
							</Typography.Text>
							{run.errorCode === "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE" ? (
								<Typography.Text type="danger" style={{ fontSize: 12 }}>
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
				render: (_, row) => (
					<Space wrap>
						<Button size="small" onClick={() => setFixedScope(row)}>
							查看固定版本
						</Button>
						{row.binding.latestOperationalRun.airflowRunId && onViewRun ? (
							<Button
								size="small"
								onClick={() =>
									onViewRun(
										row.binding.latestOperationalRun.airflowRunId as string,
										row.binding.airflowDagId || undefined,
									)
								}
							>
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
								disabled={Boolean(busyBinding)}
								loading={busyBinding === row.binding.id}
								onClick={() => setRunScope(row)}
								size="small"
							>
								配置并运行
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
						{row.binding.allowedActions.includes("STOP_RUN") && row.binding.latestOperationalRun.pipelineRunGroupId ? (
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
				),
			},
		],
		[busyBinding, repair, enable, pause, onViewRun, cancelRun, recoverRun],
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
			<PlanExecutionPublicationPicker plans={visiblePlans} onDeployed={load} refreshKey={rows} />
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
				scroll={{ x: 900 }}
				columns={columns}
				dataSource={rows}
				loading={loading}
				rowKey={(row) => row.binding.id}
				rowClassName={(row) => (focusPlanId && row.plan.id === focusPlanId ? "ops-schedule-focus" : "")}
				locale={{ emptyText: "暂无已部署的加工任务" }}
			/>
			{fixedScope ? (
				<PlanExecutionScopeDialog
					planId={fixedScope.plan.id}
					planName={fixedScope.plan.name}
					bindingId={fixedScope.binding.id}
					onClose={() => setFixedScope(null)}
				/>
			) : null}
			{runScope ? (
				<ModelRunPlanDialog
					key={runScope.binding.id}
					planId={runScope.plan.id}
					planName={runScope.plan.name}
					bindingId={runScope.binding.id}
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
