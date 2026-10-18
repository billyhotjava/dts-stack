import { Check, RotateCcw } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import {
	applyModelSpecImport,
	type DbtArchiveInspection,
	forwardUndoModelSpecImport,
	getModelSpecImportApplyResult,
	getModelSpecImportPreviewRun,
	inspectDbtModelArchive,
	isApplyOutcomeUnknown,
	type ModelSpecImportApplyResult,
	type ModelSpecImportConflictResolution,
	type ModelSpecImportFieldResolution,
	type ModelSpecImportPreview,
	type ModelSpecImportPreviewJob,
	type ModelSpecImportRevisionPins,
	type ModelSpecImportSemanticOverride,
	cancelModelSpecImportApply,
	cancelModelSpecImportPreviewJob,
	listMyModelSpecImportPreviewJobs,
	getModelSpecImportKeyMappings,
	previewPackageReference,
	retryModelSpecImport,
} from "@/api/modelSpecImportApi";
import { listModelSpecs } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import {
	listModelingImportContexts,
	loadModelingImportContext,
	type ModelingImportContext,
	type ModelingImportContextHeader,
} from "@/api/services/modelingImportContextService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { dataModelingPath } from "../navigation";
import type { DataModelingRoute } from "../types";
import { Button, PageHeader, RequestState, Status } from "./PrototypePrimitives";
import { ConfirmStep, previewReadinessIssues, StrategyStep } from "./ReverseModelingInspectionSteps";
import {
	defaultImportConflictResolutions,
	type RenameMapping,
	renameMappingRequests,
} from "./services/modelImportUiState";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { isAdvancedDbtImportResult, isInspectionCandidateSelectable } from "./services/reverseModelingInspection";
import { ReverseModelingPlanInitializer } from "./ReverseModelingPlanInitializer";
import { useDataModelingMenuGrant } from "./useDataModelingMenuGrant";
import { issueText } from "./ReverseModelingIssueText";
import { resolveImportSourceReadiness } from "./services/importSourceMapping";
import { initialImportOverrides, useImportBatchSettings } from "./ReverseImportBatchSettings";
import {
	applyKeyMappings,
	type DomainSecurityLevels,
	effectiveDomainMappings,
	type ImportKeyMappings,
	packageGroupKeys,
	previewKeyMappings,
	ReverseImportKeyMappings,
	retainAvailableKeyMappings,
} from "./ReverseImportKeyMappings";
import {
	type FieldResolutions,
	changeSummaryLines,
	fieldResolutionRequests,
	fieldResolutionsChanged,
	fieldResolutionsFromPreview,
	governanceConflictLabel,
	governanceValue,
	importedModelIdsForBuild,
	isReviewableAction,
} from "./ReverseImportChangeSummary";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { ReverseImportOfflineKit } from "./ReverseImportOfflineKit";
import { ReverseImportSqlComparison } from "./ReverseImportSqlComparison";
import { exportApplyResultsCsv } from "./services/importResultExport";
import {
	followPreviewJob,
	isActivePreviewJob,
	PreviewJobCancelled,
	previewJobProgressText,
	runPreviewJob,
} from "./services/importPreviewJob";
import { ReverseImportSheetPanel } from "./ReverseImportSheetPanel";
import { ReverseImportRetirements } from "./ReverseImportRetirements";

import { ReverseImportRecoveryPanel } from "./ReverseImportRecoveryPanel";
import { canUndoImportItem, importResultPresentation } from "./services/importResultPresentation";
import { useImportListPaging } from "./ReverseImportLargeList";

const steps = ["逆向策略", "确认模型信息", "生成模型", "完成"];

type Failure = { kind: "permission" | "request"; message: string };
type PlanContext = ModelingImportContext;
const EMPTY_PLAN_CONTEXT: PlanContext = {
	domains: [],
	sources: [],
	businessProcesses: [],
	dataMarts: [],
	subjectDomains: [],
};

const APPLY_POLL_INTERVAL_MS = 2_000;

