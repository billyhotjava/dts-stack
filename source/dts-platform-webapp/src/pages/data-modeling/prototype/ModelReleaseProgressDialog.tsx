import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	getReleaseProgress,
	type ReleaseProgress,
	type ReleaseProgressStructureState,
	startReleaseProgressBuild,
} from "@/api/modelReleaseProgressApi";
import { checkModels, type ModelCheckResult } from "@/api/modelSpecApi";
import type { OdsPreparation, OdsSelection, OdsTableDecision } from "@/api/odsPreparationApi";
import { listDepartments } from "@/api/services/deptService";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { DeliveryContainer } from "./DeliveryContainer";
import { IN_FLIGHT_REFRESH_MS } from "./ModelBuildProgressNotice";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { ModelModuleFactsPanel } from "./ModelModuleFactsPanel";
import { ModelWorkbenchPrimaryActions } from "./ModelWorkbenchHeader";
import { OdsHistoricalDataConfirmation } from "./OdsHistoricalDataConfirmation";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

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

const decisionLabels: Record<OdsTableDecision, string> = {
	CREATE: "以此模型定义创建并维护目标表",
	OBSERVE: "仅复用现有结构，保留维护方",
	ADOPT: "将结构维护方设为此模型",
	MIGRATE: "按兼容差异更新结构，由此模型维护",
	REPLACE: "备份后按此模型定义变更结构，由此模型维护",
};

