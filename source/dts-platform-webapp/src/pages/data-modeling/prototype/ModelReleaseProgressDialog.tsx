import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	getReleaseProgress,
	type ReleaseProgress,
	type ReleaseProgressStructureState,
	startReleaseProgressBuild,
} from "@/api/modelReleaseProgressApi";
import { checkModels, type ModelCheckResult } from "@/api/modelSpecApi";
import type { OdsPreparation } from "@/api/odsPreparationApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { DeliveryContainer } from "./DeliveryContainer";
import { IN_FLIGHT_REFRESH_MS } from "./ModelBuildProgressNotice";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { ModelModuleFactsPanel } from "./ModelModuleFactsPanel";
import { BuildRecomputePreviewAction, buildRunBlocker } from "./ModelRecomputePreviewAction";
import { ModelTaskSyncAction } from "./ModelTaskSyncAction";
import { ModelWorkbenchPrimaryActions } from "./ModelWorkbenchHeader";
import { OdsHistoricalDataConfirmation } from "./OdsHistoricalDataConfirmation";
import { Button, RequestState } from "./PrototypePrimitives";
import { SuggestedIngestionActionButton } from "./SuggestedIngestionActionButton";
import {
	normalizeModelingRequestFailure,
	type SuggestedIngestionAction,
} from "./services/planningProjectionService";

export const STRUCTURE_LABELS: Record<ReleaseProgressStructureState, string> = {
	NONE: "未建",
	BUILDING: "建表中",
	READY: "已就绪",
	FAILED: "建表失败",
};
export function releaseSelectionProblem(models: ModelSpecView[]): string {
	if (!models.length) return "请至少选择一个模型。";
	if (models.length > 100) return "一次最多构建 100 个模型。";
	if (models.some((model) => model.compatibilityMode !== "CANONICAL" || model.contractVersion !== 2))
		return "历史只读模型不能进入发布与构建链路。";
	if (models.some((model) => !model.planId)) return "所选模型尚未归属建模规划，不能启动构建。";
	if (new Set(models.map((model) => model.planId)).size !== 1) return "批量构建只能选择同一规划下的模型。";
	return "";
}
export const progressRefreshDelay = (progress: Pick<ReleaseProgress, "models"> | null) =>
	progress?.models.some((row) => row.progress?.state === "PROCESSING") ? IN_FLIGHT_REFRESH_MS : 0;

function readOnlyOdsIssues(check: ModelCheckResult | null, selected: string[]) {
	const rows: OdsPreparation[] = [];
	for (const row of check?.plan?.odsPreparation || []) {
		if (!selected.includes(row.modelSpecId)) continue;
		const nonOwnershipBlockers = (row.blockers || []).filter((code) => code !== "ODS_TARGET_OWNERSHIP_REQUIRED");
		if (nonOwnershipBlockers.length > 0) {
			rows.push({ ...row, blockers: nonOwnershipBlockers });
		}
	}
	return rows;
}

function skippedWithDependents(check: ModelCheckResult | null, selected: string[]) {
	const skipped = new Set(selected);
	let size;
	do {
		size = skipped.size;
		for (const model of check?.models || []) {
			if (model.upstreamModelIds?.some((id) => skipped.has(id))) skipped.add(model.modelSpecId);
		}
	} while (skipped.size > size);
	return skipped;
}

const PREVIEW_LIMIT = 5;
const BUILD_DIALOG_CHILD_Z_INDEX = 1101; // The structure-build dialog backdrop uses 1100.

function formatModelPreview(names: string[], limit = PREVIEW_LIMIT) {
	const unique = [...new Set(names.filter(Boolean))];
	if (unique.length <= limit) return unique.join("、");
	return `${unique.slice(0, limit).join("、")} 等 ${unique.length} 个`;
}