export function ReverseModelingPage({ route }: { route: DataModelingRoute }) {
	const canMaintain = useDataModelingMenuGrant();
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const restoredRunId = searchParams.get("importRunId") || "";
	const followedJobId = searchParams.get("importPreviewJobId") || "";
	const advancedIntent = searchParams.get("intent") === "advanced";
	const requestEpoch = useRef(0);
	const restoredRunRef = useRef("");
	const [started, setStarted] = useState(false);
	const [step, setStep] = useState(0);
	const [plans, setPlans] = useState<ModelingImportContextHeader[]>([]);
	const [planId, setPlanId] = useState("");
	const [planContext, setPlanContext] = useState<PlanContext>(EMPTY_PLAN_CONTEXT);
	const [archive, setArchive] = useState<File | null>(null);
	const [inspection, setInspection] = useState<DbtArchiveInspection | null>(null);
	const [preview, setPreview] = useState<ModelSpecImportPreview | null>(null);
	const [result, setResult] = useState<ModelSpecImportApplyResult | null>(null);
	const [selected, setSelected] = useState<string[]>([]);
	const [requestedSelection, setRequestedSelection] = useState<string[]>([]);
	const [domainMappings, setDomainMappings] = useState<Record<string, string>>({});
	const [keyMappings, setKeyMappings] = useState<ImportKeyMappings>({});
	const [domainLevels, setDomainLevels] = useState<DomainSecurityLevels>({});
	const [sourceMappings, setSourceMappings] = useState<Record<string, string>>({});
	const [renameMappings, setRenameMappings] = useState<RenameMapping[]>([]);
	const [semanticOverrides, setSemanticOverrides] = useState<Record<string, ModelSpecImportSemanticOverride>>({});
	const batch = useImportBatchSettings(inspection, semanticOverrides);
	const [conflictResolutions, setConflictResolutions] = useState<Record<string, ModelSpecImportConflictResolution>>({});
	const [fieldResolutions, setFieldResolutions] = useState<FieldResolutions>({});
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState<"inspect" | "preview" | "apply" | "refresh" | "retry" | "undo" | "recovery" | "">(
		"",
	);
	const [failure, setFailure] = useState<Failure | null>(null);
	const [undoStarted, setUndoStarted] = useState(false);
	// S106 F4-T02: a preview running as a background job, followed until it ends (also after a page reload).
	const [previewJob, setPreviewJob] = useState<ModelSpecImportPreviewJob | null>(null);
	const [activePreviewJobs, setActivePreviewJobs] = useState<ModelSpecImportPreviewJob[]>([]);
	const previewStopped = useRef(false);
	const followedJobRef = useRef("");

	const loadPlans = useCallback(async () => {
		const epoch = ++requestEpoch.current;
		setLoading(true);
		setFailure(null);
		try {
			const next = await listModelingImportContexts();
			if (requestEpoch.current !== epoch) return;
			setPlans(next);
			setPlanId((current) => (next.some((plan) => plan.id === current) ? current : next[0]?.id || ""));
		} catch (error) {
			if (requestEpoch.current !== epoch) return;
			setPlans([]);
			setPlanId("");
			setFailure(normalizeModelingRequestFailure(error, "模型导入环境读取失败。"));
		} finally {
			if (requestEpoch.current === epoch) setLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadPlans();
		return () => {
			requestEpoch.current += 1;
		};
	}, [loadPlans]);

	useEffect(() => {
		if (!restoredRunId || restoredRunRef.current === restoredRunId) return;
		restoredRunRef.current = restoredRunId;
		let active = true;
		setStarted(true);
		setBusy("refresh");
		setFailure(null);
		void getModelSpecImportPreviewRun(restoredRunId)
			.then(async (restoredPreview) => {
				if (!active) return;
				setPreview(restoredPreview);
				setSelected(restoredPreview.items.filter((item) => item.action !== "BLOCKED").map((item) => item.dbtUniqueId));
				setRequestedSelection(restoredPreview.items.map((item) => item.dbtUniqueId));
				setConflictResolutions(defaultImportConflictResolutions(restoredPreview));
				setFieldResolutions(fieldResolutionsFromPreview(restoredPreview));
				setStep(2);
				try {
					const restoredResult = await getModelSpecImportApplyResult(restoredRunId);
					if (active) {
						setResult(restoredResult);
						setStep(3);
					}
				} catch (error) {
					const status = Number((error as { response?: { status?: unknown } } | null)?.response?.status ?? 0);
					if (active && status !== 404) setFailure(normalizeModelingRequestFailure(error, "导入执行结果恢复失败。"));
				}
			})
			.catch((error) => {
				if (active) setFailure(normalizeModelingRequestFailure(error, "导入运行恢复失败。"));
			})
			.finally(() => {
				if (active) setBusy("");
			});
		return () => {
			active = false;
		};
	}, [restoredRunId]);

	useEffect(() => {
		if (!planId || !inspection) {
			setPlanContext(EMPTY_PLAN_CONTEXT);
			return;
		}
		const epoch = ++requestEpoch.current;
		void loadModelingImportContext(planId)
			.then((context) => {
				if (requestEpoch.current !== epoch) return;
				setPlanContext(context);
			})
			.catch((error) => {
				if (requestEpoch.current !== epoch) return;
				setPlanContext(EMPTY_PLAN_CONTEXT);
				setFailure(normalizeModelingRequestFailure(error, "数据域或来源基线读取失败。"));
			});
	}, [inspection, planId]);

	const packageDomains = useMemo(
		() =>
			Array.from(
				new Set(
					(inspection?.package.models || [])
						.map((model) => model.semantics?.domainCode?.trim() || model.dbtUniqueId)
						.filter((value): value is string => Boolean(value)),
				),
			),
		[inspection],
	);
	const groupKeys = useMemo(() => packageGroupKeys(inspection), [inspection]);
	const keyedOverrides = useMemo(
		() => applyKeyMappings(inspection, batch.effective, keyMappings, batch.custom, domainLevels),
		[inspection, batch.effective, keyMappings, batch.custom, domainLevels],
	);
	const requestDomainMappings = useMemo(
		() => effectiveDomainMappings(packageDomains, domainMappings, keyMappings),
		[packageDomains, domainMappings, keyMappings],
	);
	const projectKey = inspection?.package.dbt?.projectName || "";
	useEffect(() => {
		// Offer only mappings confirmed in earlier imports of this dbt project into this plan (no inference).
		if (!planId || !projectKey) return;
		let active = true;
		getModelSpecImportKeyMappings(planId, projectKey)
			.then((saved) => {
				if (active) setKeyMappings(retainAvailableKeyMappings(saved || {}, planContext));
			})
			.catch(() => undefined);
		return () => {
			active = false;
		};
	}, [planId, projectKey, planContext]);
	const previewRunId = preview?.runId || "";
	const applyRunning = step === 3 && result?.status === "RUNNING";
	useEffect(() => {
		// S106 F4-T02: apply runs in the background; follow the attempt until it reaches a terminal state.
		if (!applyRunning || !previewRunId) return;
		let active = true;
		const timer = window.setTimeout(() => {
			getModelSpecImportApplyResult(previewRunId)
				.then((next) => {
					if (active) setResult(next);
				})
				.catch(() => undefined);
		}, APPLY_POLL_INTERVAL_MS);
		return () => {
			active = false;
			window.clearTimeout(timer);
		};
	}, [applyRunning, previewRunId, result]);
	const [importBuildModels, setImportBuildModels] = useState<ModelSpecView[]>([]);
	// S106 F6-T01: build an import batch through the existing batch build dialog (dependency closure,
	// materialization plan, build attempts and quality/release flow stay with their current owners).
	const openImportBuild = async (modelSpecIds: string[]) => {
		const targetPlanId = preview?.planId || planId;
		if (!targetPlanId || !modelSpecIds.length) return;
		setFailure(null);
		try {
			const wanted = new Set(modelSpecIds);
			const models = (await listModelSpecs({ planId: targetPlanId })).filter((model) => wanted.has(model.id));
			if (!models.length) {
				setFailure(normalizeModelingRequestFailure(new Error("missing"), "未找到本次导入的模型，请刷新后重试。"));
				return;
			}
			setImportBuildModels(models);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "读取本次导入的模型失败。"));
		}
	};
	const resolvedSourceMappings = useMemo(
		() =>
			inspection
				? resolveImportSourceReadiness(inspection.package, selected, planContext.sources, sourceMappings).mappings
				: sourceMappings,
		[inspection, selected, planContext.sources, sourceMappings],
	);
	const previewIssues = previewReadinessIssues({
		inspection,
		planId,
		selected,
		packageDomains,
		domainMappings: requestDomainMappings,
		semanticOverrides: keyedOverrides,
		sources: planContext.sources,
		sourceMappings: resolvedSourceMappings,
	});
	const hasRetryableResult = Boolean(
		(result?.overallRun?.items || result?.items || []).some((item) =>
			item.issues.some((issue) => issue.retryable === true),
		),
	);
	const undoTargets = (result?.overallRun?.items || result?.items || []).filter((item) =>
		canUndoImportItem(item.status),
	);
	const undoPins = undoTargets.reduce<Record<string, ModelSpecImportRevisionPins>>((pins, item) => {
		if (
			item.revision != null &&
			item.modelChecksum &&
			item.implementationRevision != null &&
			item.implementationChecksum
		) {
			pins[item.dbtUniqueId] = {
				modelRevision: item.revision,
				modelChecksum: item.modelChecksum,
				implementationRevision: item.implementationRevision,
				implementationChecksum: item.implementationChecksum,
			};
		}
		return pins;
	}, {});
	const canForwardUndo = undoTargets.length > 0 && Object.keys(undoPins).length === undoTargets.length;

	const reset = () => {
		requestEpoch.current += 1;
		setStarted(false);
		setStep(0);
		setArchive(null);
		setInspection(null);
		setPreview(null);
		setResult(null);
		setSelected([]);
		setRequestedSelection([]);
		setDomainMappings({});
		setKeyMappings({});
		setDomainLevels({});
		setSourceMappings({});
		setRenameMappings([]);
		setSemanticOverrides({});
		batch.reset();
		setConflictResolutions({});
		setFieldResolutions({});
		setFailure(null);
		setBusy("");
		setUndoStarted(false);
		restoredRunRef.current = "";
		const next = new URLSearchParams(searchParams);
		next.delete("importRunId");
		setSearchParams(next, { replace: true });
	};

	const inspectArchive = async () => {
		if (!archive) return;
		setBusy("inspect");
		setFailure(null);
		try {
			const next = await inspectDbtModelArchive(archive);
			setInspection(next);
			setSelected(
				next.package.models
					.filter((model) => isInspectionCandidateSelectable(next, model.dbtUniqueId))
					.map((model) => model.dbtUniqueId),
			);
			setSemanticOverrides(initialImportOverrides(next));
			batch.reset();
			setDomainMappings({});
			setKeyMappings({});
		setDomainLevels({});
			setSourceMappings({});
			setStep(1);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "dbt ZIP 检查失败。"));
		} finally {
			setBusy("");
		}
	};

	const createPreview = async () => {
		if (!canMaintain || busy || !inspection || previewIssues.length) return;
		setBusy("preview");
		setFailure(null);
		try {
			previewStopped.current = false;
			const next = await runPreviewJob({
				...previewPackageReference(inspection),
				inspectionProof: inspection.inspectionProof,
				context: {
					planId,
					domainMappings: requestDomainMappings,
					sourceMappings: resolvedSourceMappings,
					keyMappings: previewKeyMappings(keyMappings),
				},
				selectedUniqueIds: selected,
				semanticOverrides: Object.values(keyedOverrides).filter((item) => selected.includes(item.modelUniqueId)),
				renameMappings: renameMappingRequests(renameMappings),
				fieldResolutions: fieldResolutionRequests(fieldResolutions),
			}, {
				onJob: (job) => {
					setPreviewJob(job);
					followedJobRef.current = job.jobId;
					if (searchParams.get("importPreviewJobId") !== job.jobId) {
						const params = new URLSearchParams(searchParams);
						params.set("importPreviewJobId", job.jobId);
						setSearchParams(params, { replace: true });
					}
				},
				isStopped: () => previewStopped.current,
			});
			setRequestedSelection(selected);
			setSelected(next.items.filter((item) => item.action !== "BLOCKED").map((item) => item.dbtUniqueId));
			setPreview(next);
			restoredRunRef.current = next.runId;
			const params = new URLSearchParams(searchParams);
			params.set("importRunId", next.runId);
			params.delete("importPreviewJobId");
			setSearchParams(params, { replace: true });
			setConflictResolutions(defaultImportConflictResolutions(next));
			setFieldResolutions(fieldResolutionsFromPreview(next));
			setStep(2);
		} catch (error) {
			if (!(error instanceof PreviewJobCancelled)) setFailure(normalizeModelingRequestFailure(error, "导入预览生成失败。"));
		} finally {
			setPreviewJob(null);
			setBusy("");
		}
	};

	const cancelPreviewJob = async () => {
		previewStopped.current = true;
		if (previewJob) await cancelModelSpecImportPreviewJob(previewJob.jobId).catch(() => undefined);
	};

	// A reloaded page resumes the job named in the URL; on success the existing run restore takes over.
	useEffect(() => {
		if (!followedJobId || restoredRunId || followedJobRef.current === followedJobId) return;
		followedJobRef.current = followedJobId;
		previewStopped.current = false;
		setStarted(true);
		setBusy("preview");
		setFailure(null);
		followPreviewJob(followedJobId, { onJob: setPreviewJob, isStopped: () => previewStopped.current })
			.then((next) => {
				const params = new URLSearchParams(window.location.search);
				params.set("importRunId", next.runId);
				params.delete("importPreviewJobId");
				setSearchParams(params, { replace: true });
			})
			.catch((error) => {
				if (!(error instanceof PreviewJobCancelled)) setFailure(normalizeModelingRequestFailure(error, "导入预览生成失败。"));
				const params = new URLSearchParams(window.location.search);
				params.delete("importPreviewJobId");
				setSearchParams(params, { replace: true });
			})
			.finally(() => {
				setPreviewJob(null);
				setBusy("");
			});
	}, [followedJobId, restoredRunId, setSearchParams]);

	// Offer to return to previews still running in the background (another tab, or before a reload).
	useEffect(() => {
		if (restoredRunId || followedJobId) return;
		let active = true;
		listMyModelSpecImportPreviewJobs()
			.then((jobs) => {
				if (active) setActivePreviewJobs(jobs.filter(isActivePreviewJob));
			})
			.catch(() => undefined);
		return () => {
			active = false;
		};
	}, [restoredRunId, followedJobId]);

	const applyPreview = async () => {
		if (!canMaintain || busy || !selected.length || preview?.status !== "PREVIEWED") return;
		setBusy("apply");
		setFailure(null);
		const request = {
			runId: preview.runId,
			previewHash: preview.previewHash,
			selectedUniqueIds: selected,
			idempotencyKey: crypto.randomUUID(),
			conflictResolutions,
		};
		try {
			let next: ModelSpecImportApplyResult;
			try {
				next = await applyModelSpecImport(request);
			} catch (error) {
				if (!isApplyOutcomeUnknown(error)) throw error;
				// Same idempotency key: the server returns the running or finished attempt instead of applying twice.
				next = await applyModelSpecImport(request);
			}
			setResult(next);
			setUndoStarted(false);
			setStep(3);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "导入执行失败。"));
		} finally {
			setBusy("");
		}
	};

	const forwardUndo = async () => {
		if (!result || !canForwardUndo || undoStarted) return;
		if (!window.confirm("将为本次导入追加前向恢复修订；历史记录不会删除。是否继续？")) return;
		setBusy("undo");
		setFailure(null);
		try {
			setResult(
				await forwardUndoModelSpecImport({
					targetAttemptId: result.attemptId,
					selectedItemIds: [],
					expectedCurrentRevisions: undoPins,
					idempotencyKey: crypto.randomUUID(),
				}),
			);
			setUndoStarted(true);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "前向撤销未能启动。"));
		} finally {
			setBusy("");
		}
	};

	const refreshResult = async () => {
		if (!preview) return;
		setBusy("refresh");
		setFailure(null);
		try {
			setResult(await getModelSpecImportApplyResult(preview.runId));
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "导入结果刷新失败。"));
		} finally {
			setBusy("");
		}
	};

	const retry = async () => {
		if (!preview) return;
		setBusy("retry");
		setFailure(null);
		try {
			setResult(
				await retryModelSpecImport(preview.runId, {
					previewHash: preview.previewHash,
					idempotencyKey: crypto.randomUUID(),
				}),
			);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "失败对象重试未能启动。"));
		} finally {
			setBusy("");
		}
	};

	return (
		<main className="dmx-page dmx-reverse-page">
			<PageHeader
				description={
					advancedIntent
						? "导入与逆向建模共用同一 dbt ZIP 检查、预览和应用链路；DBT_BACKED 结果进入模型级高级加工配置。"
						: route.description
				}
				title={advancedIntent ? "高级 dbt 包导入" : "逆向建模"}
				trail="数据建模 / 维度建模"
			/>
			{!started ? (
				<section className="dmx-reverse-entry">
					<div className="dmx-reverse-mark">
						<RotateCcw size={35} />
					</div>
					<h2>逆向建模</h2>
					<p>导入外部 dbt 项目 ZIP，经检查与预览后生成统一模型草稿；导入完成后可继续使用可视化模式或代码模式编辑。</p>
					<Button
						disabled={!canMaintain}
						primary
						onClick={() => setStarted(true)}
						title={canMaintain ? undefined : "当前账号无模型导入权限"}
					>
						快速开始
					</Button>
					{!loading && !plans.length ? (
						<p className="dmx-capability-note">可以先检查 dbt 包；生成导入预览前需初始化数仓规划。</p>
					) : null}
					{!canMaintain ? <p className="dmx-capability-note">当前账号只有查看权限，不能发起 dbt 包导入。</p> : null}
				</section>
			) : (
				<section className="dmx-reverse-wizard">
					<div className="dmx-stepper">
						{steps.map((label, index) => (
							<div className={`${index === step ? "active" : ""}${index < step ? " complete" : ""}`} key={label}>
								<span>{index < step ? <Check size={15} /> : index + 1}</span>
								<strong>{label}</strong>
							</div>
						))}
					</div>
					<div className="dmx-wizard-body">
						{failure ? (
							<RequestState
								description={failure.message}
								kind={failure.kind === "permission" ? "permission" : "error"}
								title="当前操作未完成"
							/>
						) : null}
						{busy === "preview" ? (
							<output>
								{previewJobProgressText(previewJob)}{" "}
								{previewJob ? <Button onClick={() => void cancelPreviewJob()}>取消预览</Button> : null}
								{previewJob ? <span>（可离开页面，稍后回到本页继续查看）</span> : null}
							</output>
						) : null}
						{!busy && step < 2 && activePreviewJobs.length ? (
							<output>
								有 {activePreviewJobs.length} 个导入预览正在后台生成。{" "}
								<Button
									onClick={() => {
										const params = new URLSearchParams(searchParams);
										params.set("importPreviewJobId", activePreviewJobs[0].jobId);
										setSearchParams(params, { replace: true });
										setActivePreviewJobs([]);
									}}
								>
									继续查看
								</Button>
							</output>
						) : null}
						{step === 2 && preview && preview.status !== "PREVIEWED" ? (
							<p role="alert">
								当前预览不可执行。请根据下方原因处理冲突或阻断项，返回上一步重新生成预览；预览过期时也需重新生成。
							</p>
						) : null}
						{step === 0 ? (
							<>
								<StrategyStep archive={archive} onArchive={setArchive} />
								<ReverseImportOfflineKit canMaintain={canMaintain} initialPlanId={planId} plans={plans} />
							</>
						) : step === 1 && inspection ? (
							<ConfirmStep
								domainMappings={domainMappings}
								domains={planContext.domains}
								inspection={inspection}
								onPlanId={(id) => {
									setPlanId(id);
									setSourceMappings({});
									setDomainMappings({});
									setKeyMappings({});
		setDomainLevels({});
									batch.reset();
									setSemanticOverrides((current) =>
										Object.fromEntries(
											Object.entries(current).map(([key, value]) => [
												key,
												{ ...value, businessProcessId: undefined, dataMartId: undefined, subjectDomainId: undefined },
											]),
										),
									);
								}}
								onDomainMapping={(code, value) => setDomainMappings((current) => ({ ...current, [code]: value }))}
								onRenameMappings={setRenameMappings}
								onSelected={setSelected}
								onSemanticOverride={(id, value) => {
									batch.customize(id);
									setSemanticOverrides((current) => ({ ...current, [id]: value }));
								}}
								onSourceMapping={(code, value) => setSourceMappings((current) => ({ ...current, [code]: value }))}
								planId={planId}
								plans={plans}
								plansLoading={loading}
								planInitializer={
									<ReverseModelingPlanInitializer
										onInitialized={async (id) => {
											setPlanId(id);
											await loadPlans();
										}}
										onOpenWorkbench={() => navigate(dataModelingPath("dimensions", "workbench"))}
									/>
								}
								selected={selected}
								renameMappings={renameMappings}
								semanticOverrides={keyedOverrides}
								keyMappingPanel={
									<>
									<ReverseImportSheetPanel
										context={planContext}
										effective={keyedOverrides}
										inspection={inspection}
										onApply={(changes) => {
											for (const id of Object.keys(changes)) batch.customize(id);
											setSemanticOverrides((current) => ({ ...current, ...changes }));
										}}
									/>
									<ReverseImportKeyMappings
										keys={groupKeys}
										context={planContext}
										mappings={keyMappings}
										domainLevels={domainLevels}
										onDomainLevelChange={(key, level) => setDomainLevels((current) => ({ ...current, [key]: level }))}
										onChange={(type, key, target) =>
											setKeyMappings((current) => ({
												...current,
												[type]: { ...(current[type] || {}), [key]: target },
											}))
										}
									/>
									</>
								}
								batchControls={{
									defaults: batch.defaults,
									custom: batch.custom,
									onInherit: batch.inherit,
									onChange: (next) => {
										if (next.domainId !== batch.defaults.domainId) {
											setDomainMappings(Object.fromEntries(packageDomains.map((code) => [code, next.domainId])));
											setSemanticOverrides((current) =>
												Object.fromEntries(
													Object.entries(current).map(([id, value]) => [
														id,
														{ ...value, businessProcessId: undefined },
													]),
												),
											);
										}
										batch.setDefaults(next);
									},
								}}
								onSourcesChanged={(sources, sourcePlanId) => {
									if (sourcePlanId === planId) setPlanContext((current) => ({ ...current, sources }));
								}}
								sourceMappings={resolvedSourceMappings}
								sources={planContext.sources}
								businessProcesses={planContext.businessProcesses}
								dataMarts={planContext.dataMarts}
								subjectDomains={planContext.subjectDomains}
							/>
						) : step === 2 && preview ? (
							<GenerateStep
								conflictResolutions={conflictResolutions}
								onConflictResolution={(id, value) => setConflictResolutions((current) => ({ ...current, [id]: value }))}
								fieldResolutions={fieldResolutions}
								onFieldResolution={(id, path, value) =>
									setFieldResolutions((current) => ({ ...current, [id]: { ...(current[id] || {}), [path]: value } }))
								}
								onRepreview={canMaintain ? () => void createPreview() : undefined}
								repreviewing={busy === "preview"}
								preview={preview}
								requestedSelection={requestedSelection}
								selected={selected}
								planId={planId}
								projectKey={projectKey}
								canMaintain={canMaintain}
							/>
						) : step === 3 && result ? (
							<CompleteStep
								onCancelApply={
									canMaintain && preview
										? () =>
												void cancelModelSpecImportApply(preview.runId)
													.then(setResult)
													.catch((error) => setFailure(normalizeModelingRequestFailure(error, "取消应用失败。")))
										: undefined
								}
								onBuildImported={canMaintain ? (ids) => void openImportBuild(ids) : undefined}
								onOpenWorkbench={() => navigate(dataModelingPath("dimensions", "workbench"))}
								onOpenAdvanced={(modelSpecId) =>
									navigate(
										`${dataModelingPath("dimensions", "workbench")}?modelSpecId=${encodeURIComponent(modelSpecId)}&open=advanced`,
									)
								}
								preview={preview}
								result={result}
							/>
						) : (
							<RequestState description="上一步尚未返回有效结果。" kind="empty" title="暂无可展示内容" />
						)}
					</div>
					{step === 1 && inspection && previewIssues.length ? (
						<section className="dmx-reverse-readiness" aria-label="生成预览前待完成" role="status">
							<strong>生成预览前还需完成</strong>
							<ul>
								{previewIssues.map((issue) => (
									<li key={issue}>{issue}</li>
								))}
							</ul>
						</section>
					) : null}
					{preview &&
					canMaintain &&
					(preview.items.some((item) => item.issues.some((issue) => issue.code === "MODEL_IMPORT_MODEL_ARCHIVED")) ||
						(result?.summary.skipped || 0) > 0) ? (
						<ReverseImportRecoveryPanel
							key={`${preview.runId}:${preview.planId || planId}`}
							planId={preview.planId || planId}
							projectKey={inspection?.package.dbt.projectName || preview.items[0]?.dbtUniqueId.split(".")[1] || ""}
							disabled={Boolean(busy)}
							onBusy={(value) => setBusy(value ? "recovery" : "")}
							onReset={() => {
								setPreview(null);
								setResult(null);
								setSelected(requestedSelection);
								setStep(inspection ? 1 : 0);
								const params = new URLSearchParams(searchParams);
								params.delete("importRunId");
								restoredRunRef.current = "";
								setSearchParams(params, { replace: true });
							}}
						/>
					) : null}
					<footer className="dmx-wizard-actions">
						<Button disabled={Boolean(busy)} onClick={reset}>
							取消
						</Button>
						{step > 0 && step < 3 ? (
							<Button
								disabled={Boolean(busy)}
								onClick={() => {
									if (step === 2) setSelected(requestedSelection);
									setStep((current) => current - 1);
								}}
							>
								上一步
							</Button>
						) : null}
						{step === 0 ? (
							<Button
								disabled={!canMaintain || !archive || Boolean(busy)}
								primary
								onClick={() => void inspectArchive()}
							>
								{busy === "inspect" ? "正在检查…" : "开始识别"}
							</Button>
						) : null}
						{step === 1 ? (
							<Button
								disabled={!canMaintain || previewIssues.length > 0 || Boolean(busy)}
								primary
								title={previewIssues.length ? previewIssues.join("；") : undefined}
								onClick={() => void createPreview()}
							>
								{busy === "preview" ? "正在预览…" : "生成预览"}
							</Button>
						) : null}
						{step === 2 ? (
							<Button
								disabled={!canMaintain || preview?.status !== "PREVIEWED" || !selected.length || Boolean(busy)}
								primary
								onClick={() => void applyPreview()}
							>
								{busy === "apply" ? "正在生成…" : "生成模型"}
							</Button>
						) : null}
						{step === 3 && result?.status === "RUNNING" ? (
							<Button disabled={!canMaintain || Boolean(busy)} primary onClick={() => void refreshResult()}>
								{busy === "refresh" ? "刷新中…" : "刷新结果"}
							</Button>
						) : null}
						{step === 3 && result && ["PARTIAL", "FAILED", "BLOCKED"].includes(result.status) ? (
							<Button
								disabled={!canMaintain || Boolean(busy) || !hasRetryableResult}
								primary
								title={
									hasRetryableResult
										? "仅重试服务端判定为可重试的失败对象"
										: "当前失败项均不可重试，请按失败原因修复后重新预览"
								}
								onClick={() => void retry()}
							>
								{busy === "retry" ? "重试中…" : "重试失败对象"}
							</Button>
						) : null}
						{step === 3 && result && result.status !== "RUNNING" && !undoStarted ? (
							<Button
								disabled={!canMaintain || Boolean(busy) || !canForwardUndo}
								title={canForwardUndo ? "追加恢复修订，不删除历史" : "结果缺少完整修订固定记录，不能安全撤销"}
								onClick={() => void forwardUndo()}
							>
								{busy === "undo" ? "撤销中…" : "前向撤销本次导入"}
							</Button>
						) : null}
						{step === 3 && result && result.status !== "RUNNING" ? (
							<Button primary onClick={reset}>
								返回逆向建模
							</Button>
						) : null}
					</footer>
				</section>
			)}
			{importBuildModels.length ? (
				<ModelPublishDialog
					canMaintain={canMaintain}
					mode="build"
					models={importBuildModels}
					onClose={() => setImportBuildModels([])}
				/>
			) : null}
		</main>
	);
}

