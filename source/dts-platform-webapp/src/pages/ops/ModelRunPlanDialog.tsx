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
	const [failure, setFailure] = useState("");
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
	const [busy, setBusy] = useState(false);
	const [initializeConfirmed, setInitializeConfirmed] = useState(false);
	const [change, setChange] = useState(emptyModelChangeDraft);
	const [now, setNow] = useState(Date.now());
	const sequence = useRef(0);
	const mounted = useRef(true);
	const submitKey = useRef(crypto.randomUUID());
	const invalidate = (preserveChangeConfirmation = false) => {
		sequence.current++;
		setApproved(undefined);
		setFailure("");
		setInitializeConfirmed(false);
		if (!preserveChangeConfirmation) {
			setChange((old) => ({ ...old, confirmed: false }));
		}
	};
	useEffect(() => {
		mounted.current = true;
		let active = true;
		setLoading(true);
		setBusy(false);
		setOptions(undefined);
		setApproved(undefined);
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
	const estimate = async () => {
		if (!options || estimationBlocker) return;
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
		invalidate(true);
		const current = sequence.current;
		setBusy(true);
		const outputRange =
			mode === "INCREMENTAL" && field.trim() && from && to
				? { field: field.trim(), fromInclusive: from, toExclusive: to }
				: null;
		try {
			const result = await createModelRunPlan(planId, bindingId, crypto.randomUUID(), {
				bindingVersion: options.bindingVersion,
				mode,
				budget,
				sources,
				outputRange,
				...(fromSelectedBatches ? { initializeFromSelectedBatches: true } : {}),
				changeIntent: modelChangeIntent(change, mode, outputRange),
				...selection,
			});
			if (mounted.current && sequence.current === current) {
				if ((result.request?.initializeFromSelectedBatches === true) !== fromSelectedBatches) {
					setFailure("运行计划未确认所选的全量输入方式，请更新平台服务后重新估算。");
					return;
				}
				if (
					useTableSnapshot &&
					options.sources.length > 0 &&
					(!result.request?.sources?.length ||
						result.request.sources.some((source) => source.inputScope !== "TABLE_SNAPSHOT"))
				) {
					setFailure("运行计划未确认来源物理表全量快照，请更新平台服务后重新估算。");
					return;
				}
				if (selection) {
					const reviewedModelIds = new Set(options.models.map(({ modelSpecId }) => modelSpecId));
					const approvedModelIds = new Set(result.request.selectedModelSpecIds);
					if (
						approvedModelIds.size !== reviewedModelIds.size ||
						[...approvedModelIds].some((id) => !reviewedModelIds.has(id))
					) {
						setFailure("可运行的模型范围已变化，请关闭运行计划后重新选择任务和模型。");
						return;
					}
				}
				setNow(Date.now());
				setApproved(result);
				submitKey.current = crypto.randomUUID();
			}
		} catch (error) {
			if (mounted.current && sequence.current === current)
				setFailure(normalizeModelingRequestFailure(error, "生成运行计划失败").message);
		} finally {
			if (mounted.current && sequence.current === current) setBusy(false);
		}
	};
	const currentApproval = () => {
		if (!approved) return;
		const clickedAt = Date.now();
		if (Date.parse(approved.expiresAt) > clickedAt) return approved;
		setNow(clickedAt);
	};
	const submit = async () => {
		const plan = currentApproval();
		if (!plan) return;
		setBusy(true);
		setFailure("");
		let result: PlanOperationalRunResult;
		try {
			result = await runPlanExecutionNow(planId, bindingId, submitKey.current, {
				runPlanId: plan.id,
				checksum: plan.checksum,
			});
		} catch (error) {
			if (mounted.current) {
				setFailure(normalizeModelingRequestFailure(error, "运行提交失败，可使用同一计划重试").message);
				setBusy(false);
			}
			return;
		}
		if (mounted.current) {
			setBusy(false);
			onSubmitted(result);
		}
	};
	const savePolicy = async () => {
		const plan = currentApproval();
		if (!plan) return;
		setBusy(true);
		setFailure("");
		try {
			await saveModelRunPolicy(planId, bindingId, plan);
		} catch (error) {
			if (mounted.current) {
				setFailure(normalizeModelingRequestFailure(error, "定时运行配置保存失败").message);
				setBusy(false);
			}
			return;
		}
		if (mounted.current) {
			setBusy(false);
			onPolicySaved?.();
		}
	};
	const sources = options?.sources ?? [];
	const missingBatchCount = sources.filter((source) => !selectedBatch(source)).length;
	const missingSnapshotCount = sources.filter((source) => !tableSnapshots[source.sourceBindingId]).length;
	const batchOptionsUnavailable = !useTableSnapshot && sources.some((source) => !Array.isArray(source.batches));
	const unavailable = options?.models?.filter(({ modelSpecId }) => unavailableModelIds?.includes(modelSpecId)) ?? [];
	const scopeReady = !selection || (Boolean(options?.models?.length) && unavailable.length === 0);
	const modelNames = new Map(options?.models?.map(({ modelSpecId, name }) => [modelSpecId, name]));
	const dateFilterStarted = mode === "INCREMENTAL" && Boolean(field || from || to);
	const rangeValid = field.trim() && from && to && from < to;
	const expired = approved ? Date.parse(approved.expiresAt) <= now : false;
	const estimationBlocker = [
		loading && "正在读取运行所需的模型和来源。",
		!options && "请重新打开运行计划以读取模型和来源。",
		!scopeReady && "请先核对本次运行的模型范围。",
		readingSnapshots && "正在读取来源物理表全量快照。",
		batchOptionsUnavailable && "平台服务未返回批次选项，请更新服务后重新打开运行计划。",
		useTableSnapshot && missingSnapshotCount > 0 && `还有 ${missingSnapshotCount} 个来源尚未读取全表快照。`,
		!useTableSnapshot && missingBatchCount > 0 && `还有 ${missingBatchCount} 个来源暂无可选的成功批次。`,
		dateFilterStarted && !rangeValid && "请补齐日期字段和有效的开始、结束日期。",
		mode === "INCREMENTAL" && !change.confirmed && "请先确认本次数据变更符合增量运行条件。",
	].find(Boolean);
	const submissionBlocker = [
		expired && "请重新估算运行成本。",
		!approved && "请先估算运行成本。",
		mode === "INITIALIZE" && !initializeConfirmed && "请先确认重算范围和输入覆盖。",
	].find(Boolean);
	const nextStep = estimationBlocker || submissionBlocker;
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
						<Button
							type={!approved || expired ? "primary" : "default"}
							loading={busy && !approved}
							disabled={Boolean(estimationBlocker) || busy}
							onClick={() => void estimate()}
						>
							估算运行成本
						</Button>
						{mode === "INCREMENTAL" && !selection && onPolicySaved ? (
							<Button
								disabled={!approved || expired || busy}
								title="定时运行将使用所选接入任务的最新成功批次"
								onClick={() => void savePolicy()}
							>
								保存为定时运行配置
							</Button>
						) : null}
						<Button
							type={approved && !expired ? "primary" : "default"}
							loading={busy && Boolean(approved)}
							disabled={Boolean(nextStep) || busy}
							onClick={() => void submit()}
						>
							{SUBMISSION_LABELS[mode]}
						</Button>
					</Space>
				</>
			}
		>
			{failure ? <Alert type="error" showIcon message={failure} style={{ marginBottom: 12 }} /> : null}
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
								本次运行模型（{options.models.length}）{selection?.includeDownstream ? " · 含任务内下游" : ""}
							</summary>
							<ul>
								{options.models.map(({ modelSpecId, name }) => (
									<li key={modelSpecId}>{name}</li>
								))}
							</ul>
						</details>
					) : null}
					<Space wrap>
						<Typography.Text>运行方式</Typography.Text>
						<Select
							aria-label="运行方式"
							value={mode}
							options={MODES}
							style={{ width: 200 }}
							disabled={busy}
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
													disabled={busy || !choices.length}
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
						<Space direction="vertical" size={4}>
							<Typography.Text strong>全量输入</Typography.Text>
							<Radio.Group
								aria-label="全量输入方式"
								value={fullInputMode}
								disabled={busy || readingSnapshots}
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
										disabled={busy}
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
									disabled={busy}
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
									disabled={busy}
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
									disabled={busy}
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
						disabled={busy}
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
									disabled={busy}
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
							disabled={busy || !approved || expired}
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
										? "运行计划已过期，请重新估算"
										: `目标 ${approved.target.database}.${approved.target.schema} · 任务版本 ${approved.bindingVersion} · 计划有效至 ${new Date(approved.expiresAt).toLocaleTimeString()}`
								}
							/>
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
						</>
					) : null}
				</Space>
			</Spin>
		</Modal>
	);
}
