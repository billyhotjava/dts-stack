import { Alert, Checkbox, Modal, Space } from "antd";
import { useEffect, useState } from "react";
import { Link } from "react-router";
import type { ReleaseProgress } from "@/api/modelReleaseProgressApi";
import {
	getModelRecomputePreview,
	type ModelRecomputePreview,
	type ModelRecomputePreviewRow,
	type ModelRunSelection,
} from "@/api/modelRunPlanApi";
import {
	getPlanExecutionWorkspace,
	type PlanExecutionBinding,
	type PlanExecutionDeployment,
	type PlanOperationalRunResult,
} from "@/api/modelSpecApi";
import { CompactTable, type CompactColumns } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelRunPlanDialog } from "@/pages/ops/ModelRunPlanDialog";
import { modelRunSubmissionFeedback } from "@/pages/ops/modelRunSubmissionFeedback";
import { formatDateTime } from "@/utils/format";
import { ModelTaskSyncAction } from "./ModelTaskSyncAction";
import { Button, RequestState, Status } from "./PrototypePrimitives";
import { SuggestedIngestionActionButton } from "./SuggestedIngestionActionButton";
import { type ModelingRequestFailure, normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };
const BUILD_PREVIEW_Z_INDEX = 1101; // The structure-build dialog backdrop uses 1100.
type PreviewRow = Omit<ModelRecomputePreviewRow, "status"> & { status: ModelRecomputePreviewRow["status"] | "VIEW" };
const RESULT_LABELS = {
	VIEW: { label: "视图", tone: "neutral" },
	RECOMPUTE_NEEDED: { label: "需要重算", tone: "warning" },
	INPUTS_MATCH: { label: "与上次成功运行输入一致", tone: "success" },
	NEEDS_EVIDENCE: { label: "待核对运行记录", tone: "neutral" },
	DEPLOYMENT_REQUIRED: { label: "需核对部署", tone: "warning" },
} satisfies Record<PreviewRow["status"] | "DEPLOYMENT_REQUIRED", { label: string; tone: string }>;

type RecomputeRunChoice = { selection: ModelRunSelection; unavailableModelIds: string[] };

const taskSyncedNotice = (result: PlanExecutionDeployment) =>
	`已加入默认加工任务 r${result.jobRevision}，正在部署。部署完成后刷新即可配置运行。`;

const COLUMNS: CompactColumns<PreviewRow> = [
	{ title: "模型", dataIndex: "name", width: 180 },
	{
		title: "重算判断",
		dataIndex: "status",
		width: 195,
		filters: Object.entries(RESULT_LABELS).map(([value, { label }]) => ({ text: label, value })),
		onFilter: (value, row) => (row.readyForRun === false ? "DEPLOYMENT_REQUIRED" : row.status) === value,
		render: (status: PreviewRow["status"], row) => {
			const { label, tone } = RESULT_LABELS[row.readyForRun === false ? "DEPLOYMENT_REQUIRED" : status];
			return <Status tone={tone}>{label}</Status>;
		},
	},
	{ title: "判断依据", dataIndex: "reason" },
	{
		title: "上次成功运行",
		dataIndex: "lastSucceededAt",
		width: 170,
		render: (value: string | null) => (value ? formatDateTime(value) : "—"),
	},
];