export function summarizeBuildNotice(
	started: boolean,
	targets: Array<{ modelSpecId?: string; modelName: string; action: string; reason?: string | null }> | undefined,
	resolveName: (target: { modelSpecId?: string; modelName: string }) => string,
	resolveSkipReason: (target: { modelSpecId?: string; reason?: string | null }) => string,
): string {
	const parts: string[] = [
		started ? "表结构构建请求已提交。数据计算需另行确认运行计划。" : "本次无需构建表结构。",
	];
	const allTargets = targets || [];
	const keptNames = allTargets.filter((target) => target.action === "KEEP").map(resolveName);
	if (keptNames.length === 1) {
		parts.push(`${keptNames[0]} 已复用，保留现有数据。`);
	} else if (keptNames.length > 1) {
		parts.push(`共 ${keptNames.length} 个模型已复用，保留现有数据（${formatModelPreview(keptNames)}）。`);
	}
	const skippedByReason = new Map<string, string[]>();
	for (const target of allTargets) {
		if (target.action !== "SKIPPED") continue;
		const reason = resolveSkipReason(target) || "已跳过";
		const list = skippedByReason.get(reason) || [];
		list.push(resolveName(target));
		skippedByReason.set(reason, list);
	}
	for (const [reason, names] of skippedByReason) {
		if (names.length === 1) {
			parts.push(`${names[0]} 已跳过，${reason}`);
		} else {
			parts.push(`共 ${names.length} 个模型已跳过（${reason}：${formatModelPreview(names)}）。`);
		}
	}
	return parts.join(" ");
}
type Props = {
	models: ModelSpecView[];
	canMaintain: boolean;
	embedded?: boolean;
	onClose: () => void;
	onChanged?: () => void;
	initialEnvironment?: string;
	onEnvironmentChange?: (environment: string) => void;
};

