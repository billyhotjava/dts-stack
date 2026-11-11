import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import {
	getReleaseProgress,
	publishReleaseProgress,
	type ReleaseProgress,
	type ReleaseProgressCandidate,
	type ReleaseProgressDataState,
	type ReleaseProgressModel,
	type ReleaseProgressStructureState,
	startReleaseProgressBuild,
} from "@/api/modelReleaseProgressApi";
import {
	abandonReleaseCandidateBuild,
	approveReleaseCandidateReview,
	cancelBuildWaits,
	cancelReleaseCandidate,
	checkModels,
	type ModelCheckResult,
	rejectReleaseCandidateReview,
	retryReleaseCandidate,
	rollbackReleaseCandidate,
	runReleaseCandidateQuality,
	startModelPublicationIntent,
	submitReleaseCandidateReview,
} from "@/api/modelSpecApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { DeliveryContainer } from "./DeliveryContainer";
import { IN_FLIGHT_REFRESH_MS } from "./ModelBuildProgressNotice";
import { CHECK_CATEGORY_LABELS, ModelCheckSummary } from "./ModelCheckSummary";
import { ModelCurrentProgressBadge, ModelCurrentProgressSummary } from "./ModelCurrentProgressBadge";
import { Button, RequestState } from "./PrototypePrimitives";
import { RELEASE_ACTION_LABELS } from "./releaseActions";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const MAX_MODELS = 100;
/** Models that wait for ODS data change slowly; the page looks again less often. */
const WAITING_REFRESH_MS = 30000;

export type ReleaseStep = "check" | "build" | "publish";

const STEPS: { key: ReleaseStep; label: string }[] = [
	{ key: "check", label: "检查" },
	{ key: "build", label: "构建" },
	{ key: "publish", label: "发布" },
];

export const STRUCTURE_LABELS: Record<ReleaseProgressStructureState, string> = {
	NONE: "未建",
	BUILDING: "建表中",
	READY: "已就绪",
	FAILED: "建表失败",
};

export const DATA_LABELS: Record<ReleaseProgressDataState, string> = {
	NONE: "未试算",
	QUEUED: "排队试算",
	WAITING_DATA: "等待接入数据",
	TRIAL_RUNNING: "试算中",
	TRIAL_BUILT: "已试算，待质量检查",
	TRIAL_FAILED: "试算未通过",
	TRIAL_PASSED: "试算通过",
	REVIEWING: "评审中",
	PUBLISHING: "发布中",
	PUBLISHED: "已发布",
	OUTDATED: "模型已修改，待重新构建",
};

const RUNNING_DATA = new Set<ReleaseProgressDataState>(["QUEUED", "TRIAL_RUNNING", "PUBLISHING"]);
const BUILD_STEP_DATA = new Set<ReleaseProgressDataState>([
	"NONE",
	"QUEUED",
	"WAITING_DATA",
	"TRIAL_RUNNING",
	"TRIAL_BUILT",
	"TRIAL_FAILED",
	"OUTDATED",
]);

const canonical = (model: ModelSpecView) => model.compatibilityMode === "CANONICAL" && model.contractVersion === 2;

/** Why the selection cannot go through the release flow, or "" when it can. */
export function releaseSelectionProblem(models: ModelSpecView[]): string {
	if (!models.length) return "请至少选择一个模型。";
	if (models.length > MAX_MODELS) return `一次最多构建 ${MAX_MODELS} 个模型。`;
	if (models.some((model) => !canonical(model))) return "历史只读模型不能进入发布与构建链路。";
	if (models.some((model) => !model.planId)) return "所选模型尚未归属建模规划，不能启动构建。";
	if (new Set(models.map((model) => model.planId)).size !== 1) return "批量构建只能选择同一规划下的模型。";
	return "";
}

