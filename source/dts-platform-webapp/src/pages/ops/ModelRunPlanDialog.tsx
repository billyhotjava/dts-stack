import {
	Alert,
	Button,
	Checkbox,
	Input,
	InputNumber,
	Modal,
	Radio,
	Select,
	Space,
	Spin,
	Table,
	Typography,
} from "antd";
import { useEffect, useRef, useState } from "react";
import {
	createModelRunPlan,
	getModelRunOptions,
	getModelRunTableSnapshot,
	type ModelRunBudget,
	type ModelRunInput,
	type ModelRunOptions,
	type ModelRunPlan,
	type ModelRunSelection,
	saveModelRunPolicy,
} from "@/api/modelRunPlanApi";
import { type PlanOperationalRunResult, runPlanExecutionNow } from "@/api/modelSpecApi";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { formatDateTime } from "@/utils/format";
import { emptyModelChangeDraft, ModelChangeIntentFields, modelChangeIntent } from "./ModelChangeIntentFields";

type RunMode = "INCREMENTAL" | "INITIALIZE";
type FullInputMode = "whole" | "selected" | "table_snapshot";
type MissingInputColumns = { tableName: string; columns: string[] };
type RunPlanFailure = string | { tables: MissingInputColumns[]; diagnostics: string; title: string };

function missingInputColumns(error: unknown): MissingInputColumns[] {
	const response = (error as { response?: { data?: { data?: { missingColumns?: unknown } } } } | null)?.response;
	const tables = response?.data?.data?.missingColumns;
	if (!Array.isArray(tables)) return [];
	return tables.filter((table): table is MissingInputColumns =>
		typeof table?.tableName === "string" && table.tableName.length > 0 &&
		Array.isArray(table.columns) && table.columns.length > 0 &&
		table.columns.every((column: unknown) => typeof column === "string" && column.length > 0),
	);
}

type Props = {
	planId: string;
	planName: string;
	bindingId: string;
	zIndex?: number;
	initialMode?: RunMode;
	selection?: ModelRunSelection;
	unavailableModelIds?: string[];
	onClose: () => void;
	onSubmitted: (run: PlanOperationalRunResult) => void;
	onPolicySaved?: () => void;
};
const MODES = [
	{ value: "INCREMENTAL", label: "增量运行" },
	{ value: "INITIALIZE", label: "全量重算" },
];
const SUBMISSION_LABELS: Record<RunMode, string> = {
	INCREMENTAL: "提交增量运行",
	INITIALIZE: "提交全量重算",
};
const COVERAGE_LABELS: Record<ModelRunInput["coverageStatus"], string> = {
	RANGE: "按范围声明（边界待核实）",
	AS_OF: "按时点声明",
	UNSPECIFIED: "未声明业务覆盖",
	UNKNOWN: "覆盖范围未知",
};

const batchKey = (batch: ModelRunInput) => `${batch.taskId}:${batch.executionId}`;