function TaskRecomputePreview({
	planId,
	bindingId,
	models,
	runBlocker,
	zIndex,
	onConfigureRun,
	onTaskSynced,
}: {
	planId: string;
	bindingId: string;
	models: ModelSpecView[];
	runBlocker: string;
	zIndex?: number;
	onConfigureRun: (choice: RecomputeRunChoice) => void;
	onTaskSynced: (result: PlanExecutionDeployment) => void;
}) {
	const [preview, setPreview] = useState<ModelRecomputePreview>();
	const [failure, setFailure] = useState<ModelingRequestFailure>();
	const [attempt, setAttempt] = useState(0);
	const [includeDownstream, setIncludeDownstream] = useState(false);
	useEffect(() => {
		let current = true;
		void getModelRecomputePreview(planId, bindingId).then(
			(result) => {
				if (current) setPreview(result);
			},
			(error: unknown) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "重算预览读取失败。"));
			},
		);
		return () => {
			current = false;
		};
	}, [planId, bindingId, attempt]);
	if (failure) {
		return (
			<RequestState
				kind={failure.kind === "permission" ? "permission" : "error"}
				title="无法读取重算预览"
				description={failure.message}
				action={
					failure.suggestedIngestionAction ? (
						<SuggestedIngestionActionButton action={failure.suggestedIngestionAction} />
					) : undefined
				}
				onRetry={
					failure.kind === "permission"
						? undefined
						: () => {
								setFailure(undefined);
								setAttempt((value) => value + 1);
							}
				}
			/>
		);
	}
	if (!preview) return <RequestState kind="loading" title="正在读取重算预览" />;
	const rows: PreviewRow[] = [
		...preview.models,
		...(preview.taskViews ?? []).map(view => ({
			...view,
			status: "VIEW" as const,
			readyForRun: !view.requiresDeployment,
			reason: view.requiresDeployment
				? "任务中的视图版本与当前构建不一致，请更新任务部署"
				: "数据库视图展示当前数据，加工任务按本次选定的输入计算",
			lastSucceededAt: null,
		})),
	];
	const inTask = new Set(rows.map(({ modelSpecId }) => modelSpecId));
	const outsideTask = models.filter(({ id }) => !inTask.has(id));
	const selected = new Set(models.map(({ id }) => id));
	const blocked = preview.models.filter(({ readyForRun }) => readyForRun === false);
	const blockedSelection = blocked.filter(({ modelSpecId }) => selected.has(modelSpecId));
	const selectedIds = preview.models
		.filter((row) => selected.has(row.modelSpecId) && row.readyForRun !== false)
		.map(({ modelSpecId }) => modelSpecId);
	const pendingIds = preview.models
		.filter(({ status, readyForRun }) => status === "RECOMPUTE_NEEDED" && readyForRun !== false)
		.map(({ modelSpecId }) => modelSpecId);
	const unrunIds = preview.models
		.filter(
			({ status, lastSucceededAt, readyForRun }) =>
				status === "NEEDS_EVIDENCE" && !lastSucceededAt && readyForRun !== false,
		)
		.map(({ modelSpecId }) => modelSpecId);
	const configureRun = (selectedModelSpecIds: string[]) =>
		onConfigureRun({
			selection: { selectedModelSpecIds, includeDownstream },
			unavailableModelIds: blocked.map(({ modelSpecId }) => modelSpecId),
		});
	return (
		<Space direction="vertical" style={{ width: "100%" }}>
			<p>
				{ENVIRONMENT_LABELS[preview.environment] || preview.environment} · {preview.executionTargetKey}
			</p>
			{preview.taskViews?.length ? (
				<p>
					任务范围共 {inTask.size} 个模型 · 写入表 {preview.models.length} 张 · 视图 {preview.taskViews.length} 个
				</p>
			) : null}
			{outsideTask.length > 0 ? (
				<Alert
					type="warning"
					showIcon
					message={`本次勾选中不在该任务范围的模型（${outsideTask.length}）`}
					description={outsideTask.map(({ name }) => name).join("、")}
					action={
						<ModelTaskSyncAction
							planId={planId}
							models={models}
							environment={preview.environment}
							zIndex={zIndex}
							onSynced={onTaskSynced}
						/>
					}
				/>
			) : null}
			{models.length > 0 && models.every(model => preview.taskViews?.some(view => view.modelSpecId === model.id)) ? (
				<p>所选模型均为视图。要重算使用这些视图的数据，请选择相应的下游写入表。</p>
			) : null}
			{blockedSelection.length > 0 ? (
				<Alert
					type="warning"
					showIcon
					message={`本次勾选中需先更新加工任务版本的模型（${blockedSelection.length}）`}
					description={blockedSelection.map(({ name }) => name).join("、")}
				/>
			) : null}
			<Space wrap>
				<Checkbox
					checked={includeDownstream}
					disabled={Boolean(runBlocker)}
					onChange={(event) => setIncludeDownstream(event.target.checked)}
				>
					一并运行任务内下游模型
				</Checkbox>
				<Button disabled={Boolean(runBlocker) || !selectedIds.length} onClick={() => configureRun(selectedIds)}>
					配置并运行所选模型（{selectedIds.length}）
				</Button>
				<Button disabled={Boolean(runBlocker) || !pendingIds.length} onClick={() => configureRun(pendingIds)}>
					配置运行待重算模型（{pendingIds.length}）
				</Button>
				{unrunIds.length > 0 ? (
					<Button disabled={Boolean(runBlocker)} onClick={() => configureRun(unrunIds)}>
						配置初始化未运行模型（{unrunIds.length}）
					</Button>
				) : null}
			</Space>
			{runBlocker ? <p>{runBlocker}</p> : null}
			<CompactTable
				columns={COLUMNS}
				dataSource={rows}
				rowKey="modelSpecId"
				scroll={{ x: 780 }}
				pagination={rows.length > 10 ? { pageSize: 10, showSizeChanger: false } : false}
				locale={{ emptyText: "该任务没有可预览的模型" }}
			/>
		</Space>
	);
}

