import { Alert, Button, Checkbox, Input, InputNumber, Modal, Select, Space, Spin, Table, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import {
	createModelRunPlan,
	getModelRunCommittedBatch,
	getModelRunOptions,
	type ModelRunBudget,
	type ModelRunInput,
	type ModelRunMode,
	type ModelRunOptions,
	type ModelRunPlan,
	type ModelRunSelection,
	saveModelRunPolicy,
} from "@/api/modelRunPlanApi";
import { type PlanOperationalRunResult, runPlanExecutionNow } from "@/api/modelSpecApi";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { emptyModelChangeDraft, ModelChangeIntentFields, modelChangeIntent } from "./ModelChangeIntentFields";

type Props = {
	planId: string;
	planName: string;
	bindingId: string;
	zIndex?: number;
	initialMode?: ModelRunMode;
	selection?: ModelRunSelection;
	unavailableModelIds?: string[];
	onClose: () => void;
	onSubmitted: (run: PlanOperationalRunResult) => void;
	onPolicySaved?: () => void;
};
const MODES = [
	{ value: "TRIAL", label: "只读试算" },
	{ value: "INCREMENTAL", label: "增量运行" },
	{ value: "BACKFILL", label: "按日期范围补数" },
	{ value: "INITIALIZE", label: "全量重算" },
];
const SUBMISSION_LABELS: Record<ModelRunMode, string> = {
	TRIAL: "提交只读试算",
	INCREMENTAL: "提交增量运行",
	BACKFILL: "提交补数",
	INITIALIZE: "提交全量重算",
};

export function ModelRunPlanDialog({
	planId,
	planName,
	bindingId,
	zIndex,
	initialMode = "TRIAL",
	selection,
	unavailableModelIds,
	onClose,
	onSubmitted,
	onPolicySaved,
}: Props) {
	const [options, setOptions] = useState<ModelRunOptions>();
	const [failure, setFailure] = useState("");
	const [loading, setLoading] = useState(true);
	const [mode, setMode] = useState<ModelRunMode>(initialMode);
	const [inputs, setInputs] = useState<Record<string, ModelRunInput>>({});
	const [taskIds, setTaskIds] = useState<Record<string, number | null>>({});
	const [reading, setReading] = useState("");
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
	const [replaceConfirmed, setReplaceConfirmed] = useState(false);
	const [replacementReason, setReplacementReason] = useState("");
	const [change, setChange] = useState(emptyModelChangeDraft);
	const [now, setNow] = useState(Date.now());
	const sequence = useRef(0);
	const mounted = useRef(true);
	const submitKey = useRef(crypto.randomUUID());
	const invalidate = (preserveReplacement = false) => {
		sequence.current++;
		setApproved(undefined);
		setFailure("");
		setInitializeConfirmed(false);
		if (!preserveReplacement) {
			setReplaceConfirmed(false);
			setChange((old) => ({ ...old, confirmed: false }));
		}
	};
	useEffect(() => {
		mounted.current = true;
		let active = true;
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

	const readBatch = async (source: string) => {
		const task = taskIds[source];
		if (!task) return;
		invalidate();
		const current = sequence.current;
		setReading(source);
		try {
			const value = await getModelRunCommittedBatch(planId, bindingId, source, task, selection);
			if (mounted.current && sequence.current === current) setInputs((old) => ({ ...old, [source]: value }));
		} catch (error) {
			if (mounted.current && sequence.current === current)
				setFailure(normalizeModelingRequestFailure(error, "读取已提交批次失败").message);
		} finally {
			if (mounted.current) setReading("");
		}
	};
	const estimate = async () => {
		if (!options) return;
		invalidate(true);
		const current = sequence.current;
		setBusy(true);
		const outputRange =
			mode !== "INITIALIZE" && field && from && to ? { field, fromInclusive: from, toExclusive: to } : null;
		try {
			const result = await createModelRunPlan(planId, bindingId, crypto.randomUUID(), {
				bindingVersion: options.bindingVersion,
				mode,
				budget,
				sources: options.sources.map((source) => {
					const input = inputs[source.sourceBindingId];
					return {
						sourceBindingId: source.sourceBindingId,
						resolvedVersion: source.resolvedVersion,
						ingestionTaskId: input.taskId,
						executionId: input.executionId,
						batchId: input.batchId,
						range: null,
					};
				}),
				outputRange,
				replacementReason: mode === "BACKFILL" ? replacementReason : null,
				completeRangeReplacementConfirmed: mode === "BACKFILL" && replaceConfirmed,
				changeIntent: modelChangeIntent(change, mode, outputRange),
				...selection,
			});
			if (mounted.current && sequence.current === current) {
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
			if (mounted.current) setBusy(false);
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
	const unreadBatchCount = sources.filter(({ sourceBindingId }) => !inputs[sourceBindingId]).length;
	const unavailable = options?.models?.filter(({ modelSpecId }) => unavailableModelIds?.includes(modelSpecId)) ?? [];
	const scopeReady = !selection || (Boolean(options?.models?.length) && unavailable.length === 0);
	const modelNames = new Map(options?.models?.map(({ modelSpecId, name }) => [modelSpecId, name]));
	const rangeValid = field && from && to && from < to;
	const needsRange = mode === "TRIAL" || mode === "BACKFILL";
	const changeValid =
		mode === "INCREMENTAL"
			? change.confirmed
			: mode !== "BACKFILL" ||
				change.kind === "RANGE_REBUILD" ||
				(change.confirmed &&
					(change.kind !== "KEY_OR_DATE_CHANGE" ||
						(change.beforeFrom &&
							change.beforeTo &&
							change.beforeFrom < change.beforeTo &&
							change.afterFrom &&
							change.afterTo &&
							change.afterFrom < change.afterTo)));
	const expired = approved ? Date.parse(approved.expiresAt) <= now : false;
	const estimationBlocker = [
		loading && "正在读取运行所需的模型和来源。",
		!options && "请重新打开运行计划以读取模型和来源。",
		!scopeReady && "请先核对本次运行的模型范围。",
		reading && "正在读取已提交批次。",
		unreadBatchCount > 0 && `还有 ${unreadBatchCount} 个来源需要填写接入任务编号并读取批次。`,
		needsRange && !rangeValid && "请填写日期字段，选择有效的开始和结束日期。",
		!changeValid && "请补齐并确认数据变更范围。",
		mode === "BACKFILL" &&
			(replacementReason.trim().length < 5 || !replaceConfirmed) &&
			"请填写至少 5 个字的范围替换依据，并确认明细完整。",
	].find(Boolean);
	const submissionBlocker = [
		expired && "请重新估算运行成本。",
		!approved && "请先估算运行成本。",
		mode === "INITIALIZE" && !initializeConfirmed && "请先确认重算范围和输入覆盖。",
		mode === "BACKFILL" && !replaceConfirmed && "请先确认补数范围和明细覆盖。",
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
							<Button disabled={!approved || expired || busy} onClick={() => void savePolicy()}>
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
								}
							}}
						/>
					</Space>
					{sources.length > 0 ? (
						<>
							<Typography.Text type="secondary" style={{ display: "block", marginBottom: 8 }}>
								从接入任务详情获取编号，填写到对应来源行，再点「读取已提交批次」。
							</Typography.Text>
							<Table
								size="small"
								pagination={false}
								scroll={{ x: 650 }}
								rowKey="sourceBindingId"
								dataSource={sources}
								columns={[
									{ title: "固定来源", dataIndex: "reference" },
									{
										title: "接入任务编号",
										render: (_, source) => (
											<Space>
												<InputNumber
													aria-label={`${source.reference} 接入任务编号`}
													min={1}
													precision={0}
													disabled={busy || Boolean(reading)}
													value={taskIds[source.sourceBindingId]}
													onChange={(value) => {
														invalidate();
														setTaskIds((old) => ({ ...old, [source.sourceBindingId]: value }));
														setInputs((old) => {
															const next = { ...old };
															delete next[source.sourceBindingId];
															return next;
														});
													}}
												/>
												<Button
													loading={reading === source.sourceBindingId}
													disabled={busy || Boolean(reading) || !taskIds[source.sourceBindingId]}
													onClick={() => void readBatch(source.sourceBindingId)}
												>
													读取已提交批次
												</Button>
											</Space>
										),
									},
									{
										title: "已提交批次 / 行数",
										render: (_, source) => {
											const input = inputs[source.sourceBindingId];
											return input ? `${input.batchId} / ${input.committedRows.toLocaleString()}` : "待选择";
										},
									},
									{
										title: "接入覆盖声明",
										render: (_, source) => {
											const coverage = inputs[source.sourceBindingId]?.coverageStatus;
											return coverage === "RANGE"
												? "按范围声明（边界待核实）"
												: coverage === "AS_OF"
													? "时点声明，非连续历史覆盖"
													: coverage === "UNSPECIFIED"
														? "未声明业务覆盖"
														: "覆盖范围未知";
										},
									},
								]}
							/>
						</>
					) : null}
					{mode !== "INITIALIZE" && (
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
					)}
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
						<>
							{options?.sources.length ? (
								<Typography.Text type="secondary">
									全量重算要求所选批次覆盖来源表的全部记录，运行前会校验。
								</Typography.Text>
							) : null}
							<Checkbox
								disabled={busy || !approved || expired}
								checked={initializeConfirmed}
								onChange={(event) => setInitializeConfirmed(event.target.checked)}
							>
								确认所选输入覆盖完整业务范围，重新生成所选模型的全部目标数据
							</Checkbox>
						</>
					) : null}
					{mode === "BACKFILL" ? (
						<>
							<Input.TextArea
								aria-label="范围替换依据"
								placeholder="说明所选输入能用于重建该日期范围的依据"
								value={replacementReason}
								maxLength={500}
								disabled={busy}
								onChange={(event) => {
									invalidate();
									setReplacementReason(event.target.value);
									setReplaceConfirmed(false);
								}}
							/>
							<Checkbox
								checked={replaceConfirmed}
								disabled={busy}
								onChange={(event) => {
									invalidate(true);
									setReplaceConfirmed(event.target.checked);
								}}
							>
								确认所选输入包含该日期范围的完整有效明细（含未变更行），用于替换该范围内的目标数据
							</Checkbox>
						</>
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