function GenerateStep({
	preview,
	conflictResolutions,
	onConflictResolution,
	fieldResolutions,
	onFieldResolution,
	onRepreview,
	repreviewing,
	requestedSelection,
	selected,
	planId,
	projectKey,
	canMaintain,
}: {
	preview: ModelSpecImportPreview;
	conflictResolutions: Record<string, ModelSpecImportConflictResolution>;
	onConflictResolution: (id: string, value: ModelSpecImportConflictResolution) => void;
	fieldResolutions: FieldResolutions;
	onFieldResolution: (id: string, path: string, value: ModelSpecImportFieldResolution) => void;
	onRepreview?: () => void;
	repreviewing: boolean;
	requestedSelection: string[];
	selected: string[];
	planId: string;
	projectKey: string;
	canMaintain: boolean;
}) {
	return (
		<>
			<div className="dmx-wizard-heading">
				<div>
					<h3>导入预览</h3>
					<p>这是服务端预检查结果；应用后只生成或更新草稿，不自动发布和构建。</p>
				</div>
				<Status tone={preview.summary.blocked ? "danger" : "success"}>
					可处理 {preview.summary.ready} / {preview.summary.total}
				</Status>
			</div>
			<div className="dmx-summary-line">
				<Status tone="success">新建 {preview.summary.create}</Status>
				<Status tone="info">更新 {preview.summary.update}</Status>
				<Status>跳过 {preview.summary.skip}</Status>
				<Status tone={preview.summary.conflict ? "warning" : "neutral"}>冲突 {preview.summary.conflict}</Status>
				<Status tone={preview.summary.blocked ? "danger" : "neutral"}>阻断 {preview.summary.blocked}</Status>
			</div>
			{preview.summary.notIncluded?.length ? (
				<section className="dmx-import-batch-settings" aria-label="本包未包含的模型">
					<h4>本包未包含（{preview.summary.notIncluded.length} 个）</h4>
					<p>
						这些模型此前由同一 dbt 项目导入到当前规划，本次包中没有。它们不会被修改或下线；如需下线，请在包内用 dts_retire.yml
						显式声明。
					</p>
					<pre className="dmx-table-issues">{preview.summary.notIncluded.join("\n")}</pre>
				</section>
			) : null}
			<ReverseImportRetirements
				canMaintain={canMaintain}
				declared={preview.summary.retireDeclared || []}
				planId={planId}
				projectKey={projectKey}
			/>
			{fieldResolutionsChanged(preview, fieldResolutions) ? (
				<p role="alert">
					治理字段的选择已修改，重新预览后生效。{" "}
					{onRepreview ? (
						<Button disabled={repreviewing} onClick={onRepreview}>
							{repreviewing ? "预览中…" : "按所选重新预览"}
						</Button>
					) : null}
				</p>
			) : null}
			<PreviewItemsTable
				conflictResolutions={conflictResolutions}
				onConflictResolution={onConflictResolution}
				fieldResolutions={fieldResolutions}
				onFieldResolution={onFieldResolution}
				preview={preview}
				requestedSelection={requestedSelection}
				selected={selected}
			/>
		</>
	);
}