/** The step the page opens at: the first one that still needs the user. */
export function currentStep(progress: ReleaseProgress | null, check: ModelCheckResult | null): ReleaseStep {
	if (check && !check.canBuild) return "check";
	if (!progress) return "check";
	const action = progress.primary.action;
	if (action === "BUILD" || action === "RETRY_BUILD" || action === "RUN_QUALITY") return "build";
	if (
		progress.models.some(
			(row) => row.structure === "BUILDING" || row.structure === "FAILED" || BUILD_STEP_DATA.has(row.data),
		)
	) {
		return "build";
	}
	return "publish";
}

const dataText = (row: ReleaseProgressModel) =>
	row.data === "WAITING_DATA" && row.waitingFor.length
		? `等待 ${row.waitingFor.join("、")} 接入数据`
		: DATA_LABELS[row.data];

/** How soon to read the progress again: often while something runs, slowly while models wait for data, else never. */
export const progressRefreshDelay = (progress: Pick<ReleaseProgress, "models"> | null) => {
	if (!progress) return 0;
	if (
		progress.models.some(
			(row) => row.structure === "BUILDING" || RUNNING_DATA.has(row.data) || row.progress?.state === "PROCESSING",
		)
	)
		return IN_FLIGHT_REFRESH_MS;
	if (progress.models.some((row) => row.data === "WAITING_DATA" || row.progress?.state === "NOT_READY"))
		return WAITING_REFRESH_MS;
	return 0;
};

type MoreAction = { key: string; label: string; danger?: boolean; confirm?: string; run: () => Promise<unknown> };

/**
 * Check, build and publish in one dialog. Every selected model shows whether its table exists and whether it has been
 * calculated with real data; the one primary button comes from the server, and rare actions sit under "更多".
 */