function ModelRecomputePreviewDialog({
	planId,
	models,
	environment,
	initialBindingId,
	onClose,
}: {
	planId: string;
	models: ModelSpecView[];
	environment?: string;
	initialBindingId?: string;
	onClose: () => void;
}) {
	const [bindings, setBindings] = useState<PlanExecutionBinding[]>();
	const [syncingCount, setSyncingCount] = useState(0);
	const [bindingId, setBindingId] = useState(initialBindingId ?? "");
	const [failure, setFailure] = useState<ModelingRequestFailure>();
	const [attempt, setAttempt] = useState(0);
	const [runSelection, setRunSelection] = useState<RecomputeRunChoice>();
	const [submitted, setSubmitted] = useState<PlanOperationalRunResult>();
	const [syncNotice, setSyncNotice] = useState("");
	const reloadBindings = () => {
		setBindings(undefined);
		setSyncingCount(0);
		setAttempt((value) => value + 1);
	};
	const taskSynced = (result: PlanExecutionDeployment) => {
		setSyncNotice(taskSyncedNotice(result));
		setBindingId(result.bindingId);
		reloadBindings();
	};
	useEffect(() => {
		let current = true;
		void getPlanExecutionWorkspace(planId).then(
			(workspace) => {
				if (!current) return;
				const inEnvironment = workspace.bindings.filter(
					(binding) => !environment || binding.environment === environment,
				);
				const deployed = inEnvironment
					.filter(
						(binding) =>
							binding.deploymentStatus === "ACTIVE" && binding.desiredDeploymentChecksum === binding.deployedChecksum,
					)
					.sort((left, right) => {
						const defaultOrder = Number(Boolean(right.defaultBinding)) - Number(Boolean(left.defaultBinding));
						if (defaultOrder !== 0) return defaultOrder;
						return Number(Boolean(left.airflowPaused)) - Number(Boolean(right.airflowPaused));
					});
				setBindings(deployed);
				setSyncingCount(inEnvironment.length - deployed.length);
				const defaults = deployed.filter((binding) => binding.defaultBinding);
				setBindingId((current) => {
					if (current) return current;
					if (!environment && deployed.length === 1) return deployed[0].id;
					if (defaults.length === 1) return defaults[0].id;
					return "";
				});
			},
			(error: unknown) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "加工任务读取失败。"));
			},
		);
		return () => {
			current = false;
		};
	}, [planId, environment, attempt]);
	const schedule = `/ops/instances?${new URLSearchParams({ tab: "schedule", planId })}`;
	const binding = bindings?.find((item) => item.id === bindingId);
	const zIndex = environment ? BUILD_PREVIEW_Z_INDEX : undefined;
	const runFeedback = submitted ? modelRunSubmissionFeedback(submitted) : undefined;
	if (runSelection && binding) {
		return (
			<ModelRunPlanDialog
				planId={planId}
				planName={`${ENVIRONMENT_LABELS[binding.environment] || binding.environment} · 加工任务 r${binding.jobRevision}`}
				bindingId={binding.id}
				zIndex={zIndex}
				initialMode="INITIALIZE"
				{...runSelection}
				onClose={() => setRunSelection(undefined)}
				onSubmitted={(result) => {
					setRunSelection(undefined);
					setSubmitted(result);
				}}
			/>
		);
	}
	const runBlocker =
		submitted?.bindingId === bindingId
			? runFeedback?.message || ""
			: binding?.allowedActions?.includes("RUN_NOW")
				? ""
				: binding?.primaryBlocker?.message || "当前加工任务暂不可运行，请前往调度计划查看状态。";
	return (
		<Modal
			open
			onCancel={onClose}
			title="重算预览"
			width={920}
			zIndex={zIndex}
			footer={<Link to={schedule}>前往调度计划</Link>}
		>
			<p>预览按已部署的加工任务核对。</p>
			{syncNotice ? <Alert type="success" showIcon message={syncNotice} /> : null}
			{environment ? (
				<p>构建环境 {ENVIRONMENT_LABELS[environment] || environment}，请选择该环境下的加工任务。</p>
			) : null}
			{submitted && runFeedback ? (
				<Alert
					type={runFeedback.type}
					showIcon
					message={runFeedback.message}
					action={
						submitted.airflowRunId ? (
							<Link
								to={`/ops/instances?${new URLSearchParams({ planId, runId: submitted.airflowRunId, dagId: submitted.airflowDagId })}`}
							>
								查看本次实例
							</Link>
						) : null
					}
				/>
			) : null}
			{failure ? (
				<RequestState
					kind={failure.kind === "permission" ? "permission" : "error"}
					title="无法读取加工任务"
					description={failure.message}
					onRetry={
						failure.kind === "permission"
							? undefined
							: () => {
									setFailure(undefined);
									setAttempt((value) => value + 1);
								}
					}
				/>
			) : !bindings ? (
				<RequestState kind="loading" title="正在读取加工任务" />
			) : bindings.length === 0 ? (
				syncingCount > 0 ? (
					<RequestState
						kind="empty"
						title="当前有加工任务正在部署更新"
						description="同步默认加工任务后需等待调度器完成部署，请稍后刷新重试。"
						onRetry={reloadBindings}
					/>
				) : (
					<Space direction="vertical" style={{ width: "100%" }}>
						<RequestState
							kind="empty"
							title={environment ? "该环境暂无已部署的加工任务" : "当前空间暂无已部署的加工任务"}
							description="所选模型还没加入加工任务。加入后等待部署完成，再回到这里配置运行。"
						/>
						<Space wrap>
							<ModelTaskSyncAction
								planId={planId}
								models={models}
								environment={environment}
								zIndex={zIndex}
								onSynced={taskSynced}
							/>
						</Space>
					</Space>
				)
			) : (
				<Space direction="vertical" style={{ width: "100%" }}>
					{syncingCount > 0 ? (
						<Alert
							type="info"
							showIcon
							message={`另有 ${syncingCount} 个加工任务正在部署更新，完成后可刷新预览。`}
							action={<Button onClick={reloadBindings}>刷新</Button>}
						/>
					) : null}
					<label style={{ display: "grid", gap: 6 }}>
						加工任务
						<select value={bindingId} onChange={(event) => setBindingId(event.target.value)} style={{ width: "100%" }}>
							{environment || bindings.length > 1 ? <option value="">请选择加工任务</option> : null}
							{bindings.map((binding) => (
								<option key={binding.id} value={binding.id}>
									{ENVIRONMENT_LABELS[binding.environment] || binding.environment}
									{binding.defaultBinding ? " · 默认加工任务" : ""} · 任务 r{binding.jobRevision} ·{" "}
									{binding.modelCount} 个模型 · 编号尾号 {binding.id.slice(-8)}
									{binding.airflowPaused ? "（已暂停）" : ""}
								</option>
							))}
						</select>
					</label>
					{binding ? (
						<TaskRecomputePreview
							key={bindingId}
							planId={planId}
							bindingId={bindingId}
							models={models}
							runBlocker={runBlocker}
							zIndex={zIndex}
							onConfigureRun={setRunSelection}
							onTaskSynced={taskSynced}
						/>
					) : null}
				</Space>
			)}
		</Modal>
	);
}

