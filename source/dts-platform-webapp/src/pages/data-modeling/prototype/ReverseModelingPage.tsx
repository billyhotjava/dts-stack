import { batchDomainModelIds, clearImportDomainProcesses } from "./ReverseImportDomainDefaults";
import { GenerateStep } from "./ReverseImportGenerateStep";
import { CompleteStep } from "./ReverseImportCompleteStep";
import { Check, RotateCcw } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import {
	applyModelSpecImport,
	type DbtArchiveInspection,
	forwardUndoModelSpecImport,
	getModelSpecImportApplyResult,
	getModelSpecImportPreviewRun,
	isApplyOutcomeUnknown,
	type ModelSpecImportApplyResult,
	type ModelSpecImportConflictResolution,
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
import {
	loadModelingImportContext,
	type ModelingImportContext,
} from "@/api/services/modelingImportContextService";
import { dataModelingPath } from "../navigation";
import type { DataModelingRoute } from "../types";
import { Button, PageHeader, RequestState } from "./PrototypePrimitives";
import {
	ConfirmStep,
	PreviewReadiness,
	previewReadinessIssues,
	StrategyStep,
	summarizeReadinessIssues,
} from "./ReverseModelingInspectionSteps";
import {
	defaultImportConflictResolutions,
	type RenameMapping,
	renameMappingRequests,
} from "./services/modelImportUiState";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { isInspectionCandidateSelectable } from "./services/reverseModelingInspection";
import { useReverseImportDepartment } from "./useReverseImportDepartment";
import { useDataModelingMenuGrant } from "./useDataModelingMenuGrant";
import { resolveImportSourceReadiness } from "./services/importSourceMapping";
import { initialImportOverrides, resolveImportDefaults, useImportBatchSettings } from "./ReverseImportBatchSettings";
import { restoreImportInheritance } from "./ReverseImportValueSources";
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
	fieldResolutionRequests,
	fieldResolutionsChanged,
	fieldResolutionsFromPreview,
} from "./ReverseImportChangeSummary";
import { useReverseImportInspection } from "./useReverseImportInspection";
import { ReverseImportInspectionProgress } from "./ReverseImportInspectionProgress";
import { ReverseImportDeliveryDialog } from "./ReverseImportDeliveryDialog";
import { ReverseImportDeliveryHistory } from "./ReverseImportDeliveryHistory";
import { ReverseImportOfflineKit } from "./ReverseImportOfflineKit";
import { followApplyResult } from "./services/importApplyPolling";
import {
	followPreviewJob,
	isActivePreviewJob,
	PreviewJobCancelled,
	previewJobProgressText,
	runPreviewJob,
} from "./services/importPreviewJob";
import { ReverseImportWorksheets } from "./ReverseImportWorksheets";
import { useImportUpstreamFloors } from "./useImportUpstreamFloors";
import { ReverseImportRecoveryPanel } from "./ReverseImportRecoveryPanel";
import { canUndoImportItem } from "./services/importResultPresentation";

const steps = ["逆向策略", "确认模型信息", "生成模型", "完成"];

type Failure = { kind: "permission" | "request"; message: string };
const EMPTY_PLAN_CONTEXT: ModelingImportContext = {
	domains: [], sources: [], businessProcesses: [], dataMarts: [], subjectDomains: [],
};