function PreviewItemsTable({
	preview,
	selected,
	requestedSelection,
	conflictResolutions,
	onConflictResolution,
	fieldResolutions,
	onFieldResolution,
}: {
	preview: ModelSpecImportPreview;
	selected: string[];
	requestedSelection: string[];
	conflictResolutions: Record<string, ModelSpecImportConflictResolution>;
	onConflictResolution: (id: string, value: ModelSpecImportConflictResolution) => void;
	fieldResolutions: FieldResolutions;
	onFieldResolution: (id: string, path: string, value: ModelSpecImportFieldResolution) => void;
}) {
	const [changedOnly, setChangedOnly] = useState(false);
	const [sqlItem, setSqlItem] = useState("");
	const rows = useMemo(
		() =>
			preview.items
				.filter((item) => !changedOnly || isReviewableAction(item.action))
				.map((item) => ({ key: item.dbtUniqueId, item })),
		[preview.items, changedOnly],
	);
	const columns = useMemo<CompactColumns<(typeof rows)[number]>>(
		() => [
			{ title: "对象", key: "object", render: (_, { item }) => item.dbtUniqueId },
			{
				title: "选择来源",
				key: "selection",
				render: (_, { item }) => (
					<Status
						tone={
							!selected.includes(item.dbtUniqueId)
								? "danger"
								: requestedSelection.includes(item.dbtUniqueId)
									? "info"
									: "warning"
						}
					>
						{!selected.includes(item.dbtUniqueId)
							? "不可应用"
							: requestedSelection.includes(item.dbtUniqueId)
								? "用户选择"
								: "依赖闭包补充"}
					</Status>
				),
			},
			{
				title: "动作",
				key: "action",
				render: (_, { item }) => (
					<Status tone={item.action === "BLOCKED" ? "danger" : item.action === "CONFLICT" ? "warning" : "info"}>
						{item.action}
					</Status>
				),
			},
			{ title: "转换模式", key: "conversionMode", render: (_, { item }) => item.conversionMode },
			{
				title: "变化",
				key: "changes",
				render: (_, { item }) => {
					const lines = changeSummaryLines(item.changeSummary);
					const conflicts = item.changeSummary?.governanceConflicts || [];
					if (!lines.length && !conflicts.length) return "—";
					return (
						<>
							{lines.length ? <pre className="dmx-table-issues">{lines.join("\n")}</pre> : null}
							{item.changeSummary?.implementationChanged ? (
								<Button onClick={() => setSqlItem(item.dbtUniqueId)}>SQL 对比</Button>
							) : null}
							{conflicts.map((conflict) => (
								<label className="dmx-governance-conflict" key={conflict.path}>
									<span>
										{governanceConflictLabel(conflict.path)}：平台 {governanceValue(conflict.current)}，包{" "}
										{governanceValue(conflict.incoming)}
									</span>
									<select
										aria-label={`${item.dbtUniqueId} ${governanceConflictLabel(conflict.path)}`}
										onChange={(event) =>
											onFieldResolution(item.dbtUniqueId, conflict.path, event.target.value as ModelSpecImportFieldResolution)
										}
										value={fieldResolutions[item.dbtUniqueId]?.[conflict.path] || conflict.resolution}
									>
										<option value="KEEP_CURRENT">保留平台值</option>
										<option value="ACCEPT_INCOMING">采用包值</option>
									</select>
								</label>
							))}
						</>
					);
				},
			},
			{
				title: "冲突处理",
				key: "conflict",
				render: (_, { item }) =>
					item.action === "CONFLICT" ? (
						<select
							onChange={(event) => {
								const value = event.target.value as ModelSpecImportConflictResolution;
								// S106 F5-T02: overwriting a platform-maintained model and returning it offline is confirmed and audited.
								if (
									value === "ACCEPT_INCOMING" &&
									item.issues.some((issue) => issue.code === "MODEL_IMPORT_PLATFORM_MAINTAINED") &&
									!window.confirm(
										"该模型已转为平台维护。采用导入版本会以包内容覆盖平台修改，并恢复为离线维护；该操作会记录审计。是否继续？",
									)
								) {
									return;
								}
								onConflictResolution(item.dbtUniqueId, value);
							}}
							value={conflictResolutions[item.dbtUniqueId] || "KEEP_CURRENT"}
						>
							<option value="KEEP_CURRENT">保留当前</option>
							<option value="ACCEPT_INCOMING">采用导入版本</option>
							<option value="CANCEL">取消该对象</option>
						</select>
					) : (
						"—"
					),
			},
			{
				title: "原因与处理建议",
				key: "issues",
				render: (_, { item }) => <pre className="dmx-table-issues">{issueText(item.issues)}</pre>,
			},
		],
		[conflictResolutions, fieldResolutions, onConflictResolution, onFieldResolution, requestedSelection, selected],
	);
	const list = useImportListPaging(rows, ({ item }) => [
		item.dbtUniqueId,
		item.action,
		item.conversionMode,
		...(item.issues || []).map((issue) => issue.code),
	]);
	return (
		<>
			<label>
				<input checked={changedOnly} onChange={(event) => setChangedOnly(event.target.checked)} type="checkbox" />{" "}
				只看有变化的模型（隐藏未变化的 SKIP）
			</label>
			{list.filter}
			<CompactTable columns={columns} dataSource={list.rows} pagination={list.pagination} rowKey="key" />
			{sqlItem ? (
				<ReverseImportSqlComparison dbtUniqueId={sqlItem} onClose={() => setSqlItem("")} runId={preview.runId} />
			) : null}
		</>
	);
}