export function ModelRunPlanDialog({
	planId,
	planName,
	bindingId,
	zIndex,
	initialMode = "INITIALIZE",
	selection,
	unavailableModelIds,
	onClose,
	onSubmitted,
	onPolicySaved,
}: Props) {
	const [options, setOptions] = useState<ModelRunOptions>();
	const [failure, setFailure] = useState<RunPlanFailure>("");
	const [loading, setLoading] = useState(true);
	const [mode, setMode] = useState<RunMode>(initialMode);
	const [batchKeys, setBatchKeys] = useState<Record<string, string>>({});
	const [fullInputMode, setFullInputMode] = useState<FullInputMode>("whole");
	const [tableSnapshots, setTableSnapshots] = useState<Record<string, ModelRunInput>>({});
	const [readingSnapshots, setReadingSnapshots] = useState(false);
	const [field, setField] = useState("");
	const [from, setFrom] = useState("");
	const [to, setTo] = useState("");
	const [budget, setBudget] = useState<ModelRunBudget>({
		maxInputRows: 1000000,
		maxOutputRowsPerModel: 1000000,
		maxEstimatedCost: 1000000,
		timeoutSeconds: 300,
		threads: 1,
	});
	const [approved, setApproved] = useState<ModelRunPlan>();
	const [busyAction, setBusyAction] = useState<"run" | "policy">();
	const [runState, setRunState] = useState<"retry" | "uncertain">();
	const [initializeConfirmed, setInitializeConfirmed] = useState(false);
	const [change, setChange] = useState(emptyModelChangeDraft);
	const [now, setNow] = useState(Date.now());
	const sequence = useRef(0);
	const mounted = useRef(true);
	const planKey = useRef<string>();
	const submitKey = useRef<string>();
	const actionPending = useRef(false);
	const busy = Boolean(busyAction);
	const runAttempted = Boolean(runState);
	const formDisabled = busy || readingSnapshots || runState === "uncertain";
	const invalidate = (preserveChangeConfirmation = false) => {
		sequence.current++;
		planKey.current = undefined;
		submitKey.current = undefined;
		setApproved(undefined);
		setRunState(undefined);
		setFailure("");
		setInitializeConfirmed(false);
		if (!preserveChangeConfirmation) {
			setChange((old) => ({ ...old, confirmed: false }));
		}
	};
	useEffect(() => {
		mounted.current = true;
		let active = true;
		planKey.current = undefined;
		submitKey.current = undefined;
		actionPending.current = false;
		setLoading(true);
		setBusyAction(undefined);
		setOptions(undefined);
		setApproved(undefined);
		setRunState(undefined);
		setFailure("");
		setBatchKeys({});
		setInitializeConfirmed(false);
		setFullInputMode("whole");
		setTableSnapshots({});
		setReadingSnapshots(false);
		setChange(emptyModelChangeDraft);
		getModelRunOptions(planId, bindingId, selection)
			.then(
				(value) => {
					if (!active) return;
					setOptions(value);
					if (value.incrementalSupported === false) {
						setMode("INITIALIZE");
						setField("");
						setFrom("");
						setTo("");
					}
					setBudget((old) => ({
						...old,
						timeoutSeconds: Math.min(old.timeoutSeconds, value.executorLimits.timeoutSeconds),
					}));
				},
				(error) => {
					if (active) setFailure(normalizeModelingRequestFailure(error, "读取任务来源失败").message);
				},
			)
			.finally(() => {
				if (active) setLoading(false);
			});
		const timer = window.setInterval(() => setNow(Date.now()), 1000);
		return () => {
			active = false;
			mounted.current = false;
			sequence.current++;
			window.clearInterval(timer);
		};
	}, [planId, bindingId, selection]);

	const useTableSnapshot = mode === "INITIALIZE" && fullInputMode === "table_snapshot";
	const selectedBatch = (source: ModelRunOptions["sources"][number]) =>
		source.batches?.find((batch) => batchKey(batch) === batchKeys[source.sourceBindingId]) ?? source.batches?.[0];
	const loadTableSnapshots = async (targetSources: ModelRunOptions["sources"]) => {
		if (!targetSources.length) return;
		invalidate();
		const current = sequence.current;
		setReadingSnapshots(true);
		try {
			const next: Record<string, ModelRunInput> = {};
			for (const source of targetSources) {
				const value = await getModelRunTableSnapshot(planId, bindingId, source.sourceBindingId, selection);
				if (!mounted.current || sequence.current !== current) return;
				next[source.sourceBindingId] = value;
			}
			if (mounted.current && sequence.current === current) setTableSnapshots(next);
		} catch (error) {
			if (mounted.current && sequence.current === current) {
				setFailure(normalizeModelingRequestFailure(error, "读取来源物理表全量快照失败").message);
			}
		} finally {
			if (mounted.current && sequence.current === current) setReadingSnapshots(false);
		}
	};
	const prepareApproval = async (current: number, action: "run" | "policy") => {
		if (!options) return;
		if (approved && ((action === "run" && runAttempted) || Date.parse(approved.expiresAt) > Date.now())) {
			return approved;
		}
		const sources = options.sources.flatMap((source) => {
			const input = useTableSnapshot ? tableSnapshots[source.sourceBindingId] : selectedBatch(source);
			return input
				? [
						{
							sourceBindingId: source.sourceBindingId,
							resolvedVersion: source.resolvedVersion,
							ingestionTaskId: input.taskId,
							executionId: input.executionId,
							batchId: input.batchId,
							range: null,
							...(useTableSnapshot
								? {
										inputScope: "TABLE_SNAPSHOT" as const,
										objectId: input.objectId ?? null,
										columnDigest: input.columnDigest ?? null,
									}
								: {}),
						},
					]
				: [];
		});
		const fromSelectedBatches = mode === "INITIALIZE" && fullInputMode === "selected";
		const outputRange =
			mode === "INCREMENTAL" && field.trim() && from && to
				? { field: field.trim(), fromInclusive: from, toExclusive: to }
				: null;
		planKey.current ??= crypto.randomUUID();
		const result = await createModelRunPlan(planId, bindingId, planKey.current, {
			bindingVersion: options.bindingVersion,
			mode,
			budget,
			sources,
			outputRange,
			...(fromSelectedBatches ? { initializeFromSelectedBatches: true } : {}),
			changeIntent: modelChangeIntent(change, mode, outputRange),
			...selection,
		});
		if (!mounted.current || sequence.current !== current) return;
		planKey.current = undefined;
		if ((result.request?.initializeFromSelectedBatches === true) !== fromSelectedBatches) {
			setFailure("运行计划未确认所选的全量输入方式，请更新平台服务后重新提交。");
			return;
		}
		if (
			useTableSnapshot &&
			options.sources.length > 0 &&
			(!result.request?.sources?.length ||
				result.request.sources.some((source) => source.inputScope !== "TABLE_SNAPSHOT"))
		) {
			setFailure("运行计划未确认来源物理表全量快照，请更新平台服务后重新提交。");
			return;
		}
		if (selection) {
			const reviewedModelIds = new Set(options.models.map(({ modelSpecId }) => modelSpecId));
			const approvedModelIds = new Set(result.request?.selectedModelSpecIds);
			if (
				approvedModelIds.size !== reviewedModelIds.size ||
				[...approvedModelIds].some((id) => !reviewedModelIds.has(id))
			) {
				setFailure("可运行的模型范围已变化，请关闭运行计划后重新选择任务和模型。");
				return;
			}
		}
		const preparedAt = Date.now();
		setNow(preparedAt);
		setApproved(result);
		submitKey.current = undefined;
		if (!(Date.parse(result.expiresAt) > preparedAt)) {
			setFailure("运行计划已过期，请重新提交。");
			return;
		}
		return result;
	};
	const performAction = async (action: "run" | "policy") => {
		if (actionPending.current || planBlocker || (action === "run" && confirmationBlocker)) return;
		actionPending.current = true;
		const current = sequence.current;
		setBusyAction(action);
		setFailure("");
		let sentPlan = false;
		let result: PlanOperationalRunResult | undefined;
		try {
			const plan = await prepareApproval(current, action);
			if (!plan || !mounted.current || sequence.current !== current) return;
			sentPlan = true;
			if (action === "run") {
				submitKey.current ??= crypto.randomUUID();
				result = await runPlanExecutionNow(planId, bindingId, submitKey.current, {
					runPlanId: plan.id,
					checksum: plan.checksum,
				});
				if (!result) throw new Error("运行服务未返回任务实例，请重试核对本次提交。");
			} else {
				await saveModelRunPolicy(planId, bindingId, plan);
			}
		} catch (error) {
			if (mounted.current && sequence.current === current) {
				const title = sentPlan ? (action === "run" ? "运行提交失败" : "定时运行配置保存失败") : "生成运行计划失败";
				const failure = normalizeModelingRequestFailure(error, title);
				if (failure.code === "MODEL_RUN_PLAN_STALE") {
					planKey.current = undefined;
					submitKey.current = undefined;
					setApproved(undefined);
					setRunState(undefined);
					setInitializeConfirmed(false);
				} else if (sentPlan && action === "run") {
					const status = (error as { response?: { status?: number } } | null)?.response?.status;
					setRunState((previous) => (previous === "uncertain" || !status || status >= 500 ? "uncertain" : "retry"));
				}
				const tables = failure.code === "MODEL_RUN_INPUT_COLUMNS_MISSING" ? missingInputColumns(error) : [];
				if (tables.length) {
					const operation = action === "policy" ? "定时运行配置未保存" :
						mode === "INITIALIZE" ? "重算未提交" : "增量运行未提交";
					setFailure({ tables, title: `${operation}，来源表缺少字段`, diagnostics: failure.message });
				} else {
					setFailure(failure.message.startsWith(title) ? failure.message : `${title} ${failure.message}`);
				}
			}
			return;
		} finally {
			if (mounted.current && sequence.current === current) {
				actionPending.current = false;
				setBusyAction(undefined);
			}
		}
		if (mounted.current && sequence.current === current) {
			if (result) onSubmitted(result);
			else if (action === "policy") onPolicySaved?.();
		}
	};
	const sources = options?.sources ?? [];
	const inputViewIds = new Set(options?.inputViewIds ?? []);
	const incrementalSupported = options?.incrementalSupported !== false;
	const incrementalDisabledReason = options?.incrementalDisabledReason?.trim() || "当前所选模型仅支持全量重算。";
	const modeOptions = MODES.map((option) =>
		option.value === "INCREMENTAL" ? { ...option, disabled: !incrementalSupported } : option,
	);
	const multiBatchSources = sources.filter((source) => (source.batches?.length ?? 0) > 1);
	const missingBatchCount = sources.filter((source) => !selectedBatch(source)).length;
	const missingSnapshotCount = sources.filter((source) => !tableSnapshots[source.sourceBindingId]).length;
	const batchOptionsUnavailable = !useTableSnapshot && sources.some((source) => !Array.isArray(source.batches));
	const unavailable = options?.models?.filter(({ modelSpecId }) => unavailableModelIds?.includes(modelSpecId)) ?? [];
	const scopeReady = !selection || (Boolean(options?.models?.length) && unavailable.length === 0);
	const modelNames = new Map(options?.models?.map(({ modelSpecId, name }) => [modelSpecId, name]));
	const dateFilterStarted = mode === "INCREMENTAL" && Boolean(field || from || to);
	const rangeValid = field.trim() && from && to && from < to;
	const expired = approved ? Date.parse(approved.expiresAt) <= now : false;
	const planBlocker = [
		loading && "正在读取运行所需的模型和来源。",
		!options && "请重新打开运行计划以读取模型和来源。",
		mode === "INCREMENTAL" && !incrementalSupported && incrementalDisabledReason,
		!scopeReady && "请先核对本次运行的模型范围。",
		readingSnapshots && "正在读取来源物理表全量快照。",
		batchOptionsUnavailable && "平台服务未返回批次选项，请更新服务后重新打开运行计划。",
		useTableSnapshot && missingSnapshotCount > 0 && `还有 ${missingSnapshotCount} 个来源尚未读取全表快照。`,
		!useTableSnapshot && missingBatchCount > 0 && `还有 ${missingBatchCount} 个来源暂无可选的成功批次。`,
		dateFilterStarted && !rangeValid && "请补齐日期字段和有效的开始、结束日期。",
		mode === "INCREMENTAL" && !change.confirmed && "请先确认本次数据变更符合增量运行条件。",
	].find(Boolean);
	const confirmationBlocker = mode === "INITIALIZE" && !initializeConfirmed && "请先确认重算范围和输入覆盖。";
	const nextStep = busyAction
		? busyAction === "run"
			? "正在校验运行计划并提交计算。"
			: "正在校验运行计划并保存定时配置。"
		: planBlocker || confirmationBlocker || (runState === "uncertain" && "上次提交结果待确认，重试将核对同一次运行。");
	const changeBudget = (key: keyof ModelRunBudget, value: number | null) => {
		invalidate();
		setBudget((old) => ({ ...old, [key]: value ?? 0 }));
	};
	return (
		<Modal
			open
			title={`${planName} · 运行计划`}
			width={980}
			style={{ top: 24 }}
			styles={{ body: { maxHeight: "calc(100vh - 200px)", overflowY: "auto" } }}
			zIndex={zIndex}
			onCancel={busy ? undefined : onClose}
			maskClosable={false}
			footer={
				<>
					{nextStep ? (
						<Typography.Text type="secondary" aria-live="polite" style={{ display: "block", marginBottom: 8 }}>
							{nextStep}
						</Typography.Text>
					) : null}
					<Space wrap>
						<Button disabled={busy} onClick={onClose}>
							关闭
						</Button>
						{mode === "INCREMENTAL" && !selection && onPolicySaved ? (
							<Button
								loading={busyAction === "policy"}
								disabled={Boolean(planBlocker) || busy || runAttempted}
								title="定时运行将使用所选接入任务的最新成功批次"
								onClick={() => void performAction("policy")}
							>
								保存为定时运行配置
							</Button>
						) : null}
						<Button
							type="primary"
							loading={busyAction === "run"}
							disabled={Boolean(planBlocker || confirmationBlocker) || busy}
							onClick={() => void performAction("run")}
						>
							{runAttempted && !busy ? "重试本次提交" : SUBMISSION_LABELS[mode]}
						</Button>
					</Space>
				</>
			}
		>
			{failure ? (
				<Alert
					type="error"
					showIcon
					message={typeof failure === "string" ? failure : failure.title}
					description={typeof failure === "string" ? undefined : (
						<div style={{ overflowWrap: "anywhere" }}>
							<ul style={{ marginBottom: 8, paddingInlineStart: 20 }}>
								{failure.tables.map(({ tableName, columns }) => (
									<li key={tableName}>
										来源表 <code>{tableName}</code> 缺少字段{" "}
										{columns.map((column, index) => (
											<span key={column}>{index > 0 && "、"}<code>{column}</code></span>
										))}
									</li>
								))}
							</ul>
							<p style={{ marginBottom: 8 }}>
								请在数据集成中按 ODS 模板补齐缺失字段。
								{useTableSnapshot ? "补齐后请重新读取全表快照，再提交重算。" : "补齐后请重新提交。"}
							</p>
							<details>
								<summary>诊断详情</summary>
								{failure.diagnostics}
							</details>
						</div>
					)}
					style={{ marginBottom: 12 }}
				/>
			) : null}
			{unavailable.length > 0 ? (
				<Alert
					type="warning"
					showIcon
					message="本次范围包含版本尚未同步的模型，请先更新加工任务后重试。"
					description={unavailable.map(({ name }) => name).join("、")}
					style={{ marginBottom: 12 }}
				/>
			) : null}
			<Spin spinning={loading}>
				<Space direction="vertical" size="middle" style={{ width: "100%" }}>
					{options?.models?.length ? (
						<details>
							<summary>
								{options.taskViews?.length
									? `任务共 ${options.taskModelCount} 个模型 · 本次写入 ${options.models.length} 张表 · 任务视图 ${options.taskViews.length} 个`
									: `本次运行模型（${options.models.length}）`}
								{selection?.includeDownstream ? " · 含任务内下游" : ""}
							</summary>
							<ul>
								{options.models.map(({ modelSpecId, name }) => (
									<li key={modelSpecId}>{name}</li>
								))}
								{options.taskViews?.map(({ modelSpecId, name }) => (
									<li key={modelSpecId}>
										{name}（{options.inputViewIds ? (inputViewIds.has(modelSpecId) ? "本次输入视图" : "本次未使用的任务视图") : "任务视图"}）
									</li>
								))}
							</ul>
							{inputViewIds.size > 0 && !useTableSnapshot && sources.some(source => selectedBatch(source)) ? (
								<p>汇总数据按所选批次重算，直接查询数仓中的业务视图时看到的是来源当前的数据。</p>
							) : null}
						</details>
					) : null}
					<Space wrap>
						<Typography.Text>运行方式</Typography.Text>
						<Select
							aria-label="运行方式"
							value={mode}
							options={modeOptions}
							style={{ width: 200 }}
							disabled={formDisabled}
							onChange={(value) => {
								invalidate();
								setMode(value);
								if (value === "INITIALIZE") {
									setField("");
									setFrom("");
									setTo("");
								} else {
									setFullInputMode("whole");
									setTableSnapshots({});
									setReadingSnapshots(false);
								}
							}}
						/>
						{options && !incrementalSupported ? (
							<Typography.Text type="secondary">增量运行不可用：{incrementalDisabledReason}</Typography.Text>
						) : null}
					</Space>
					{sources.length > 0 ? (
						<>
							<Typography.Text type="secondary">每个来源默认选择最新成功批次，可在下拉列表中改选。</Typography.Text>
							<Table
								size="small"
								pagination={false}
								tableLayout="fixed"
								scroll={{ x: 572 }}
								style={{ maxWidth: 760 }}
								rowKey="sourceBindingId"
								dataSource={sources}
								columns={[
									{
										title: "固定来源",
										dataIndex: "reference",
										render: (reference: string) => <span style={{ overflowWrap: "anywhere" }}>{reference}</span>,
									},
									{
										title: useTableSnapshot ? "全表快照" : "已提交批次",
										width: 252,
										render: (_, source) => {
											if (useTableSnapshot) {
												const snap = tableSnapshots[source.sourceBindingId];
												return snap ? (
													<span style={{ fontSize: 13 }}>全表快照 · {snap.committedRows.toLocaleString()} 行</span>
												) : (
													<Typography.Text type="secondary">
														{readingSnapshots ? "读取中..." : "待读取"}
													</Typography.Text>
												);
											}
											const input = selectedBatch(source);
											const choices = (source.batches ?? []).map((batch, index) => {
												const prefix = index === 0 ? "最新 · " : "";
												const time = formatDateTime(batch.committedAt);
												const compactTime = time.replace(/^\d{4}[/-]/, "").replace(/:\d{2}$/, "");
												const rows = `${batch.committedRows.toLocaleString()} 行`;
												const summary = `${prefix}${time} · ${rows}`;
												const details = `任务 #${batch.taskId} · ${batch.batchId}`;
												const label = `${summary} · ${details}`;
												return {
													value: batchKey(batch),
													label,
													title: label,
													summary,
													details,
													compact: `${index === 0 ? "最新 " : ""}${compactTime} · ${rows}`,
												};
											});
											return (
												<Select
													aria-label={`${source.reference} 已提交批次`}
													showSearch
													optionFilterProp="label"
													style={{ width: "100%" }}
													popupMatchSelectWidth={312}
													placeholder="暂无成功批次"
													options={choices}
													value={input ? batchKey(input) : undefined}
													labelRender={({ value, label }) => (
														<span style={{ fontSize: 13 }}>
															{choices.find((choice) => choice.value === value)?.compact ?? label}
														</span>
													)}
													optionRender={({ data }) => (
														<div style={{ whiteSpace: "normal", overflowWrap: "anywhere" }}>
															<div>{data.summary}</div>
															<Typography.Text type="secondary" style={{ fontSize: 12 }}>
																{data.details}
															</Typography.Text>
														</div>
													)}
													disabled={formDisabled || !choices.length}
													onChange={(value) => {
														invalidate();
														setBatchKeys((old) => ({ ...old, [source.sourceBindingId]: value }));
													}}
												/>
											);
										},
									},
									{
										title: "接入覆盖声明",
										width: 136,
										render: (_, source) => {
											if (useTableSnapshot) {
												return tableSnapshots[source.sourceBindingId] ? "当前物理全表快照" : "—";
											}
											const input = selectedBatch(source);
											return input ? (COVERAGE_LABELS[input.coverageStatus] ?? COVERAGE_LABELS.UNKNOWN) : "—";
										},
									},
								]}
							/>
						</>
					) : null}
					{mode === "INITIALIZE" && sources.length > 0 ? (
						<Space direction="vertical" size={4} style={{ width: "100%" }}>
							<Typography.Text strong>全量输入</Typography.Text>
							{!useTableSnapshot && missingBatchCount > 0 ? (
								<Alert
									type="warning"
									showIcon
									message={`有 ${missingBatchCount} 个来源暂无已提交的成功批次。若目标 ODS 表已有数据或允许按当前表快照重算，可改选「读取来源物理表全量快照」，或先完成数据接入。`}
								/>
							) : null}
							{fullInputMode === "whole" && missingBatchCount === 0 && multiBatchSources.length > 0 ? (
								<Alert
									type="warning"
									showIcon
									message={`检测到 ${multiBatchSources.length} 个来源存在多个历史成功批次（${multiBatchSources
										.slice(0, 3)
										.map((source) => source.reference)
										.join(
											"、",
										)}${multiBatchSources.length > 3 ? " 等" : ""}）。若来源表仍保留旧批次记录，默认的「校验所选批次覆盖来源表全部记录」会在执行时停止；若最新批次已包含完整业务数据，请改选「以所选批次作为完整文件快照」。`}
								/>
							) : null}
							<Radio.Group
								aria-label="全量输入方式"
								value={fullInputMode}
								disabled={formDisabled}
								onChange={(event) => {
									const nextMode = event.target.value as FullInputMode;
									invalidate();
									setFullInputMode(nextMode);
									if (nextMode === "table_snapshot") {
										void loadTableSnapshots(sources);
									}
								}}
							>
								<Space direction="vertical" size={4}>
									<Radio value="whole">校验所选批次覆盖来源表全部记录</Radio>
									<Radio value="selected">以所选批次作为完整文件快照</Radio>
									<Radio value="table_snapshot">读取来源物理表全量快照（适用多任务合写、追加累积或多表库同步）</Radio>
								</Space>
							</Radio.Group>
							{fullInputMode === "selected" ? (
								<Typography.Text type="secondary">
									仅在各所选批次都包含完整业务数据时使用。重算只读取这些批次，旧批次仍保留在 ODS。
								</Typography.Text>
							) : null}
							{fullInputMode === "table_snapshot" ? (
								<Space wrap>
									<Typography.Text type="secondary">
										固定当前目标 ODS 物理表的结构、对象与全表数据摘要，运行前会重新核验表快照一致性。
									</Typography.Text>
									<Button
										size="small"
										loading={readingSnapshots}
										disabled={formDisabled}
										onClick={() => void loadTableSnapshots(sources)}
									>
										重新读取全表快照
									</Button>
								</Space>
							) : null}
						</Space>
					) : null}
					{mode === "INCREMENTAL" ? (
						<details>
							<summary>结果日期过滤（可选）</summary>
							<Space wrap>
								<Input
									aria-label="日期字段"
									placeholder="日期字段"
									value={field}
									disabled={formDisabled}
									style={{ width: 180 }}
									onChange={(event) => {
										invalidate();
										setField(event.target.value);
									}}
								/>
								<Input
									aria-label="开始日期（含）"
									type="date"
									value={from}
									disabled={formDisabled}
									style={{ width: 160 }}
									onChange={(event) => {
										invalidate();
										setFrom(event.target.value);
									}}
								/>
								<span>至</span>
								<Input
									aria-label="结束日期（不含）"
									type="date"
									value={to}
									disabled={formDisabled}
									style={{ width: 160 }}
									onChange={(event) => {
										invalidate();
										setTo(event.target.value);
									}}
								/>
								<Typography.Text type="secondary">结束日期不包含在范围内</Typography.Text>
							</Space>
						</details>
					) : null}
					<ModelChangeIntentFields
						mode={mode}
						value={change}
						disabled={formDisabled}
						onChange={(value, confirmationOnly) => {
							invalidate(confirmationOnly);
							setChange(value);
						}}
					/>
					<Space wrap>
						{(
							[
								["maxInputRows", "最多输入行数"],
								["maxOutputRowsPerModel", "每模型最多目标行数"],
								["maxEstimatedCost", "最高估算成本"],
								["timeoutSeconds", "运行时限（秒）"],
								["threads", "并行数"],
							] as const
						).map(([key, label]) => (
							<label key={key} htmlFor={`model-run-${key}`}>
								{label}
								<InputNumber
									id={`model-run-${key}`}
									aria-label={label}
									min={1}
									precision={0}
									disabled={formDisabled}
									value={budget[key]}
									max={
										key === "threads"
											? options?.executorLimits.threads
											: key === "timeoutSeconds"
												? options?.executorLimits.timeoutSeconds
												: Number.MAX_SAFE_INTEGER
									}
									onChange={(value) => changeBudget(key, value)}
									style={{ display: "block", width: 170 }}
								/>
							</label>
						))}
					</Space>
					{mode === "INITIALIZE" ? (
						<Checkbox
							disabled={formDisabled || Boolean(planBlocker)}
							checked={initializeConfirmed}
							onChange={(event) => setInitializeConfirmed(event.target.checked)}
						>
							确认所选输入覆盖完整业务范围，重新生成所选模型的全部目标数据
						</Checkbox>
					) : null}
					{approved ? (
						<>
							<Alert
								showIcon
								type={expired ? "warning" : "success"}
								message={
									expired
										? runAttempted
											? "运行计划已过期，重试将核对本次提交。"
											: "运行计划已过期，提交时将重新生成。"
										: `目标 ${approved.target.database}.${approved.target.schema} · 任务版本 ${approved.bindingVersion} · 计划有效至 ${new Date(approved.expiresAt).toLocaleTimeString()}`
								}
							/>
							<details>
								<summary>查看成本明细</summary>
								<Table
									size="small"
									pagination={false}
									scroll={{ x: 600 }}
									rowKey={(row) => `${row.kind}:${row.objectId}`}
									dataSource={approved.estimates}
									columns={[
										{
											title: "对象",
											render: (_, row) =>
												`${row.kind === "INPUT" ? "输入" : row.kind === "UPSTREAM" ? "外部上游" : "模型"} ${modelNames.get(row.objectId) ?? row.objectId}`,
										},
										{ title: "估算行数", dataIndex: "outputRows" },
										{ title: "估算成本", dataIndex: "totalCost" },
									]}
								/>
							</details>
						</>
					) : null}
				</Space>
			</Spin>
		</Modal>
	);
}