export function ReverseModelingPage({ route: _route }: { route: DataModelingRoute }) {
	const canMaintain = useDataModelingMenuGrant();
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const restoredRunId = searchParams.get("importRunId") || "";
	const followedJobId = searchParams.get("importPreviewJobId") || "";
	const advancedIntent = searchParams.get("intent") === "advanced";
	const restoredRunRef = useRef("");
	const [started, setStarted] = useState(false);
	const [step, setStep] = useState(0);
	const department = useReverseImportDepartment();
	const { plans, loading } = department;
	const [inspectionPlanId, setInspectionPlanId] = useState("");
	const [planContext, setPlanContext] = useState<ModelingImportContext>(EMPTY_PLAN_CONTEXT);
	const [archive, setArchive] = useState<File | null>(null);
	const [inspection, setInspection] = useState<DbtArchiveInspection | null>(null);
	const [preview, setPreview] = useState<ModelSpecImportPreview | null>(null);
	const planId = inspectionPlanId || preview?.planId || plans[0]?.id || "";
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
	const fieldChoicesDirty = fieldResolutionsChanged(preview, fieldResolutions);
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

	const [deliveryRunId, setDeliveryRunId] = useState("");
	const needPlanContext = Boolean(planId && (inspection || preview || deliveryRunId));
	useEffect(() => {
		if (!needPlanContext || !planId) {
			setPlanContext(EMPTY_PLAN_CONTEXT);
			return;
		}
		let active = true;
		void loadModelingImportContext(planId)
			.then((context) => {
				if (!active) return;
				setPlanContext(context);
			})
			.catch((error) => {
				if (!active) return;
				setPlanContext(EMPTY_PLAN_CONTEXT);
				setFailure(normalizeModelingRequestFailure(error, "数据域或来源基线读取失败。"));
			});
		return () => { active = false; };
	}, [needPlanContext, planId]);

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
	const requestDomainMappings = useMemo(
		() => effectiveDomainMappings(packageDomains, domainMappings, keyMappings, batch.defaults.domainId),
		[packageDomains, domainMappings, keyMappings, batch.defaults.domainId],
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
		if (!applyRunning || !previewRunId) return;
		let active = true;
		void followApplyResult(previewRunId, {
			isStopped: () => !active,
			onResult: (next) => {
				setFailure(null);
				setResult(next);
			},
			onError: (error) => setFailure(normalizeModelingRequestFailure(error, "读取导入进度失败，请检查网络或权限。")),
		});
		return () => {
			active = false;
		};
	}, [applyRunning, previewRunId]);
	const resolvedSourceMappings = useMemo(
		() =>
			inspection
				? resolveImportSourceReadiness(inspection.package, selected, planContext.sources, sourceMappings).mappings
				: sourceMappings,
		[inspection, selected, planContext.sources, sourceMappings],
	);
	const upstream = useImportUpstreamFloors(inspection, planId, selected, resolvedSourceMappings, planContext.sources);
	const keyedOverrides = useMemo(
		() => applyKeyMappings(inspection, batch.effective, keyMappings, batch.custom, domainLevels, batch.customFields, planContext, upstream.floors),
		[inspection, batch.effective, keyMappings, batch.custom, domainLevels, batch.customFields, planContext, upstream.floors],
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
		setStarted(false);
		setInspectionPlanId("");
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
        next.delete("importInspectionJobId");
		setSearchParams(next, { replace: true });
	};

	const inspectionJobs = useReverseImportInspection({
		departmentCode: canMaintain && department.access?.canModel ? department.code : "",
		preparePlan: department.preparePlan,
        onBegin: (targetPlanId) => { setStarted(true); setInspectionPlanId(targetPlanId); setFailure(null); setStep(0); },
        onBusy: (active) => setBusy(active ? "inspect" : ""),
        onError: (error) => setFailure(normalizeModelingRequestFailure(error, "dbt ZIP 检查失败。")),
        onComplete: (next) => {
            setFailure(null); setInspection(next);
            setSelected(next.package.models.filter((model) => isInspectionCandidateSelectable(next, model.dbtUniqueId)).map((model) => model.dbtUniqueId));
            setSemanticOverrides(initialImportOverrides(next)); batch.reset();
            setDomainMappings({}); setKeyMappings({}); setDomainLevels({}); setSourceMappings({});
            setPreview(null); setResult(null); setStep(1);
        },
    });
    const inspectArchive = () => { if (archive && canMaintain && department.ready && !busy) void inspectionJobs.start(archive); };

	const createPreview = async () => {
		const fromRun = Boolean(preview) && (step === 2 || !inspection);
		if (!canMaintain || busy || (!fromRun && (!inspection || previewIssues.length))) return;
		setBusy("preview");
		setFailure(null);
		try {
			previewStopped.current = false;
			const next = await runPreviewJob(!fromRun && inspection ? {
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
			} : {
				repreviewRunId: preview?.runId || "",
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

	const repreviewWithDomain = async (targetDomainId: string) => {
		if (!canMaintain || busy || !inspection || !planId || !targetDomainId) return;
		const targetSelected = requestedSelection.length ? requestedSelection : selected;
		const allModelIds = inspection.package.models.map((item) => item.dbtUniqueId);
		const { DOMAIN: _removedDomainMappings, ...restKeyMappings } = keyMappings;
		const nextDefaults = { ...batch.defaults, domainId: targetDomainId, businessProcessId: "" };
		const nextCustomFields = restoreImportInheritance(batch.customFields, allModelIds, ["domainId", "businessProcessId"]);
		const nextRawOverrides = Object.fromEntries(
			Object.entries(semanticOverrides).map(([id, value]) => [
				id,
				{ ...value, domainId: undefined, businessProcessId: undefined },
			]),
		);
		const nextEffective = resolveImportDefaults(
			inspection,
			nextRawOverrides,
			nextDefaults,
			Object.keys(nextCustomFields),
			nextCustomFields,
		);
		const nextKeyedOverrides = applyKeyMappings(
			inspection,
			nextEffective,
			restKeyMappings,
			Object.keys(nextCustomFields),
			domainLevels,
			nextCustomFields,
			planContext,
			upstream.floors,
		);
		const nextDomainMappings = effectiveDomainMappings(packageDomains, {}, restKeyMappings, targetDomainId);

		setDomainMappings({});
		setKeyMappings(restKeyMappings);
		batch.inheritMany(allModelIds, ["domainId", "businessProcessId"]);
		setSemanticOverrides(nextRawOverrides);
		batch.setDefaults(nextDefaults);

		setBusy("preview");
		setFailure(null);
		try {
			previewStopped.current = false;
			const next = await runPreviewJob(
				{
					...previewPackageReference(inspection),
					inspectionProof: inspection.inspectionProof,
					context: {
						planId,
						domainMappings: nextDomainMappings,
						sourceMappings: resolvedSourceMappings,
						keyMappings: previewKeyMappings(restKeyMappings),
					},
					selectedUniqueIds: targetSelected,
					semanticOverrides: Object.values(nextKeyedOverrides).filter((item) =>
						targetSelected.includes(item.modelUniqueId),
					),
					renameMappings: renameMappingRequests(renameMappings),
					fieldResolutions: fieldResolutionRequests(fieldResolutions),
				},
				{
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
				},
			);
			setRequestedSelection(targetSelected);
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
		if (!canMaintain || busy || fieldChoicesDirty || !selected.length || preview?.status !== "PREVIEWED") return;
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
				title={advancedIntent ? "高级 dbt 包导入" : "逆向建模"}
				trail="数据建模 / 维度建模"
			/>
			{!started ? (
				<section className="dmx-reverse-entry">
					<div className="dmx-reverse-mark">
						<RotateCcw size={35} />
					</div>
					<h2>逆向建模</h2>
					<Button
						disabled={!canMaintain}
						primary
						onClick={() => setStarted(true)}
						title={canMaintain ? undefined : "当前账号无模型导入权限"}
					>
						快速开始
					</Button>
					{!canMaintain ? <p className="dmx-capability-note">{department.message || "当前账号只有查看权限，不能发起 dbt 包导入。"}</p> : null}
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
								{previewJob ? (
									<Button onClick={() => void cancelPreviewJob()} title="可离开页面，稍后回到本页继续查看">
										取消预览
									</Button>
								) : null}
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
							<p role="alert">当前预览不可执行：请处理下方冲突或阻断项，返回上一步重新生成预览。</p>
						) : null}
						{step === 0 ? (
							<>
								<StrategyStep archive={archive} onArchive={setArchive} />
								<div className="dmx-reverse-plan-init">
									{department.access?.canModel && department.access.canSelectDepartment ? (
										<>
											<label htmlFor="reverse-import-department">模型所属部门</label>
											<select id="reverse-import-department" value={department.code} disabled={Boolean(busy)}
												onChange={(event) => {
													department.select(event.target.value);
													setInspectionPlanId("");
													setInspection(null);
													setFailure(null);
												}}>
												<option value="">请选择模型所属部门</option>
												{department.access.departments.map((item) => (
													<option key={item.code} value={item.code}>{item.name}</option>
												))}
											</select>
										</>
									) : department.code && department.access?.canModel ? <span>模型所属部门：{department.name}</span> : null}
									{department.message ? <small role="status">{department.message}</small> : null}
									{!plans.length && !loading ? (
										<div className="dmx-reverse-plan-init-actions">
											<Button onClick={() => navigate(dataModelingPath("dimensions", "workbench"))} type="link">
												前往模型工作台
											</Button>
										</div>
									) : null}
								</div>
								<ReverseImportOfflineKit canMaintain={canMaintain} initialPlanId={planId} plans={plans} />
							</>
						) : step === 1 && inspection ? (
							<ConfirmStep
								domainMappings={requestDomainMappings}
								domains={planContext.domains}
								inspection={inspection}
								onDomainMapping={(code, value) => { setDomainMappings((current) => ({ ...current, [code]: value })); setKeyMappings((current) => ({ ...current, DOMAIN: { ...current.DOMAIN, [code]: value } })); }}
								onRenameMappings={setRenameMappings}
								onSelected={setSelected}
								onSemanticOverride={(id, value) => {
									batch.trackChanges(keyedOverrides, { [id]: value });
									setSemanticOverrides((current) => ({ ...current, [id]: value }));
								}}
								onSourceMapping={(code, value) => setSourceMappings((current) => ({ ...current, [code]: value }))}
								planId={planId}
								plans={plans}
								plansLoading={loading}
								selected={selected}
								renameMappings={renameMappings}
								semanticOverrides={keyedOverrides}
								keyMappingPanel={
									<ReverseImportKeyMappings
										keys={groupKeys}
										context={planContext}
										mappings={keyMappings}
										defaults={batch.defaults}
										domainLevels={domainLevels}
										onDomainLevelChange={(key, level) => setDomainLevels((current) => ({ ...current, [key]: level }))}
										onChange={(type, key, target) =>
											setKeyMappings((current) => {
												const values = { ...(current[type] || {}) };
												if (target) values[key] = target;
												else delete values[key];
												return { ...current, [type]: values };
											})
										}
									/>
								}
								worksheetPanel={
									<ReverseImportWorksheets
										keyMappings={keyMappings}
										onKeyMappings={setKeyMappings}
										planId={planId}
										sourceMappings={resolvedSourceMappings}
										selected={selected}
										upstream={upstream}
										runId={preview?.runId}
										previewHash={preview?.previewHash}
										context={planContext}
										effective={keyedOverrides}
										inspection={inspection}
										onApply={(changes, fields) => {
											batch.trackChanges(keyedOverrides, changes, fields);
											setSemanticOverrides((current) => ({ ...current, ...changes }));
										}}
									/>
								}
								batchControls={{
									defaults: batch.defaults,
									custom: batch.custom,
									customFields: batch.customFields,
									keyMappings,
									domainLevels,
									classificationFloors: upstream.floors,
									onApplyChanges: (changes, fields) => {
									    batch.trackChanges(keyedOverrides, changes, fields);
									    setSemanticOverrides((current) => ({ ...current, ...changes }));
									},
									onInheritMany: batch.inheritMany,
									onInherit: batch.inherit,
                                    onChange: (next) => {
                                        if (next.domainId !== batch.defaults.domainId) {
                                            const ids = batchDomainModelIds(inspection, batch.customFields, keyMappings);
                                            batch.inheritMany(ids, ["businessProcessId"]);
                                            setSemanticOverrides((current) => clearImportDomainProcesses(current, ids));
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
								domains={planContext.domains}
								conflictResolutions={conflictResolutions}
								onConflictResolution={(id, value) => setConflictResolutions((current) => ({ ...current, [id]: value }))}
								fieldResolutions={fieldResolutions}
								onFieldResolution={(id, path, value) =>
									setFieldResolutions((current) => ({ ...current, [id]: { ...(current[id] || {}), [path]: value } }))
								}
								onRepreview={canMaintain ? () => void createPreview() : undefined}
								onApplyDomainAndRepreview={canMaintain ? (domainId) => void repreviewWithDomain(domainId) : undefined}
								canRepreviewWithDomain={Boolean(inspection)}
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
								onBuildImported={canMaintain ? () => setDeliveryRunId(result.runId) : undefined}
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
					{step === 1 && inspection ? <PreviewReadiness issues={previewIssues} /> : null}
					{preview &&
					canMaintain &&
					(result?.summary.skipped || 0) > 0 ? (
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
								disabled={!canMaintain || !archive || !department.ready || Boolean(busy)}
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
								title={previewIssues.length ? summarizeReadinessIssues(previewIssues).join("；") : undefined}
								onClick={() => void createPreview()}
							>
								{busy === "preview" ? "正在预览…" : "生成预览"}
							</Button>
						) : null}
						{step === 2 ? (
							<Button
								disabled={!canMaintain || preview?.status !== "PREVIEWED" || !selected.length || fieldChoicesDirty || Boolean(busy)}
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
            <ReverseImportInspectionProgress job={inspectionJobs.job} activeJobId={inspectionJobs.jobId} available={inspectionJobs.available}
                onResume={inspectionJobs.resume} onCancel={() => void inspectionJobs.cancel()} />
			<ReverseImportDeliveryHistory planId={planId} onOpen={setDeliveryRunId} />
            {deliveryRunId ? <ReverseImportDeliveryDialog runId={deliveryRunId} canMaintain={canMaintain}
                domains={planContext.domains} onClose={() => setDeliveryRunId("")} /> : null}

		</main>
	);
}