function CompleteStep({
	preview,
	result,
	onOpenAdvanced,
	onOpenWorkbench,
	onBuildImported,
	onCancelApply,
}: {
	preview: ModelSpecImportPreview | null;
	result: ModelSpecImportApplyResult;
	onOpenAdvanced: (modelSpecId: string) => void;
	onOpenWorkbench: () => void;
	onBuildImported?: (modelSpecIds: string[]) => void;
	onCancelApply?: () => void;
}) {
	const summary = result.overallRun?.summary || result.summary;
	const items = result.overallRun?.items || result.items;
	const presentation = importResultPresentation(result);
	return (
		<div className="dmx-complete-result">
			<span>
				<Check size={28} />
			</span>
			<h3>{presentation.title}</h3>
			{presentation.description ? <p>{presentation.description}</p> : null}
			<div className="dmx-summary-line">
				<Status tone="success">成功 {summary.succeeded}</Status>
				<Status tone="info">新建 {summary.created}</Status>
				<Status tone="info">更新 {summary.updated}</Status>
				<Status>跳过 {summary.skipped}</Status>
				<Status tone={summary.failed ? "danger" : "neutral"}>失败 {summary.failed}</Status>
				<Status tone={summary.blocked ? "danger" : "neutral"}>阻断 {summary.blocked}</Status>
			</div>
			{onCancelApply && result.status === "RUNNING" ? (
				<p>
					<Button onClick={onCancelApply}>取消应用</Button> 已开始的模型会完成，尚未开始的模型标为已取消，之后可重试继续。
				</p>
			) : null}
			{items.length ? <CompleteItemsTable items={items} onOpenAdvanced={onOpenAdvanced} preview={preview} /> : null}
			{items.length && result.status !== "RUNNING" ? (
				<Button
					onClick={() => {
						const blob = new Blob([exportApplyResultsCsv(items)], { type: "text/csv;charset=utf-8" });
						const url = URL.createObjectURL(blob);
						const link = document.createElement("a");
						link.href = url;
						link.download = `import-result-${preview?.runId || "run"}.csv`;
						document.body.appendChild(link);
						link.click();
						link.remove();
						URL.revokeObjectURL(url);
					}}
				>
					导出结果 CSV
				</Button>
			) : null}
			<Button disabled={!presentation.canOpenWorkbench} onClick={onOpenWorkbench}>
				打开模型工作台
			</Button>
			{onBuildImported && result.status !== "RUNNING" && importedModelIdsForBuild(items).length ? (
				<Button onClick={() => onBuildImported(importedModelIdsForBuild(items))} primary>
					构建本次导入的 {importedModelIdsForBuild(items).length} 个模型
				</Button>
			) : null}
		</div>
	);
}