function reviewTables(check: ModelCheckResult | null, selected: string[]) {
	const groups = new Map<string, OdsPreparation[]>();
	for (const row of check?.plan?.odsPreparation || []) {
		if (!selected.includes(row.modelSpecId) || !row.review) continue;
		const key = JSON.stringify([row.dataSourceId, row.databaseName, row.schemaName, row.tableName]);
		groups.set(key, [...(groups.get(key) || []), row]);
	}
	return [...groups.values()];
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

function fieldDifferences(row: OdsPreparation) {
	if (!row.actualColumns?.length) return [];
	const declared = new Map(row.declaredColumns.map((column) => [column.name, column]));
	const actual = new Map(row.actualColumns.map((column) => [column.name, column]));
	const describe = (column: OdsPreparation["actualColumns"][number]) =>
		[
			column.dataType,
			column.nullable ? "可空" : "必填",
			column.primaryKey && "主键",
			column.defaultValue && "默认值 " + column.defaultValue,
			column.generation !== "NONE" && column.generation,
		]
			.filter(Boolean)
			.join(" · ");
	return [...new Set([...declared.keys(), ...actual.keys()])].flatMap((name) => {
		const before = actual.get(name),
			after = declared.get(name);
		if (before && after && describe(before) === describe(after)) return [];
		return [
			name + "　实表 " + (before ? describe(before) : "无此列") + "　模型 " + (after ? describe(after) : "未声明"),
		];
	});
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
	const [environment, setEnvironment] = useState(initialEnvironment);
	const [progress, setProgress] = useState<ReleaseProgress | null>(null);
	const [check, setCheck] = useState<ModelCheckResult | null>(null);
	const [includeMissingUpstreams, setIncludeMissingUpstreams] = useState(false);
	const [confirmedTables, setConfirmedTables] = useState<Record<string, string>>({});
	const [confirmedRecreates, setConfirmedRecreates] = useState<Record<string, string>>({});
	const [skippedIds, setSkippedIds] = useState<string[]>([]);
	const [choices, setChoices] = useState<Record<string, OdsSelection>>({});
	const [departments, setDepartments] = useState<Record<string, string>>({});
	const hasDepartmentUses = check?.plan?.odsPreparation?.some(
		(row) => row.review && Object.keys(row.review.departments).length > 0,
	);
	useEffect(() => {
		if (!hasDepartmentUses) return;
		let active = true;
		void listDepartments(undefined, { strict: true, availableOnly: false }).then(
			(rows) => {
				if (active)
					setDepartments(
						Object.fromEntries(
							rows.flatMap((row) => (row.aliases || [row.code]).map((alias) => [alias, row.nameZh || row.code])),
						),
					);
			},
			() => {
				if (active) setDepartments({});
			},
		);
		return () => {
			active = false;
		};
	}, [hasDepartmentUses]);
	const skipped = skippedWithDependents(check, skippedIds);
	const selectedChoice = (row: OdsPreparation) =>
		choices[row.modelSpecId]?.baseline === row.review?.baseline
			? choices[row.modelSpecId]?.decision
			: row.review?.defaultDecision;
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [notice, setNotice] = useState("");
	const [pollTick, setPollTick] = useState(0);
	const epoch = useRef(0);
	const intent = useRef<string | null>(null);
	const load = useCallback(async () => {
		if (!planId) return;
		const request = ++epoch.current;
		setLoading(true);
		setFailure("");
		try {
			const result = await getReleaseProgress(planId, { environment, modelSpecIds: ids });
			if (request === epoch.current) setProgress(result);
		} catch (error) {
			if (request === epoch.current) {
				setProgress(null);
				setFailure(normalizeModelingRequestFailure(error, "构建进度读取失败。").message);
			}
		} finally {
			if (request === epoch.current) setLoading(false);
		}
	}, [planId, environment, ids]);
	useEffect(() => {
		setProgress(null);
		setCheck(null);
		setChoices({});
		setSkippedIds([]);
		setConfirmedTables({});
		setConfirmedRecreates({});
		setNotice("");
		intent.current = null;
		void load();
		return () => {
			epoch.current++;
		};
	}, [load]);
	const refreshAfter = progressRefreshDelay(progress);
	useEffect(() => {
		if (!refreshAfter || busy) return;
		const timer = setTimeout(() => void load().then(() => setPollTick((tick) => tick + 1)), refreshAfter);
		return () => clearTimeout(timer);
	}, [refreshAfter, busy, load, pollTick]);
	const runCheck = async (prior = check, withUpstreams = includeMissingUpstreams) => {
		setBusy(true);
		setFailure("");
		try {
			const updated = await checkModels(planId, {
				environment,
				modelSpecIds: ids,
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
			const checkedIds = updated.models.map((row) => row.modelSpecId);
			const previous = new Map(
				reviewTables(prior, checkedIds)
					.flat()
					.map((row) => [row.modelSpecId, row.review!.baseline]),
			);
			setChoices((old) => {
				const next = { ...old };
				for (const row of reviewTables(updated, checkedIds).flat()) {
					if (
						previous.has(row.modelSpecId) &&
						(revised.has(row.modelSpecId) || previous.get(row.modelSpecId) !== row.review!.baseline) &&
						row.review!.options.length
					)
						next[row.modelSpecId] = { modelSpecId: row.modelSpecId, baseline: row.review!.baseline, decision: null };
				}
				return next;
			});
			setCheck(updated);
			return updated;
		} catch (error) {
			setCheck(null);
			setFailure(normalizeModelingRequestFailure(error, "结构检查失败。").message);
		} finally {
			setBusy(false);
		}
	};
	const build = async () => {
		setBusy(true);
		setFailure("");
		setNotice("");
		intent.current ??= crypto.randomUUID();
		let accepted = false;
		const snapshot = check;
		try {
			if (!snapshot) {
				if (await runCheck()) setNotice("请核对预检结果，再确认构建或跳过相应模型。");
				return;
			}
			const reuseTargets = [];
			const recreateTargets = [];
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
					recreateTargets.push({ modelSpecId: model.modelSpecId, baseline: recreate.baseline });
					continue;
				}
				const target = reuse || recreate!;
				const fullName = [target.databaseName, target.schemaName, target.tableName].join(".");
				setFailure(
					reuse
						? "请先确认是否复用 " + fullName + " 并保留数据（或勾选按新模型重建）。"
						: "请先确认按新模型重建目标表 " + fullName + "（将清空旧派生数据）。",
				);
				return;
			}
			const activeIds = snapshot.models
				.map((model) => model.modelSpecId)
				.filter((id) => !skipped.has(id));
			const decisions: OdsSelection[] = [];
			for (const group of reviewTables(snapshot, activeIds)) {
				const chosen = group.some((row) =>
					["CREATE", "ADOPT", "MIGRATE", "REPLACE"].includes(selectedChoice(row) || ""),
				);
				let maintainers = 0;
				for (const row of group) {
					const decision = selectedChoice(row);
					if (!decision) {
						if (
							!chosen &&
							(row.review!.explicitChoiceRequired ||
								(row.review!.options.length && (row.blockers.length || choices[row.modelSpecId])))
						) {
							setFailure("请先为 " + row.tableName + " 选择处理方式。");
							return;
						}
						decisions.push({ modelSpecId: row.modelSpecId, baseline: row.review!.baseline, decision: null });
						continue;
					}
					if (decision !== "OBSERVE" && ++maintainers > 1) {
						setFailure(row.tableName + " 只能选定一个结构维护方。");
						return;
					}
					decisions.push({ modelSpecId: row.modelSpecId, baseline: row.review!.baseline, decision });
				}
			}
			const result = await startReleaseProgressBuild(planId, intent.current, {
				environment,
				modelSpecIds: ids,
				...(includeMissingUpstreams ? { strategy: "WITH_MISSING_UPSTREAMS" as const } : {}),
				expectedVersions: snapshot.models.map(({ modelSpecId, revision, implementationRevision }) => ({
					modelSpecId,
					revision,
					implementationRevision,
				})),
				...(skipped.size ? { skippedModelIds: [...skipped] } : {}),
				...(decisions.length ? { odsSelections: decisions } : {}),
				...(reuseTargets.length ? { reuseTargets } : {}),
				...(recreateTargets.length ? { recreateTargets } : {}),
			});
			setProgress(result.progress);
			accepted = true;
			intent.current = null;
			const skippedTargets = result.structureBuild?.targets?.filter((target) => target.action === "SKIPPED") || [];
			setNotice(
				[
					result.started ? "表结构构建请求已提交。数据计算需另行确认运行计划。" : "本次无需构建表结构。",
					...(result.structureBuild?.targets || [])
						.filter((target) => target.action === "KEEP")
						.map((target) => target.modelName + " 已复用，保留现有数据。"),
					...skippedTargets.map(
						(target) =>
							(snapshot.models.find((model) => model.modelSpecId === target.modelSpecId)?.modelName ||
								target.modelName) +
							" 已跳过，" +
							(skipped.has(target.modelSpecId) && !skippedIds.includes(target.modelSpecId)
								? "随上游跳过"
								: target.reason),
					),
				].join(" "),
			);
		} catch (error) {
			const failure = normalizeModelingRequestFailure(error, "表结构构建未完成。");
			setFailure(failure.message);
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
							`${row.modelName}（设计 r${prior.revision} → r${row.revision}，加工 r${prior.implementationRevision} → r${row.implementationRevision}）`,
						];
					});
					setFailure(
						failure.code === "MODEL_BUILD_PREVIEW_VERSION_CHANGED"
							? "请核对更新后的模型再构建。" + changes.join("、")
							: "目标表已变化，请核对更新后的结构和维护方。",
					);
				}
			}
		} finally {
			setBusy(false);
		}
		if (accepted) onChanged?.();
	};
	const actionButtons = (
		<>
			<Button disabled={busy || loading} onClick={() => void load()}>
				刷新进度
			</Button>
			<Button disabled={!canMaintain || busy || !environment.trim()} onClick={() => void runCheck()}>
				检查模型
			</Button>
			<Button
				primary
				disabled={
					!canMaintain || busy || loading || !progress || progress.primary.action !== "BUILD" || !environment.trim()
				}
				onClick={() => void build()}
			>
				{busy ? "处理中" : progress?.primary.label || "创建表结构"}
			</Button>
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
						<p className="dmx-build-banner dmx-build-banner--error" role="alert">
							{failure}
						</p>
					) : null}
					{notice ? (
						<p className="dmx-build-banner dmx-build-banner--notice" role="status">
							{notice}
						</p>
					) : null}
					{check ? <ModelCheckSummary check={check} /> : null}
					{check && check.models.length > 0 && (
						<fieldset className="dmx-build-card dmx-build-skip-card">
							<legend>本次跳过</legend>
							<div className="dmx-build-skip-list">
								{check.models.map((model) => {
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
												· 设计 r{model.revision} · 加工 r{model.implementationRevision}
												{cascaded ? "（随上游跳过）" : ""}
											</span>
										</label>
									);
								})}
							</div>
						</fieldset>
					)}
					{(() => {
						const actionable = (check?.models || []).filter(
							(model) => !skipped.has(model.modelSpecId) && (model.reuseTarget || model.recreateTarget),
						);
						if (!actionable.length) return null;
						const hasRecreate = actionable.some((model) => model.recreateTarget);
						return (
							<>
								{actionable.length > 1 ? (
									<div className="dmx-dialog-actions dmx-build-reuse-card">
										<span>共有 {actionable.length} 张已有派生表需要确认处理方式：</span>
										<Button
											disabled={!canMaintain || busy}
											onClick={() => {
												intent.current = null;
												const nextReuse: Record<string, string> = {};
												const nextRecreate: Record<string, string> = {};
												for (const model of actionable) {
													if (model.reuseTarget) nextReuse[model.modelSpecId] = model.reuseTarget.baseline;
													else if (model.recreateTarget)
														nextRecreate[model.modelSpecId] = model.recreateTarget.baseline;
												}
												setConfirmedTables(nextReuse);
												setConfirmedRecreates(nextRecreate);
											}}
										>
											一键全部确认（匹配表复用 / 变更表重建）
										</Button>
										{hasRecreate ? (
											<Button
												disabled={!canMaintain || busy}
												onClick={() => {
													intent.current = null;
													const nextReuse: Record<string, string> = {};
													const nextRecreate: Record<string, string> = {};
													for (const model of actionable) {
														if (model.recreateTarget)
															nextRecreate[model.modelSpecId] = model.recreateTarget.baseline;
														else if (model.reuseTarget) nextReuse[model.modelSpecId] = model.reuseTarget.baseline;
													}
													setConfirmedTables(nextReuse);
													setConfirmedRecreates(nextRecreate);
												}}
											>
												一键全部按新模型重建
											</Button>
										) : null}
									</div>
								) : null}
								{actionable.map((model) => {
									const reuse = model.reuseTarget;
									const recreate = model.recreateTarget;
									const viewNote = recreate?.dependentViews?.length ? "；同步恢复视图 " + recreate.dependentViews.join("、") : "";
									const target = reuse || recreate!;
									const fullName = [target.databaseName, target.schemaName, target.tableName].join(".");
									const reuseChecked = Boolean(reuse && confirmedTables[model.modelSpecId] === reuse.baseline);
									const recreateChecked = Boolean(
										recreate && confirmedRecreates[model.modelSpecId] === recreate.baseline,
									);
									if (reuse && !recreate) {
										return (
											<label key={model.modelSpecId} className="dmx-dialog-actions dmx-build-reuse-card">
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
											<label key={model.modelSpecId} className="dmx-dialog-actions dmx-build-reuse-card">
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
													<strong>{model.modelName}</strong> · 确认按新模型重建 <code>{fullName}</code>{" "}
													为空表（清空旧派生数据，对象 {recreate.objectId}）{viewNote}
												</span>
											</label>
										);
									}
									return (
										<div key={model.modelSpecId} className="dmx-dialog-actions dmx-build-reuse-card">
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
								})}
							</>
						);
					})()}
					{reviewTables(
						check,
						(check?.models || []).map((model) => model.modelSpecId).filter((id) => !skipped.has(id)),
					).map((group) => {
						const first = group[0];
						const review = first.review!;
						return (
							<fieldset
								key={first.dataSourceId + ":" + first.schemaName + ":" + first.tableName}
								className="dmx-build-card dmx-build-review-card"
							>
								<legend>{[first.databaseName, first.schemaName, first.tableName].join(".")}</legend>
								<p className="dmx-build-review-meta">
									当前维护方 ·{" "}
									{{ MODEL_DEPLOYED: "数据建模", SOURCE_MANAGED: "数据集成", NONE: "无" }[review.maintainer]}{" "}
									{review.maintainerName && (departments[review.maintainerName] || review.maintainerName)}
									{Object.entries(review.departments).map(
										([dept, count]) => " · " + (departments[dept] || dept) + "（" + count + "）",
									)}
								</p>
								{review.localModels?.length ? (
									<p className="dmx-build-review-meta">本部门引用模型 · {review.localModels.join("、")}</p>
								) : null}
								{review.localWriters?.map((task, i) => (
									<p key={i} className="dmx-build-review-meta">
										接入任务 · {task.name} · {task.columns.join("、") || "尚无写入字段观测"}
										{task.missingRequired.length ? " · 缺少必填字段 " + task.missingRequired.join("、") : ""}
									</p>
								))}
								{review.bytes != null && (
									<p className="dmx-build-review-meta">
										占用 {review.bytes.toLocaleString()} 字节 ·{" "}
										{review.estimatedRows != null && review.estimatedRows >= 0
											? "估算 " + review.estimatedRows.toLocaleString() + " 行"
											: "行数待统计"}
									</p>
								)}
								{group.map((row) => (
									<div key={row.modelSpecId} className="dmx-build-review-row">
										<label className="dmx-build-review-row__control">
											<strong>{row.modelName}</strong>
											{row.review!.options.length > 0 && (
												<select
													disabled={!canMaintain || busy}
													value={selectedChoice(row) || ""}
													onChange={(event) => {
														intent.current = null;
														const decision = (event.target.value as OdsTableDecision) || null;
														setChoices((old) => ({
															...old,
															[row.modelSpecId]: {
																modelSpecId: row.modelSpecId,
																baseline: row.review!.baseline,
																decision,
															},
														}));
													}}
												>
													<option value="">选择处理方式</option>
													{row.review!.options.map((value) => (
														<option key={value} value={value}>
															{decisionLabels[value]}
														</option>
													))}
												</select>
											)}
										</label>
										{fieldDifferences(row).map((difference) => (
											<div key={difference} className="dmx-build-review-diff">
												{difference}
											</div>
										))}
										{row.review!.replacementChanges.map((change) => (
											<div key={change.kind + ":" + change.field} className="dmx-build-review-diff">
												{change.field} ·{" "}
												{change.kind === "DROP_COLUMN"
													? "删除字段（元数据变更）"
													: change.kind === "REBUILD_VIEW"
														? "重建依赖视图"
														: (change.beforeType || "新增") +
															" → " +
															change.afterType +
															(change.kind === "ALTER_TYPE" ? "（可能重写表）" : "")}
												{row
													.review!.localWriters?.filter((task) => task.columns.includes(change.field))
													.map((task) => " · 涉及接入任务 " + task.name)}
											</div>
										))}
									</div>
								))}
							</fieldset>
						);
					})}
					{progress && !(embedded && selection.length === 1) ? (
						<div className="dmx-build-table-card">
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
								pagination={false}
								scroll={{ x: 640 }}
							/>
						</div>
					) : null}
					{progress?.models
						.filter(
							(row) => row.historyConfirmationRequired || row.progress?.reasonCode === "ODS_HISTORY_CONFIRMATION_REQUIRED",
						)
						.map((row) => (
							<OdsHistoricalDataConfirmation
								key={environment + ":" + row.modelSpecId}
								modelId={row.modelSpecId}
								name={row.modelName}
								canMaintain={canMaintain && !busy}
								onConfirmed={() => {
									setCheck(null);
									void load();
									onChanged?.();
								}}
							/>
						))}
					{selection.map((model) => (
						<ModelModuleFactsPanel key={model.id} model={model} defaultOpen={embedded && selection.length === 1} />
					))}
					{!embedded ? (
						<footer className="dmx-build-footer">
							<span className="dmx-build-footer__summary">
								共 {selection.length} 个模型 · 目标环境 <code>{environment || "—"}</code>
							</span>
							<div className="dmx-dialog-actions dmx-build-footer__actions">{actionButtons}</div>
						</footer>
					) : null}
				</div>
			)}
		</DeliveryContainer>
	);
}