const TASK_MATERIALIZATIONS = new Set(["table", "incremental", "view"]);

function isWorkbenchTaskModel(model: ModelSpecView): boolean {
	if (model.modelType === "SOURCE" && model.layer === "ODS") return false;
	if (model.implementationSchemaOnly) return false;
	const materialization = model.materialization?.trim().toLowerCase();
	return !materialization || TASK_MATERIALIZATIONS.has(materialization);
}

export function ModelRecomputePreviewAction({
	models,
	disabled,
	environment,
	initialBindingId,
}: {
	models: ModelSpecView[];
	initialBindingId?: string;
	disabled: boolean;
	environment?: string;
}) {
	const [selection, setSelection] = useState<{ planId: string; models: ModelSpecView[]; environment?: string }>();
	const planId = models[0]?.planId;
	const taskModels = models.filter(isWorkbenchTaskModel);
	const onlyOdsSource = models.length > 0 && models.every((model) => model.modelType === "SOURCE" && model.layer === "ODS");
	const unavailable = !planId
		? "所选模型尚未归属建模规划"
		: !models.every((model) => model.planId === planId)
			? "请只选择同一规划下的模型"
			: onlyOdsSource
				? "ODS 源表由数据接入维护，不需要在建模中运行"
				: !taskModels.length
					? "所选模型没有可加入加工任务的写入表或业务视图"
					: "";
	return (
		<>
			<Button
				disabled={disabled || Boolean(unavailable)}
				title={unavailable || undefined}
				onClick={() => {
					if (planId) setSelection({ planId, models: taskModels, environment });
				}}
			>
				重算预览
			</Button>
			{selection ? <ModelRecomputePreviewDialog {...selection} initialBindingId={initialBindingId} onClose={() => setSelection(undefined)} /> : null}
		</>
	);
}