function CompleteItemsTable({
	items,
	preview,
	onOpenAdvanced,
}: {
	items: ModelSpecImportApplyResult["items"];
	preview: ModelSpecImportPreview | null;
	onOpenAdvanced: (modelSpecId: string) => void;
}) {
	const rows = useMemo(
		() => items.map((item) => ({ key: `${item.sequence || 0}-${item.dbtUniqueId}`, item })),
		[items],
	);
	const columns = useMemo<CompactColumns<(typeof rows)[number]>>(
		() => [
			{ title: "对象", key: "object", render: (_, { item }) => item.dbtUniqueId },
			{
				title: "结果",
				key: "status",
				render: (_, { item }) => (
					<Status tone={["FAILED", "BLOCKED"].includes(item.status) ? "danger" : "success"}>{item.status}</Status>
				),
			},
			{
				title: "模型",
				key: "modelSpecId",
				render: (_, { item }) => item.modelSpecId || "—",
			},
			{
				title: "版本",
				key: "revision",
				render: (_, { item }) => (item.revision ? `r${item.revision}` : "—"),
			},
			{
				title: "失败原因",
				key: "issues",
				render: (_, { item }) => <pre className="dmx-table-issues">{issueText(item.issues)}</pre>,
			},
			{
				title: "后续操作",
				key: "actions",
				render: (_, { item }) =>
					isAdvancedDbtImportResult(preview, item) && item.modelSpecId ? (
						<Button onClick={() => item.modelSpecId && onOpenAdvanced(item.modelSpecId)}>进入模型代码模式</Button>
					) : (
						"—"
					),
			},
		],
		[onOpenAdvanced, preview],
	);
	const list = useImportListPaging(rows, ({ item }) => [
		item.dbtUniqueId,
		item.status,
		item.modelSpecId,
		...(item.issues || []).map((issue) => issue.code),
	]);
	return (
		<div className="dmx-table-scroll">
			{list.filter}
			<CompactTable columns={columns} dataSource={list.rows} pagination={list.pagination} rowKey="key" />
		</div>
	);
}