/** One shared structure workflow. Data execution always starts from an explicit task run plan. */
export function ModelReleaseProgressDialog({
	models,
	canMaintain,
	embedded = false,
	onClose,
	onChanged,
	initialEnvironment = "dev",
	onEnvironmentChange,
}: Props) {
	const selection = useMemo(() => [...new Map(models.map((model) => [model.id, model])).values()], [models]);
	const problem = releaseSelectionProblem(selection);
	const planId = problem ? "" : selection[0].planId!;
	const ids = useMemo(() => selection.map((model) => model.id), [selection]);
	const [scopeIds, setScopeIds] = useState<string[] | null>(null);
	const requestedIds = scopeIds ?? ids;
	const [environment, setEnvironment] = useState(initialEnvironment);
	const [progress, setProgress] = useState<ReleaseProgress | null>(null);
	const [check, setCheck] = useState<ModelCheckResult | null>(null);
	const [includeMissingUpstreams, setIncludeMissingUpstreams] = useState(false);
	const [confirmedTables, setConfirmedTables] = useState<Record<string, string>>({});
	const [confirmedRecreates, setConfirmedRecreates] = useState<Record<string, string>>({});
	const [skippedIds, setSkippedIds] = useState<string[]>([]);
	const skipped = skippedWithDependents(check, skippedIds);
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [failureAction, setFailureAction] = useState<SuggestedIngestionAction | null>(null);
	const [notice, setNotice] = useState("");
	const [syncedTask, setSyncedTask] = useState<{ environment: string; bindingId: string }>();
	const [pollTick, setPollTick] = useState(0);
	const epoch = useRef(0);
	const intent = useRef<string | null>(null);
	const resetCheck = useCallback(() => {
		setCheck(null);
		setSkippedIds([]);
		setConfirmedTables({});
		setConfirmedRecreates({});
		setFailure("");
		setFailureAction(null);
		setNotice("");
		intent.current = null;
	}, []);
	const load = useCallback(async () => {
		if (!planId) return;
		const request = ++epoch.current;
		setLoading(true);
		setFailure("");
		setFailureAction(null);
		try {
			const result = await getReleaseProgress(planId, { environment, modelSpecIds: ids });
			if (request === epoch.current) setProgress(result);
		} catch (error) {
			if (request === epoch.current) {
				setProgress(null);
				const normalized = normalizeModelingRequestFailure(error, "构建进度读取失败。");
				setFailure(normalized.message);
				setFailureAction(normalized.suggestedIngestionAction ?? null);
			}
		} finally {
			if (request === epoch.current) setLoading(false);
		}
	}, [planId, environment, ids]);
	useEffect(() => {
		setProgress(null);
		setScopeIds(null);
		resetCheck();
		void load();
		return () => {
			epoch.current++;
		};
	}, [load, resetCheck]);
	const refreshAfter = progressRefreshDelay(progress);
	useEffect(() => {
		if (!refreshAfter || busy) return;
		const timer = setTimeout(() => void load().then(() => setPollTick((tick) => tick + 1)), refreshAfter);
		return () => clearTimeout(timer);
	}, [refreshAfter, busy, load, pollTick]);
	const runCheck = async (prior = check, withUpstreams = includeMissingUpstreams) => {
		setBusy(true);
		setFailure("");
		setFailureAction(null);
		try {
			const updated = await checkModels(planId, {
				environment,
				modelSpecIds: requestedIds,
				...(withUpstreams ? { strategy: "WITH_MISSING_UPSTREAMS" as const } : {}),
			});
			const priorModels = new Map(prior?.models.map((row) => [row.modelSpecId, row]));
			const revised = new Set(
				updated.models
					.filter((row) => {
						const before = priorModels.get(row.modelSpecId);
						return (
							before &&
							(before.revision !== row.revision || before.implementationRevision !== row.implementationRevision)
						);
					})
					.map((row) => row.modelSpecId),
			);
			setConfirmedTables((old) =>
				Object.fromEntries(
					updated.models
						.filter(
							(model) =>
								!revised.has(model.modelSpecId) &&
								model.reuseTarget &&
								old[model.modelSpecId] === model.reuseTarget.baseline,
						)
						.map((model) => [model.modelSpecId, old[model.modelSpecId]]),
				),
			);
			setConfirmedRecreates((old) =>
				Object.fromEntries(
					updated.models
						.filter(
							(model) =>
								!revised.has(model.modelSpecId) &&
								model.recreateTarget &&
								old[model.modelSpecId] === model.recreateTarget.baseline,
						)
						.map((model) => [model.modelSpecId, old[model.modelSpecId]]),
				),
			);
			setCheck(updated);
			return updated;
		} catch (error) {
			setCheck(null);
			const normalized = normalizeModelingRequestFailure(error, "结构检查失败。");
			setFailure(normalized.message);
			setFailureAction(normalized.suggestedIngestionAction ?? null);
		} finally {
			setBusy(false);
		}
	};
	const build = async () => {
		setBusy(true);
		setFailure("");
		setFailureAction(null);
		setNotice("");
		intent.current ??= crypto.randomUUID();
		let accepted = false;
		const snapshot = check;
		try {
			if (!snapshot) {
				if (await runCheck()) setNotice("请核对预检结果，再确认构建或跳过相应模型。");
				return;
			}
			const blocked = snapshot.models.filter((model) =>
				!skipped.has(model.modelSpecId) && model.targetAction === "REBUILD" && !model.reuseTarget && !model.recreateTarget,
			);
			if (blocked.length) {
				setFailure("还有 " + blocked.length + " 个目标无法按当前模型构建（" +
					formatModelPreview(blocked.map((model) => model.targetTable || model.modelName)) +
					"）。请核对检查结果后重新预检，或跳过相应模型。");
				return;
			}
			const reuseTargets = [];
			const recreateTargets = [];
			const unconfirmedTargets: Array<{ fullName: string; reuse: boolean; archive: boolean }> = [];
			for (const model of snapshot.models) {
				if (skipped.has(model.modelSpecId)) continue;
				const reuse = model.reuseTarget;
				const recreate = model.recreateTarget;
				if (!reuse && !recreate) continue;
				if (reuse && confirmedTables[model.modelSpecId] === reuse.baseline) {
					reuseTargets.push({ modelSpecId: model.modelSpecId, baseline: reuse.baseline });
					continue;
				}
				if (recreate && confirmedRecreates[model.modelSpecId] === recreate.baseline) {
					recreateTargets.push({
						modelSpecId: model.modelSpecId,
						baseline: recreate.baseline,
						...(recreate.mode === "ARCHIVE_FOR_VIEW"
							? { confirmArchiveForView: true as const }
							: { confirmEmptyRebuild: true as const }),
					});
					continue;
				}
				const target = reuse || recreate!;
				unconfirmedTargets.push({
					fullName: [target.databaseName, target.schemaName, target.tableName].join("."),
					reuse: Boolean(reuse),
					archive: recreate?.mode === "ARCHIVE_FOR_VIEW",
				});
			}
			if (unconfirmedTargets.length === 1) {
				const first = unconfirmedTargets[0];
				setFailure(
					first.archive ? "请先确认归档 " + first.fullName + " 并创建同名视图，或跳过该模型。" : first.reuse
						? "请先确认是否复用 " + first.fullName + " 并保留数据。"
						: "请逐表确认按新模型重建 " + first.fullName + "（将清空旧派生数据），或跳过该模型。",
				);
				return;
			}
			if (unconfirmedTargets.length > 1) {
				setFailure(
					"还有 " +
						unconfirmedTargets.length +
						" 张已有派生表未确认处理方式（如 " +
						formatModelPreview(
							unconfirmedTargets.map((item) => item.fullName),
							3,
						) +
						"）。可复用的表可一键确认，其余表请逐表确认或跳过。",
				);
				return;
			}
			const result = await startReleaseProgressBuild(planId, intent.current, {
				environment,
				modelSpecIds: requestedIds,
				...(includeMissingUpstreams ? { strategy: "WITH_MISSING_UPSTREAMS" as const } : {}),
				expectedVersions: snapshot.models.map(({ modelSpecId, revision, implementationRevision }) => ({
					modelSpecId,
					revision,
					implementationRevision,
				})),
				...(skipped.size ? { skippedModelIds: [...skipped] } : {}),
				...(reuseTargets.length ? { reuseTargets } : {}),
				...(recreateTargets.length ? { recreateTargets } : {}),
			});
			accepted = true;
			setCheck(null);
			if (scopeIds) await load();
			else setProgress(result.progress);
			intent.current = null;
			setNotice(
				summarizeBuildNotice(
					Boolean(result.started),
					result.structureBuild?.targets,
					(target) =>
						snapshot.models.find((model) => model.modelSpecId === target.modelSpecId)?.modelName || target.modelName,
					(target) =>
						target.modelSpecId && skipped.has(target.modelSpecId) && !skippedIds.includes(target.modelSpecId)
							? "随上游跳过"
							: target.reason || "",
				),
			);
		} catch (error) {
			const failure = normalizeModelingRequestFailure(error, "表结构构建未完成。");
			setFailure(failure.message);
			setFailureAction(failure.suggestedIngestionAction ?? null);
			if (
				failure.code === "ODS_SCHEMA_PREVIEW_STALE" ||
				failure.code === "MODEL_TABLE_REUSE_STALE" ||
				failure.code === "MODEL_BUILD_PREVIEW_VERSION_CHANGED"
			) {
				intent.current = null;
				const updated = await runCheck(snapshot);
				if (updated) {
					const changes = updated.models.flatMap((row) => {
						const prior = snapshot?.models.find((model) => model.modelSpecId === row.modelSpecId);
						if (
							!prior ||
							(prior.revision === row.revision && prior.implementationRevision === row.implementationRevision)
						)
							return [];
						return [
							`${row.modelName}（设计 V${prior.revision} → V${row.revision}，加工 V${prior.implementationRevision} → V${row.implementationRevision}）`,
						];
					});
					setFailure(
						failure.code === "MODEL_BUILD_PREVIEW_VERSION_CHANGED"
							? "请核对更新后的模型再构建。" + formatModelPreview(changes)
							: "目标表已变化，请核对更新后的结构和维护方。",
					);
				}
			}
		} finally {
			setBusy(false);
		}
		if (accepted) onChanged?.();
	};
	const scopeProgress = progress?.models.filter((row) => requestedIds.includes(row.modelSpecId)) ?? [];
	const canBuildScope =
		!scopeProgress.some((row) => row.structure === "BUILDING") &&
		((scopeIds ? scopeProgress.some((row) => row.structure !== "READY") : progress?.primary.action === "BUILD") ||
			check?.models.some((row) => !skipped.has(row.modelSpecId) && row.targetAction === "CREATE"));
	const runnableIds = requestedIds.filter((id) => !skipped.has(id));
	const runReady = buildRunBlocker(selection, runnableIds, environment, progress);
	const actionButtons = (
		<>
			<Button disabled={busy || loading} onClick={() => void load()}>
				刷新进度
			</Button>
			<Button
				disabled={!canMaintain || busy || !environment.trim() || !requestedIds.length}
				onClick={() => void runCheck()}
			>
				检查模型
			</Button>
			<Button
				primary
				disabled={!canMaintain || busy || loading || !environment.trim() || !canBuildScope}
				onClick={() => void build()}
			>
				{busy ? "处理中" : scopeIds || canBuildScope ? "创建表结构" : progress?.primary.label || "创建表结构"}
			</Button>
			<BuildRecomputePreviewAction
				initialBindingId={syncedTask?.environment === environment ? syncedTask.bindingId : undefined}
				models={selection}
				selectedIds={runnableIds}
				environment={environment}
				progress={progress}
				disabled={busy || loading || Boolean(failure)}
			/>
		</>
	);
	const STRUCTURE_TONE: Record<ReleaseProgressStructureState, string> = {
		NONE: "neutral",
		BUILDING: "info",
		READY: "success",
		FAILED: "danger",
	};
	return (
		<DeliveryContainer embedded={embedded} onClose={onClose} title="构建">
			{problem ? (
				<RequestState kind="error" title="当前选择不能构建" description={problem} />
			) : (
				<div className="dmx-build-dialog">
					{embedded ? (
						<ModelWorkbenchPrimaryActions>
							<div className="dmx-editor-toolbar" role="toolbar" aria-label="结构与运行操作">
								{actionButtons}
							</div>
						</ModelWorkbenchPrimaryActions>
					) : null}
					<div className="dmx-release-env-bar dmx-build-hero">
						<div className="dmx-release-env-bar__desc">
							<strong>物理表结构构建与核验</strong>
							<span>
								基于已提交的模型设计与加工配置在目标环境创建或同步物理表结构；数据调度运行与质量检测独立管理。
							</span>
						</div>
						<label className="dmx-release-env-bar__field">
							<span>目标环境</span>
							<input
								aria-label="目标环境"
								value={environment}
								disabled={busy}
								onChange={(event) => {
									const next = event.target.value;
									setEnvironment(next);
									onEnvironmentChange?.(next);
								}}
							/>
						</label>
						<label className="dmx-build-skip-row">
							<input
								type="checkbox"
								disabled={busy || !canMaintain}
								checked={includeMissingUpstreams}
								onChange={(event) => {
									const next = event.target.checked;
									intent.current = null;
									setIncludeMissingUpstreams(next);
									setCheck(null);
								}}
							/>
							<span>一并构建未就绪的上游模型</span>
						</label>
					</div>
					{loading && !progress ? <RequestState kind="loading" title="正在读取构建进度" description="" /> : null}
					{failure ? (
						<div className="dmx-build-banner dmx-build-banner--error" role="alert">
							<span>{failure}</span>
							{failureAction ? (
								<div style={{ marginTop: 8 }}>
									<SuggestedIngestionActionButton action={failureAction} />
								</div>
							) : null}
						</div>
					) : null}
					{notice ? (
						<p className="dmx-build-banner dmx-build-banner--notice" role="status">
							{notice}
						</p>
					) : null}
					{!runReady.reason ? (
						<div className="dmx-build-banner dmx-build-banner--notice dmx-build-next-step">
							<span>
								表结构已建好。请同步默认加工任务的模型范围，再在部署完成后打开该任务的「重算预览」。
							</span>
							<ModelTaskSyncAction
								planId={planId}
								models={runReady.taskModels}
								environment={progress!.environment}
								zIndex={BUILD_DIALOG_CHILD_Z_INDEX}
								onSynced={(result) => {
									setSyncedTask({ environment, bindingId: result.bindingId });
									setNotice(
										`已加入默认加工任务 r${result.jobRevision}（尾号 ${result.bindingId.slice(-8)}），正在部署。部署完成后点「重算预览」配置运行。`,
									);
								}}
							/>
						</div>
					) : null}
					{check ? <ModelCheckSummary check={check} /> : null}
					{check && check.models.length > 0 && (() => {
						const skipRows = check.models.map((model) => {
							const cascaded = skipped.has(model.modelSpecId) && !skippedIds.includes(model.modelSpecId);
							return (
								<label
									key={model.modelSpecId}
									className={`dmx-build-skip-row${skipped.has(model.modelSpecId) ? " is-checked" : ""}`}
								>
									<input
										type="checkbox"
										disabled={busy || !canMaintain || cascaded}
										checked={skipped.has(model.modelSpecId)}
										onChange={(event) => {
											intent.current = null;
											setSkippedIds(
												event.target.checked
													? [...skippedIds, model.modelSpecId]
													: skippedIds.filter((id) => id !== model.modelSpecId),
											);
										}}
									/>
									<span className="dmx-build-skip-row__name">{model.modelName}</span>
									<span className="dmx-build-skip-row__meta">
										· 设计 V{model.revision} · 加工 V{model.implementationRevision}
										{cascaded ? "（随上游跳过）" : ""}
									</span>
								</label>
							);
						});
						return (
							<fieldset className="dmx-build-card dmx-build-skip-card">
								<legend>本次跳过</legend>
								{check.models.length > PREVIEW_LIMIT ? (
									<details className="dmx-build-skip-disclosure">
										<summary className="dmx-build-skip-disclosure__summary">
											按需选择跳过的模型（已跳过 {skipped.size} / 共 {check.models.length} 个）
										</summary>
										<div className="dmx-build-skip-list dmx-build-skip-list--scroll">{skipRows}</div>
									</details>
								) : (
									<div className="dmx-build-skip-list">{skipRows}</div>
								)}
							</fieldset>
						);
					})()}
					{(() => {
						const actionable = (check?.models || []).filter(
							(model) => !skipped.has(model.modelSpecId) && (model.reuseTarget || model.recreateTarget),
						);
						if (!actionable.length) return null;
						const reusableTargets = actionable.flatMap(({ modelSpecId, reuseTarget, recreateTarget }) =>
							reuseTarget && (!recreateTarget || confirmedRecreates[modelSpecId] !== recreateTarget.baseline)
								? [[modelSpecId, reuseTarget.baseline] as const]
								: [],
						);
						const confirmedCount = actionable.filter(
							(model) =>
								(model.reuseTarget && confirmedTables[model.modelSpecId] === model.reuseTarget.baseline) ||
								(model.recreateTarget && confirmedRecreates[model.modelSpecId] === model.recreateTarget.baseline),
						).length;
						const renderTargetRow = (model: (typeof actionable)[number], grouped: boolean) => {
							const reuse = model.reuseTarget;
							const recreate = model.recreateTarget;
							const viewNote = recreate?.dependentViews?.length ? "；同步恢复视图 " + recreate.dependentViews.join("、") : "";
							const target = reuse || recreate!;
							const fullName = [target.databaseName, target.schemaName, target.tableName].join(".");
							const reuseChecked = Boolean(reuse && confirmedTables[model.modelSpecId] === reuse.baseline);
							const recreateChecked = Boolean(
								recreate && confirmedRecreates[model.modelSpecId] === recreate.baseline,
							);
							const rowClass = grouped ? "dmx-build-reuse-row" : "dmx-dialog-actions dmx-build-reuse-card";
							if (reuse && !recreate) {
								return (
									<label key={`target:${model.modelSpecId}`} className={rowClass}>
										<input
											type="checkbox"
											disabled={!canMaintain || busy}
											checked={reuseChecked}
											onChange={(event) => {
												intent.current = null;
												const baseline = event.target.checked ? reuse.baseline : "";
												setConfirmedTables((old) => ({ ...old, [model.modelSpecId]: baseline }));
											}}
										/>
										<span>
											<strong>{model.modelName}</strong> · 确认复用 <code>{fullName}</code> 并保留现有数据（对象{" "}
											{reuse.objectId}）
										</span>
									</label>
								);
							}
							if (!reuse && recreate) {
								return (
									<label key={`target:${model.modelSpecId}`} className={rowClass}>
										<input
											type="checkbox"
											disabled={!canMaintain || busy}
											checked={recreateChecked}
											onChange={(event) => {
												intent.current = null;
												const baseline = event.target.checked ? recreate.baseline : "";
												setConfirmedRecreates((old) => ({ ...old, [model.modelSpecId]: baseline }));
											}}
										/>
										<span>
											<strong>{model.modelName}</strong> · {recreate.mode === "ARCHIVE_FOR_VIEW"
												? <>确认归档普通表 <code>{fullName}</code> 并创建同名视图（旧数据保留，对象 {recreate.objectId}）</>
												: <>确认按新模型重建 <code>{fullName}</code> 为空表（清空旧派生数据，对象 {recreate.objectId}）{viewNote}</>}
										</span>
									</label>
								);
							}
							return (
								<div key={`target:${model.modelSpecId}`} className={`${rowClass} dmx-build-reuse-row--dual`}>
									<label>
										<input
											type="checkbox"
											disabled={!canMaintain || busy}
											checked={reuseChecked}
											onChange={(event) => {
												intent.current = null;
												const baseline = event.target.checked ? reuse!.baseline : "";
												setConfirmedTables((old) => ({ ...old, [model.modelSpecId]: baseline }));
												if (event.target.checked) {
													setConfirmedRecreates((old) => ({ ...old, [model.modelSpecId]: "" }));
												}
											}}
										/>{" "}
										<span>
											<strong>{model.modelName}</strong> · 确认复用 <code>{fullName}</code> 并保留现有数据（对象{" "}
											{reuse!.objectId}）
										</span>
									</label>
									<label>
										<input
											type="checkbox"
											disabled={!canMaintain || busy}
											checked={recreateChecked}
											onChange={(event) => {
												intent.current = null;
												const baseline = event.target.checked ? recreate!.baseline : "";
												setConfirmedRecreates((old) => ({ ...old, [model.modelSpecId]: baseline }));
												if (event.target.checked) {
													setConfirmedTables((old) => ({ ...old, [model.modelSpecId]: "" }));
												}
											}}
										/>{" "}
										<span>改按新模型重建为空表（清空旧派生数据）{viewNote}</span>
									</label>
								</div>
							);
						};
						if (actionable.length === 1) {
							return renderTargetRow(actionable[0], false);
						}
						return (
							<div className="dmx-build-reuse-group">
								<div className="dmx-dialog-actions dmx-build-reuse-group__header">
									<span>
										共有 <strong>{actionable.length}</strong> 张已有派生表需要确认处理方式（已确认 {confirmedCount}/
										{actionable.length}）：
									</span>
									{reusableTargets.length > 0 ? (
										<Button
											disabled={!canMaintain || busy}
											onClick={() => {
												intent.current = null;
												setConfirmedTables((old) => ({ ...old, ...Object.fromEntries(reusableTargets) }));
											}}
										>
											一键确认复用
										</Button>
									) : null}
								</div>
								<details className="dmx-build-reuse-group__details" open={actionable.length <= PREVIEW_LIMIT}>
									<summary className="dmx-build-reuse-group__summary">
										逐表查看与单独选择（共 {actionable.length} 张）
									</summary>
									<div className="dmx-build-reuse-group__list">
										{actionable.map((model) => renderTargetRow(model, true))}
									</div>
								</details>
							</div>
						);
					})()}
					{(() => {
						const odsIssues = readOnlyOdsIssues(
							check,
							(check?.models || []).map((model) => model.modelSpecId).filter((id) => !skipped.has(id)),
						);
						if (!odsIssues.length) return null;
						return (
							<div className="dmx-build-card dmx-build-review-card" role="region" aria-label="引用 ODS 物理表只读检查">
								<p className="dmx-build-review-meta">
									<strong>引用 ODS 物理表只读检查</strong>（ODS 物理表由数据集成维护，构建不会改表或认领归属）
								</p>
								{odsIssues.map((row) => (
									<div key={`${row.modelSpecId}:${row.schemaName}.${row.tableName}`} className="dmx-build-review-row">
										<strong>
											{[row.databaseName, row.schemaName, row.tableName].filter(Boolean).join(".")}
										</strong>
										{(row.reasons?.length ? row.reasons : row.blockers).map((reason, idx) => (
											<div key={`${row.modelSpecId}-${idx}`} className="dmx-build-review-diff">
												{reason}
											</div>
										))}
									</div>
								))}
							</div>
						);
					})()}
					{progress && !(embedded && selection.length === 1) ? (() => {
						const statusCounts: Array<[ReleaseProgressStructureState, number]> = (
							["READY", "BUILDING", "FAILED", "NONE"] as ReleaseProgressStructureState[]
						)
							.map((state) => [state, progress.models.filter((row) => row.structure === state).length] as [ReleaseProgressStructureState, number])
							.filter(([, count]) => count > 0);
						return (
							<div className="dmx-build-table-card">
								{progress.models.length > 1 ? (
									<div className="dmx-build-table-card__summary">
										<span>本次选择 {requestedIds.length} / {progress.models.length} 个模型</span>
										{statusCounts.map(([state, count]) => (
											<span
												key={state}
												className={`dmx-build-structure-pill dmx-build-structure-pill--${STRUCTURE_TONE[state] || "neutral"}`}
											>
												{STRUCTURE_LABELS[state]} {count}
											</span>
										))}
									</div>
								) : null}
								<CompactTable
									autoSort={false}
									columns={[
										{
											title: "模型",
											dataIndex: "modelName",
											width: 240,
											align: "left",
											ellipsis: { showTitle: true },
											render: (name: string) => <span className="dmx-build-table__name">{name}</span>,
										},
										{
											title: "表结构",
											dataIndex: "structure",
											width: 108,
											align: "left",
											render: (value) => {
												const state = value as ReleaseProgressStructureState;
												return (
													<span className={`dmx-build-structure-pill dmx-build-structure-pill--${STRUCTURE_TONE[state] || "neutral"}`}>
														{STRUCTURE_LABELS[state]}
													</span>
												);
											},
										},
										{
											title: "当前进度",
											key: "progress",
											align: "left",
											render: (_, row) => (
												<span className="dmx-build-progress-cell">
													<ModelCurrentProgressBadge progress={row.progress} compact />
													{row.note ? <span className="dmx-table-muted">{row.note}</span> : null}
												</span>
											),
										},
									]}
									dataSource={progress.models}
									rowKey="modelSpecId"
									rowSelection={
											canMaintain && selection.length > 1
												? {
														selectedRowKeys: requestedIds,
														getCheckboxProps: (row) => ({
															disabled: busy,
															"aria-label": `本次构建 ${row.modelName}`,
														}),
														onChange: (keys) => {
															if (busy) return;
															setScopeIds(keys.length === ids.length ? null : keys.map(String));
														resetCheck();
														},
													}
												: undefined
									}
									pagination={false}
									scroll={progress.models.length > 8 ? { x: 640, y: 320 } : { x: 640 }}
								/>
							</div>
						);
					})() : null}
					{(() => {
						const historyConfirmationModels = (progress?.models || []).filter(
							(row) => row.historyConfirmationRequired || row.progress?.reasonCode === "ODS_HISTORY_CONFIRMATION_REQUIRED",
						);
						if (!historyConfirmationModels.length) return null;
						const renderItem = (row: (typeof historyConfirmationModels)[number], compact: boolean) => (
							<OdsHistoricalDataConfirmation
								key={environment + ":" + row.modelSpecId}
								modelId={row.modelSpecId}
								name={row.modelName}
								canMaintain={canMaintain && !busy}
								compact={compact}
								onConfirmed={() => {
									setCheck(null);
									void load();
									onChanged?.();
								}}
							/>
						);
						if (historyConfirmationModels.length === 1) {
							return renderItem(historyConfirmationModels[0], false);
						}
						return (
							<details
								className="dmx-build-card dmx-build-history-card"
								open={historyConfirmationModels.length <= PREVIEW_LIMIT}
							>
								<summary className="dmx-build-history-card__summary">
									历史数据待确认（共 {historyConfirmationModels.length} 个复用原表的 ODS 模型）
								</summary>
								<div className="dmx-build-history-card__list">
									{historyConfirmationModels.map((row) => renderItem(row, true))}
								</div>
							</details>
						);
					})()}
					{selection.length > 0 ? (
						<ModelModuleFactsPanel
							key={`facts:${selection.length === 1 ? selection[0].id : "batch"}`}
							model={selection[0]}
							models={selection}
							defaultOpen={embedded && selection.length === 1}
						/>
					) : null}
					{!embedded ? (
						<footer className="dmx-build-footer">
							<span className="dmx-build-footer__summary">
								共 {requestedIds.length} 个模型 · 目标环境 <code>{environment || "—"}</code>
							</span>
							<div className="dmx-dialog-actions dmx-build-footer__actions">{actionButtons}</div>
						</footer>
					) : null}
				</div>
			)}
		</DeliveryContainer>
	);
}