/** Why the build dialog cannot offer a data run yet; empty when the selected task members are built and current. */
export function buildRunBlocker(
	models: ModelSpecView[],
	selectedIds: string[],
	environment: string,
	progress: ReleaseProgress | null,
): { reason: string; taskModels: ModelSpecView[] } {
	const selected = new Set(selectedIds);
	const statuses = new Map(progress?.models.map((item) => [item.modelSpecId, item]));
	const taskModels = models
		.filter((model) => selected.has(model.id))
		.map((model) => ({
			...model,
			implementationSchemaOnly: statuses.get(model.id)?.implementationSchemaOnly ?? model.implementationSchemaOnly,
		}))
		.filter(isWorkbenchTaskModel);
	if (!progress?.environment || progress.environment !== environment.trim())
		return { reason: "请先读取该环境的构建进度", taskModels };
	if (taskModels.some((model) => statuses.get(model.id)?.structure === "BUILDING"))
		return { reason: "表结构正在创建，完成后可运行", taskModels };
	if (!taskModels.length) return { reason: "所选模型没有可加入加工任务的写入表或业务视图", taskModels };
	if (taskModels.some((model) => statuses.get(model.id)?.structure !== "READY"))
		return { reason: "表结构还没在该环境建好，请先创建表结构", taskModels };
	if (taskModels.some((model) => statuses.get(model.id)?.revision !== model.revision))
		return { reason: "模型已有新版本，请先重新创建表结构", taskModels };
	return { reason: "", taskModels };
}

export function BuildRecomputePreviewAction({
	initialBindingId,
	models,
	selectedIds,
	environment,
	progress,
	disabled,
}: {
	models: ModelSpecView[];
	selectedIds: string[];
	initialBindingId?: string;
	environment: string;
	progress: ReleaseProgress | null;
	disabled: boolean;
}) {
	const { reason, taskModels } = buildRunBlocker(models, selectedIds, environment, progress);
	if (reason) {
		return (
			<Button disabled title={reason}>
				重算预览
			</Button>
		);
	}
	return <ModelRecomputePreviewAction models={taskModels} initialBindingId={initialBindingId} environment={progress!.environment} disabled={disabled} />;
}