export function ModelReleaseProgressDialog({
	models,
	canMaintain,
	mode = "build",
	onClose,
	onChanged,
	initialEnvironment = "dev",
	onEnvironmentChange,
}: {
	models: ModelSpecView[];
	canMaintain: boolean;
	mode?: "build" | "release";
	onClose: () => void;
	onChanged?: () => void;
	initialEnvironment?: string;
	onEnvironmentChange?: (environment: string) => void;
}) {
	const selection = useMemo(() => Array.from(new Map(models.map((model) => [model.id, model])).values()), [models]);
	const selectionProblem = releaseSelectionProblem(selection);
	const planId = selectionProblem ? "" : selection[0]?.planId || "";
	const modelIds = useMemo(() => selection.map((model) => model.id), [selection]);
	const selectionKey = selection.map((model) => `${model.id}:${model.revision}`).join(",");
	const [environment, setEnvironment] = useState(initialEnvironment);
	const [progress, setProgress] = useState<ReleaseProgress | null>(null);
	const [loadState, setLoadState] = useState<"loading" | "ready" | "error">("loading");
	const [check, setCheck] = useState<ModelCheckResult | null>(null);
	const [checkState, setCheckState] = useState<"idle" | "loading" | "ready" | "error">("idle");
	const [checkFailure, setCheckFailure] = useState("");
	const [busy, setBusy] = useState("");
	const [failure, setFailure] = useState("");
	const [notice, setNotice] = useState("");
	const [reason, setReason] = useState(mode === "release" ? "从模型工作台发布" : "从模型工作台构建");
	const [chosenStep, setChosenStep] = useState<ReleaseStep | null>(null);
	const [reviewSelection, setReviewSelection] = useState<{ key: string; excluded: string[] }>({
		key: "",
		excluded: [],
	});
	/** Counts finished background reads, so a failed read still schedules the next one. */
	const [pollTick, setPollTick] = useState(0);
	const buildIntent = useRef<{ signature: string; key: string } | null>(null);
	const progressSequence = useRef(0);
	const checkSequence = useRef(0);

	const loadProgress = useCallback(
		async (options?: { silent?: boolean }) => {
			if (!planId) return null;
			const sequence = ++progressSequence.current;
			if (!options?.silent) setLoadState("loading");
			try {
				const next = await getReleaseProgress(planId, { environment, modelSpecIds: modelIds });
				if (sequence !== progressSequence.current) return null;
				setProgress(next);
				setLoadState("ready");
				return next;
			} catch (error) {
				if (sequence !== progressSequence.current) return null;
				if (!options?.silent) {
					setLoadState("error");
					setFailure(normalizeModelingRequestFailure(error, "进度读取失败。").message);
				}
				return null;
			}
		},
		[planId, environment, modelIds],
	);

	const runCheck = useCallback(async () => {
		if (!planId || !canMaintain) return null;
		const sequence = ++checkSequence.current;
		setCheckState("loading");
		setCheckFailure("");
		try {
			const checked = await checkModels(planId, { environment, modelSpecIds: modelIds });
			if (sequence !== checkSequence.current) return null;
			setCheck(checked);
			setCheckState("ready");
			return checked;
		} catch (error) {
			if (sequence !== checkSequence.current) return null;
			setCheck(null);
			setCheckState("error");
			setCheckFailure(normalizeModelingRequestFailure(error, "检查失败。").message);
			return null;
		}
	}, [planId, canMaintain, environment, modelIds]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: selectionKey resets the dialog when the models change.
	useEffect(() => {
		setProgress(null);
		setCheck(null);
		setChosenStep(null);
		setFailure("");
		setNotice("");
		buildIntent.current = null;
		void loadProgress();
		void runCheck();
		return () => {
			progressSequence.current++;
			checkSequence.current++;
		};
	}, [loadProgress, runCheck, selectionKey]);

	const refreshAfter = progressRefreshDelay(progress);
	// biome-ignore lint/correctness/useExhaustiveDependencies: pollTick re-arms the timer after every background read.
	useEffect(() => {
		if (!refreshAfter || busy) return;
		const timer = setTimeout(
			() => void loadProgress({ silent: true }).then(() => setPollTick((tick) => tick + 1)),
			refreshAfter,
		);
		return () => clearTimeout(timer);
	}, [refreshAfter, busy, loadProgress, pollTick]);

	const step = chosenStep ?? currentStep(progress, check);
	const primary = progress?.primary || null;
	const candidatesById = useMemo(
		() => new Map((progress?.candidates || []).map((candidate) => [candidate.id, candidate])),
		[progress],
	);
	const primaryCandidate = primary?.candidateId ? candidatesById.get(primary.candidateId) || null : null;
	const reviewKey = primaryCandidate ? `${environment}:${primaryCandidate.id}:${primaryCandidate.version}` : "";
	const reviewExcluded = reviewSelection.key === reviewKey ? reviewSelection.excluded : [];
	const canChooseReviewScope = Boolean(
		primary?.action === "APPROVE" &&
			primaryCandidate?.reviewRequired &&
			primaryCandidate.allowedActions.includes("APPROVE") &&
			primaryCandidate.modelSpecIds.length > 1,
	);
	const outOfScopeCandidateIds = new Set(
		(progress?.candidates || [])
			.filter((candidate) => candidate.modelSpecIds.some((id) => !modelIds.includes(id)))
			.map((candidate) => candidate.id),
	);
	const scopeProblem = outOfScopeCandidateIds.size ? "发布单还包含未选中的模型，请选中该发布单的全部模型后操作。" : "";
	const firstCheckProblem = check
		? [
				...check.general,
				...check.models.flatMap((model) =>
					model.issues.map((issue) => ({ ...issue, message: `${model.modelName}：${issue.message}` })),
				),
			].find((issue) => issue.blocking)
		: undefined;

	// The server's summary already ends with its hint; this line only carries what the page itself found.
	let primaryBlocker = "";
	if (primaryCandidate && outOfScopeCandidateIds.has(primaryCandidate.id)) primaryBlocker = scopeProblem;
	else if (canChooseReviewScope && reviewExcluded.length >= (primaryCandidate?.modelSpecIds.length || 0)) {
		primaryBlocker = "请至少保留一个模型发布。";
	} else if (primary?.action === "BUILD") {
		if (!canMaintain) primaryBlocker = "需要模型维护权限才能构建";
		else if (checkState === "loading") primaryBlocker = "正在检查";
		else if (checkState === "error") primaryBlocker = checkFailure || "检查失败，请重新检查";
		else if (firstCheckProblem)
			primaryBlocker = `请先处理检查问题（${CHECK_CATEGORY_LABELS[firstCheckProblem.category]}）：${firstCheckProblem.message}`;
	}
	const primaryEnabled = Boolean(
		primary && primary.action !== "NONE" && !primaryBlocker && !busy && loadState === "ready",
	);

	const finish = async (message: string) => {
		setNotice(message);
		setChosenStep(null);
		await loadProgress({ silent: true });
		onChanged?.();
	};

	const runPrimary = async () => {
		if (!primary || !primaryEnabled || !planId) return;
		setBusy("primary");
		setFailure("");
		setNotice("");
		const note = reason.trim() || "从模型工作台发布";
		try {
			if (primary.action === "BUILD") {
				const signature = JSON.stringify([environment, modelIds]);
				if (buildIntent.current?.signature !== signature) buildIntent.current = { signature, key: crypto.randomUUID() };
				const result = await startReleaseProgressBuild(planId, buildIntent.current.key, {
					environment,
					modelSpecIds: modelIds,
				});
				buildIntent.current = null;
				setProgress(result.progress);
				setChosenStep(null);
				setNotice(
					result.started
						? "已开始构建：先建表，ODS 有数据的模型接着试算，其余等数据到了自动试算。"
						: "构建已在进行中。",
				);
				onChanged?.();
				return;
			}
			if (primary.action === "PUBLISH" || primary.action === "RETRY_PUBLICATION") {
				// The server publishes every ready release in upstream-first order and stops at the first failure.
				const result = await publishReleaseProgress(planId, crypto.randomUUID(), {
					environment,
					modelSpecIds: modelIds,
					reason: note,
				});
				setProgress(result.progress);
				setChosenStep(null);
				const names = result.published.flatMap((step) => step.modelNames);
				if (names.length) setNotice(`已按顺序发布：${names.join(" → ")}。`);
				if (result.failure) setFailure(result.failure);
				onChanged?.();
				return;
			}
			if (!primaryCandidate) throw new Error("发布单已变化，请刷新后重试。");
			const cas = { id: primaryCandidate.id, version: primaryCandidate.version };
			const key = crypto.randomUUID();
			if (primary.action === "RETRY_BUILD") await retryReleaseCandidate(planId, cas, key, note);
			else if (primary.action === "RUN_QUALITY" && primaryCandidate.origin === "SINGLE_MODEL_INTENT")
				await startModelPublicationIntent(primaryCandidate.modelSpecIds[0], cas, key, note);
			else if (primary.action === "RUN_QUALITY") await runReleaseCandidateQuality(planId, cas, key, note);
			else if (primary.action === "SUBMIT_REVIEW") await submitReleaseCandidateReview(planId, cas, key, note);
			else if (primary.action === "APPROVE") {
				if (reviewExcluded.length) await approveReleaseCandidateReview(planId, cas, key, note, reviewExcluded);
				else await approveReleaseCandidateReview(planId, cas, key, note);
			}
			await finish(primary.action === "APPROVE" ? "审核已提交，发布结果以最新进度为准。" : `${primary.label}已提交。`);
		} catch (error) {
			const normalized = normalizeModelingRequestFailure(error, `${primary.label}未能完成。`);
			setFailure(
				normalized.code === "MODEL_RELEASE_CANDIDATE_VERSION_CONFLICT"
					? "发布单状态已发生变化，页面已刷新，请确认后重试。"
					: normalized.message,
			);
			await loadProgress({ silent: true });
		} finally {
			setBusy("");
		}
	};

	const modelName = (id: string) =>
		progress?.models.find((row) => row.modelSpecId === id)?.modelName ||
		selection.find((model) => model.id === id)?.name ||
		id;

	const waitingIds = (progress?.models || [])
		.filter((row) => row.data === "WAITING_DATA" || row.data === "QUEUED")
		.map((row) => row.modelSpecId);
	const moreActions: MoreAction[] = [];
	if (canMaintain) moreActions.push({ key: "check", label: "重新检查", run: runCheck });
	moreActions.push({ key: "refresh", label: "刷新状态", run: () => loadProgress() });
	if (canMaintain && waitingIds.length) {
		moreActions.push({
			key: "cancel-waits",
			label: `取消等待（${waitingIds.length} 个模型）`,
			run: async () => {
				const { cancelled } = await cancelBuildWaits(planId, { environment, modelSpecIds: waitingIds });
				await finish(
					`已取消 ${cancelled} 个模型的等待。${cancelled < waitingIds.length ? "其余模型状态已变化，请查看最新进度。" : ""}`,
				);
			},
		});
	}
	for (const candidate of progress?.candidates || []) {
		if (outOfScopeCandidateIds.has(candidate.id)) continue;
		const cas = { id: candidate.id, version: candidate.version };
		const names = candidate.modelSpecIds.map(modelName);
		const summary = names.length === 1 ? names[0] : `${names[0]}等 ${names.length} 个模型`;
		const name = `${summary} · 发布单 v${candidate.version}`;
		const scope = `模型：${names.join("、")}。执行环境：${environment}。`;
		const reasonText = reason.trim() || "从模型工作台处理";
		if (candidate.allowedActions.includes("ABANDON_BUILD")) {
			moreActions.push({
				key: `abandon:${candidate.id}`,
				label: `放弃构建（${name}）`,
				confirm: `${name}。${scope}放弃后这次构建记为失败，可以重新构建。确定放弃吗？`,
				run: async () => {
					await abandonReleaseCandidateBuild(planId, cas, crypto.randomUUID(), reasonText);
					await finish("已放弃这次构建。");
				},
			});
		}
		if (candidate.allowedActions.includes("REJECT")) {
			moreActions.push({
				key: `reject:${candidate.id}`,
				label: `驳回（${name}）`,
				danger: true,
				confirm: `${name}。${scope}驳回后需要重新构建才能再次发布。确定驳回吗？`,
				run: async () => {
					await rejectReleaseCandidateReview(planId, cas, crypto.randomUUID(), reasonText);
					await finish("已驳回。");
				},
			});
		}
		if (candidate.allowedActions.includes("CANCEL_CANDIDATE")) {
			moreActions.push({
				key: `cancel:${candidate.id}`,
				label: `${RELEASE_ACTION_LABELS.CANCEL_CANDIDATE}（${name}）`,
				danger: true,
				confirm: `${name}。${scope}取消后这个发布单不再继续，已建的表和数据保留。确定取消吗？`,
				run: async () => {
					await cancelReleaseCandidate(planId, cas, crypto.randomUUID(), reasonText);
					await finish(`${name}已取消。`);
				},
			});
		}
		if (candidate.allowedActions.includes("ROLLBACK")) {
			moreActions.push({
				key: `rollback:${candidate.id}`,
				label: `${RELEASE_ACTION_LABELS.ROLLBACK}（${name}）`,
				danger: true,
				confirm: `${name}。${scope}回滚会撤下这个已发布版本。确定回滚吗？`,
				run: async () => {
					await rollbackReleaseCandidate(planId, cas, crypto.randomUUID(), reasonText);
					await finish(`${name}已回滚。`);
				},
			});
		}
	}

	const runMore = async (action: MoreAction) => {
		if (busy) return;
		if (action.confirm && !window.confirm(action.confirm)) return;
		setBusy(action.key);
		setFailure("");
		setNotice("");
		try {
			await action.run();
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, `${action.label}未能完成。`).message);
			await loadProgress({ silent: true });
		} finally {
			setBusy("");
		}
	};

	const schedulePath = planId
		? `/ops/instances?tab=schedule&planId=${encodeURIComponent(planId)}`
		: "/ops/instances?tab=schedule";
	const allPublished = Boolean(progress?.models.length && progress.models.every((row) => row.data === "PUBLISHED"));
	const title =
		mode === "release" ? (selection.length > 1 ? "批量发布" : "发布") : selection.length > 1 ? "批量构建" : "构建";

	if (selectionProblem) {
		return (
			<DeliveryContainer embedded={false} onClose={onClose} title={title}>
				<RequestState description={selectionProblem} kind="empty" title="当前选择不可构建" />
			</DeliveryContainer>
		);
	}

	return (
		<DeliveryContainer embedded={false} onClose={onClose} title={title}>
			<section className="dmx-release-progress">
				{!canMaintain ? (
					<p className="dmx-capability-note">当前账号不能维护这些模型；可查看进度，并按当前发布职责处理发布单。</p>
				) : null}
				<label>
					<span>执行环境</span>
					<select
						disabled={Boolean(busy)}
						onChange={(event) => {
							setEnvironment(event.target.value);
							onEnvironmentChange?.(event.target.value);
						}}
						value={environment}
					>
						<option value="dev">开发环境</option>
						<option value="test">测试环境</option>
						<option value="prod">生产环境</option>
					</select>
				</label>
				<ol aria-label="发布步骤" className="dmx-release-steps">
					{STEPS.map((item, index) => (
						<li key={item.key}>
							<button
								aria-current={step === item.key ? "step" : undefined}
								className={step === item.key ? "dmx-release-step is-current" : "dmx-release-step"}
								onClick={() => setChosenStep(item.key)}
								type="button"
							>
								{index + 1}. {item.label}
							</button>
						</li>
					))}
				</ol>
				{failure ? (
					<div className="dmx-inline-error" role="alert">
						{failure}
					</div>
				) : null}
				{notice ? <output className="dmx-capability-note">{notice}</output> : null}

				{step === "check" ? (
					<section aria-label="检查">
						{!canMaintain ? (
							<p className="dmx-capability-note">检查由模型维护人执行。</p>
						) : checkState === "loading" ? (
							<p className="dmx-capability-note">正在检查…</p>
						) : checkState === "error" ? (
							<div className="dmx-inline-error" role="alert">
								{checkFailure}
							</div>
						) : check ? (
							<>
								<ModelCheckSummary check={check} />
								<CompactTable<ModelCheckResult["models"][number]>
									columns={[
										{ title: "模型", dataIndex: "modelName" },
										{ title: "目标表", dataIndex: "targetTable", render: (value: string | null) => value || "—" },
										{
											title: "表的处理",
											dataIndex: "targetAction",
											render: (value: string | null) => TARGET_ACTION_LABELS[value || ""] || "—",
										},
									]}
									dataSource={check.models}
									pagination={false}
									rowKey="modelSpecId"
								/>
							</>
						) : null}
					</section>
				) : null}

				{step === "build" ? (
					<section aria-label="构建">
						{loadState === "loading" && !progress ? <p className="dmx-capability-note">正在读取进度…</p> : null}
						{progress ? (
							<CompactTable<ReleaseProgressModel>
								columns={[
									{
										title: "模型",
										dataIndex: "modelName",
										render: (value: string, row) => `${value} · r${row.revision}`,
									},
									{
										title: "表结构",
										dataIndex: "structure",
										render: (value: ReleaseProgressStructureState) => STRUCTURE_LABELS[value],
									},
									{
										title: "当前状态",
										dataIndex: "data",
										render: (_: unknown, row) => (
											<div>
												<ModelCurrentProgressBadge progress={row.progress} />
												<details>
													<summary>构建明细</summary>
													{dataText(row)}
												</details>
											</div>
										),
									},
									{ title: "说明", dataIndex: "note", render: (value: string | null) => value || "" },
								]}
								dataSource={progress.models}
								pagination={false}
								rowKey="modelSpecId"
							/>
						) : null}
					</section>
				) : null}

				{step === "publish" ? (
					<section aria-label="发布">
						<label>
							<span>版本说明</span>
							<input onChange={(event) => setReason(event.target.value)} value={reason} />
						</label>
						{progress?.candidates.length ? (
							<ul className="dmx-release-candidates">
								{progress.candidates.map((candidate: ReleaseProgressCandidate) => (
									<li key={candidate.id}>
										发布单 v{candidate.version} ·{" "}
										{candidate.reviewRequired === false && candidate.status === "REVIEW_PENDING"
											? "待发布"
											: candidate.status === "APPROVED"
												? "已审核，待发布"
												: statusLabel(candidate.status)}
										：{candidate.modelSpecIds.map(modelName).join("、")}
										{candidate.waitingUpstreams?.length
											? `（需先发布上游：${candidate.waitingUpstreams.map((upstream) => upstream.name).join("、")}）`
											: null}
									</li>
								))}
							</ul>
						) : (
							<p className="dmx-capability-note">还没有可发布的模型：模型试算通过后才能发布。</p>
						)}
						{canChooseReviewScope && !scopeProblem ? (
							<fieldset disabled={Boolean(busy)}>
								<legend>本次不发布的模型</legend>
								<p>勾选本次不发布的模型，依赖范围由平台核验。</p>
								{progress?.models
									.filter((row) => primaryCandidate?.modelSpecIds.includes(row.modelSpecId))
									.map((row) => (
										<label key={row.modelSpecId}>
											<input
												type="checkbox"
												aria-label={`本次不发布 ${row.modelName}`}
												checked={reviewExcluded.includes(row.modelSpecId)}
												onChange={(event) =>
													setReviewSelection({
														key: reviewKey,
														excluded: event.target.checked
															? [...reviewExcluded, row.modelSpecId]
															: reviewExcluded.filter((id) => id !== row.modelSpecId),
													})
												}
											/>
											{row.modelName}
										</label>
									))}
							</fieldset>
						) : null}
						{allPublished ? (
							<p className="dmx-capability-note">
								已发布的版本按调度运行，运行和部署修复请到 <Link to={schedulePath}>运维中心 › 调度计划</Link>。
							</p>
						) : null}
					</section>
				) : null}

				<footer className="dmx-release-footer">
					<div className="dmx-capability-note" aria-live="polite">
						{progress ? (
							<>
								<ModelCurrentProgressSummary progress={progress.models.map((row) => row.progress)} />
								<details>
									<summary>流程明细</summary>
									{progress.summary}
								</details>
							</>
						) : loadState === "loading" ? (
							"正在读取进度…"
						) : (
							""
						)}
					</div>
					{primaryBlocker || scopeProblem ? <p className="dmx-release-hint">{primaryBlocker || scopeProblem}</p> : null}
					<div className="dmx-dialog-actions">
						<Button onClick={onClose}>关闭</Button>
						<details className="dmx-more-actions">
							<summary>更多</summary>
							<div role="menu">
								{moreActions.map((action) => (
									<Button
										danger={action.danger}
										disabled={
											Boolean(busy) || (loadState !== "ready" && action.key !== "check" && action.key !== "refresh")
										}
										key={action.key}
										onClick={() => void runMore(action)}
										role="menuitem"
									>
										{busy === action.key ? "处理中…" : action.label}
									</Button>
								))}
							</div>
						</details>
						<Button
							disabled={!primaryEnabled}
							onClick={() => void runPrimary()}
							primary
							title={primaryBlocker || primary?.hint || undefined}
						>
							{busy === "primary" ? "处理中…" : primary?.label || "读取中…"}
						</Button>
					</div>
				</footer>
			</section>
		</DeliveryContainer>
	);
}

const TARGET_ACTION_LABELS: Record<string, string> = {
	PREPARE_ODS: "平台准备贴源表",
	CREATE: "新建",
	REBUILD: "现有表需核对，保留数据",
	KEEP: "已存在，保留",
};
