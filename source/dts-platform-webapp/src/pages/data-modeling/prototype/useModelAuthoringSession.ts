import { type Dispatch, type SetStateAction, useCallback, useEffect, useRef, useState } from "react";
import type { DbtDraftFile, DbtImplementationDraft } from "@/api/dbtImplementationDraftApi";
import {
	commitModelAuthoringDraft,
	createModelAuthoringDraft,
	getModelAuthoringContext,
	type ModelAuthoringCommit,
	type ModelAuthoringContext,
	type ModelAuthoringProjectionNode,
	type ModelAuthoringValidation,
	saveModelAuthoringDraft,
	validateModelAuthoringDraft,
} from "@/api/modelAuthoringApi";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { hasStaleAuthoringImplementation, shouldPersistBeforeAuthoringValidation } from "./modelAuthoringDraftLifecycle";
import { newModelingIdempotencyKey } from "./modelingIdempotency";
import { hasCurrentAuthoringValidation } from "./modelWorkflowAction";
import { validateModelDraftSaveInput } from "./services/modelDraftSaveValidation";
import { syncSqlRefDependencies } from "./services/sqlRefDependencies";
import {
	isModelSpecDraft,
	type ModelDraft,
	type ModelDraftValidationErrors,
	type ModelWorkbenchContext,
	modelDraftFromAuthoringSnapshot,
	modelDraftFromView,
	modelDraftToAuthoringSnapshot,
	modelDraftToUpdateCommand,
	normalizeModelDraftImplementation,
	prepareModelDraftForSave,
} from "./services/modelWorkbenchService";
import {
	normalizeModelingRequestFailure,
	type SuggestedIngestionAction,
} from "./services/planningProjectionService";

type AuthoringBusy = "load" | "create" | "save" | "validate" | "commit" | "";
type AuthoringView = "VISUAL" | "CODE";

type AuthoringSession = {
	context: ModelAuthoringContext;
	draft: DbtImplementationDraft;
	files: DbtDraftFile[];
};

type UseModelAuthoringSessionOptions = {
	canMaintain: boolean;
	context: ModelWorkbenchContext | null;
	dimensionDefinitions: DimensionDefinitionView[];
	dirty: boolean;
	draft: ModelDraft | null;
	loadWorkbench: (preferredModelId?: string) => Promise<void>;
	ownerId: string;
	replaceDraft: (draft: ModelDraft | null) => void;
	selectedModel: ModelSpecView | null;
	selectedModelId: string;
	setContext: Dispatch<SetStateAction<ModelWorkbenchContext | null>>;
	setValidationErrors: Dispatch<SetStateAction<ModelDraftValidationErrors>>;
	show: (message: string) => void;
};

const authoringFilesOf = (draft?: DbtImplementationDraft | null): DbtDraftFile[] =>
	draft?.sourceBundle?.files.map(({ path, content }) => ({ path, content })) || [];

const hasStructuredVisualSnapshot = (draft: DbtImplementationDraft): boolean => {
	const snapshot = draft.modelSpecSnapshot;
	return Boolean(snapshot && "modelSpec" in snapshot && snapshot.schemaVersion === 1 && snapshot.visualImplementation);
};

export function useModelAuthoringSession({
	canMaintain,
	context,
	dimensionDefinitions,
	dirty,
	draft,
	loadWorkbench,
	ownerId,
	replaceDraft,
	selectedModel,
	selectedModelId,
	setContext,
	setValidationErrors,
	show,
}: UseModelAuthoringSessionOptions) {
	const [authoringContext, setAuthoringContext] = useState<ModelAuthoringContext | null>(null);
	const [files, setFiles] = useState<DbtDraftFile[]>([]);
	const [savedFiles, setSavedFiles] = useState<DbtDraftFile[]>([]);
	const [codeDirty, setCodeDirty] = useState(false);
	const [validation, setValidation] = useState<ModelAuthoringValidation | null>(null);
	const [commit, setCommit] = useState<ModelAuthoringCommit | null>(null);
	const [busy, setBusy] = useState<AuthoringBusy>("");
	const [conflict, setConflict] = useState(false);
	const [failure, setAuthoringFailure] = useState("");
	const [failureAction, setFailureAction] = useState<SuggestedIngestionAction | null>(null);
	const [focusNode, setFocusNode] = useState<ModelAuthoringProjectionNode | null>(null);
	const loadEpoch = useRef(0);
	const selectedModelIdValue = selectedModel?.id || "";
	const selectedModelRevision = selectedModel?.revision;
	const selectedModelChecksum = selectedModel?.checksum;
	const staleImplementation = hasStaleAuthoringImplementation(authoringContext);

	const reset = useCallback(() => {
		loadEpoch.current += 1;
		setAuthoringContext(null);
		setFiles([]);
		setSavedFiles([]);
		setCodeDirty(false);
		setValidation(null);
		setCommit(null);
		setBusy("");
		setConflict(false);
		setAuthoringFailure("");
		setFailureAction(null);
		setFocusNode(null);
	}, []);

	const recordFailure = useCallback((error: unknown, fallback: string) => {
		const status = Number((error as { response?: { status?: unknown } } | null)?.response?.status ?? 0);
		setConflict(status === 409 || status === 412);
		const normalized = normalizeModelingRequestFailure(error, fallback);
		setAuthoringFailure(normalized.message);
		setFailureAction(normalized.suggestedIngestionAction ?? null);
	}, []);
	const clearFailure = useCallback(() => {
		setConflict(false);
		setAuthoringFailure("");
		setFailureAction(null);
	}, []);

	const createSession = async (
		targetPhysicalName = "",
		preserveEdits = false,
		silent = false,
	): Promise<AuthoringSession> => {
		if (!draft || !isModelSpecDraft(draft) || !draft.base || !authoringContext) {
			throw new Error("请先打开已保存的模型");
		}
		const normalizedTarget = (targetPhysicalName || draft.physicalName).trim();
		if (!authoringContext.implementation && !/^[a-z][a-z0-9_]{0,62}$/.test(normalizedTarget)) {
			throw new Error("请填写有效的产出表英文名：仅支持小写字母、数字和下划线，且必须以字母开头");
		}
		const created = await createModelAuthoringDraft(draft.base.id, {
			intent: authoringContext.publishedForkRequired ? "FORK_PUBLISHED" : "EDIT_DRAFT",
			baseModelRevision: authoringContext.model.revision,
			baseModelChecksum: authoringContext.model.checksum,
			baseImplementationRevision: authoringContext.implementation?.implementationRevision || null,
			baseImplementationChecksum: authoringContext.implementation?.implementationChecksum || null,
			targetPhysicalName: authoringContext.implementation ? null : normalizedTarget,
			idempotencyKey: newModelingIdempotencyKey(),
		});
		const nextFiles = authoringFilesOf(created.draft);
		const nextContext: ModelAuthoringContext = {
			...authoringContext,
			model: created.model,
			provenance: created.provenance,
			projection: created.projection,
			openDraft: created.draft,
			allowedActions: created.allowedActions,
			publishedForkRequired: false,
		};
		setAuthoringContext(nextContext);
		setFiles(nextFiles);
		setSavedFiles(nextFiles);
		setCodeDirty(false);
		setValidation(null);
		setCommit(null);
		setConflict(false);
		setContext((current) =>
			current
				? { ...current, models: [...current.models.filter((item) => item.id !== created.model.id), created.model] }
				: current,
		);
		const hydrated = modelDraftFromAuthoringSnapshot(
			created.model,
			authoringContext.implementation || null,
			created.draft.modelSpecSnapshot ||
				modelDraftToUpdateCommand(prepareModelDraftForSave(draft, dimensionDefinitions)),
		);
		replaceDraft({
			...(preserveEdits ? { ...draft, base: created.model } : hydrated),
			physicalName: staleImplementation ? hydrated.physicalName : normalizedTarget || hydrated.physicalName,
		});
		if (!silent || authoringContext.publishedForkRequired) {
			show(
				authoringContext.publishedForkRequired ? `已创建新草稿版本：V${created.model.revision}` : "模型创作草稿已创建",
			);
		}
		return { context: nextContext, draft: created.draft, files: nextFiles };
	};

	const ensureSession = async (targetPhysicalName = ""): Promise<AuthoringSession> => {
		const open = authoringContext?.openDraft;
		if (authoringContext && open && (open.state === "DRAFT" || open.state === "VALIDATED")) {
			return { context: authoringContext, draft: open, files };
		}
		return createSession(targetPhysicalName, true);
	};

	const persist = async (
		activeView: AuthoringView,
		preparedInput?: ReturnType<typeof prepareModelDraftForSave>,
	): Promise<DbtImplementationDraft> => {
		if (!draft || !isModelSpecDraft(draft) || !draft.base) throw new Error("请先保存模型定义");
		const baseInput = preparedInput || prepareModelDraftForSave(draft, dimensionDefinitions);
		const isCodeAuthoring = Boolean(activeView === "CODE" || codeDirty || baseInput.codeAuthoritative);
		const initialCodeFiles = codeDirty || files.length ? files : authoringFilesOf(authoringContext?.openDraft);
		const preparedBase = isCodeAuthoring
			? syncSqlRefDependencies(baseInput, initialCodeFiles, context?.models || [])
			: baseInput;
		const prepared = context?.implementationCapabilities
			? normalizeModelDraftImplementation(preparedBase, context.implementationCapabilities)
			: preparedBase;
		const nextValidationErrors = validateModelDraftSaveInput(prepared, context?.implementationCapabilities);
		if (isCodeAuthoring) {
			delete nextValidationErrors.implementationInputMode;
			delete nextValidationErrors.transformations;
		}
		setValidationErrors(nextValidationErrors);
		if (Object.keys(nextValidationErrors).length) throw new Error("请先修正模型定义中的必填项");
		const session = await ensureSession(prepared.physicalName);
		const nextFiles = codeDirty ? files : session.files;
		const snapshotDraft = isCodeAuthoring
			? syncSqlRefDependencies(prepared, nextFiles, context?.models || [])
			: prepared;
		const saved = await saveModelAuthoringDraft(session.context.model.id, session.draft.draftId, {
			expectedEtag: session.draft.etag,
			modelSpecSnapshot: modelDraftToAuthoringSnapshot(
				snapshotDraft,
				{
					ownerId,
					dimensionDefinitions,
					models: context?.models || [],
					implementationCapabilities: context?.implementationCapabilities,
				},
				!codeDirty &&
					activeView !== "CODE" &&
					(hasStructuredVisualSnapshot(session.draft) ||
						!session.context.implementation ||
						Boolean(snapshotDraft.implementationInputMode)),
				session.draft.sourceBundle?.projectKey,
			),
			files: nextFiles,
			activeView: isCodeAuthoring ? "CODE" : activeView,
		});
		const nextOpen: DbtImplementationDraft = {
			...session.draft,
			state: "DRAFT",
			etag: saved.etag,
			modelSpecSnapshot: saved.modelSpecSnapshot,
			projectionSummary: saved.projection,
		};
		setAuthoringContext({ ...session.context, openDraft: nextOpen, projection: saved.projection });
		setFiles(saved.files);
		setSavedFiles(saved.files);
		setCodeDirty(false);
		setValidation(null);
		setCommit(null);
		clearFailure();
		replaceDraft(
			modelDraftFromAuthoringSnapshot(
				session.context.model,
				session.context.implementation || null,
				saved.modelSpecSnapshot,
			),
		);
		return nextOpen;
	};

	const create = async (targetPhysicalName = "", options?: { silent?: boolean }) => {
		if (busy || !canMaintain) return;
		if (staleImplementation && (dirty || codeDirty || options?.silent || !authoringContext?.allowedActions.includes("EDIT_IMPLEMENTATION"))) {
			return;
		}
		setBusy("create");
		clearFailure();
		try {
			await createSession(targetPhysicalName, Boolean(options?.silent), Boolean(options?.silent));
		} catch (error) {
			recordFailure(error, authoringContext?.publishedForkRequired ? "新草稿版本创建失败。" : "模型草稿创建失败。");
		} finally {
			setBusy("");
		}
	};

	const save = async (activeView: AuthoringView) => {
		if (busy || !canMaintain || staleImplementation) return false;
		setBusy("save");
		clearFailure();
		try {
			await persist(activeView);
			show("模型创作草稿已保存");
			return true;
		} catch (error) {
			recordFailure(error, "模型创作草稿保存失败。");
			return false;
		} finally {
			setBusy("");
		}
	};

	const validate = async (activeView: AuthoringView) => {
		if (busy || !canMaintain || staleImplementation) return;
		setBusy("validate");
		clearFailure();
		try {
			let open = authoringContext?.openDraft || null;
			if (!open || shouldPersistBeforeAuthoringValidation(open.state, dirty, codeDirty)) {
				open = await persist(activeView);
			}
			const modelId = authoringContext?.model.id || selectedModelId;
			const checked = await validateModelAuthoringDraft(modelId, open.draftId, open.etag);
			setValidation(checked);
			if (checked.implementationValidation) {
				const refreshed = await getModelAuthoringContext(modelId);
				const refreshedOpen = refreshed.openDraft?.draftId === open.draftId ? refreshed.openDraft : null;
				const nextOpen: DbtImplementationDraft =
					refreshedOpen ||
					({
						...open,
						state: "VALIDATED",
						etag: checked.implementationValidation.etag,
						expiresAt: checked.implementationValidation.expiresAt,
					} satisfies DbtImplementationDraft);
				setAuthoringContext({ ...refreshed, openDraft: nextOpen });
				if (refreshedOpen) {
					const saved = authoringFilesOf(refreshedOpen);
					setFiles(saved);
					setSavedFiles(saved);
				}
			}
			show(checked.modelIssues.length || checked.projectionIssues.length ? "校验完成，请处理诊断" : "模型草稿校验通过");
		} catch (error) {
			recordFailure(error, "模型创作草稿校验失败。");
		} finally {
			setBusy("");
		}
	};

	const finishCommit = async (
		modelId: string,
		draftId: string,
		checked: NonNullable<ModelAuthoringValidation["implementationValidation"]>,
	) => {
		const committed = await commitModelAuthoringDraft(modelId, draftId, {
			expectedEtag: checked.etag,
			validatedChecksum: checked.validatedChecksum,
			dependencyChecksum: checked.dependencyValidation?.dependencyChecksum,
			idempotencyKey: newModelingIdempotencyKey(),
		});
		setCommit(committed);
		setValidation(null);
		setCodeDirty(false);
		show(`模型代码已提交：模型 V${committed.receipt.modelRevision}`);
		setAuthoringContext((current) =>
			current?.model.id === modelId
				? {
						...current,
						openDraft: null,
						allowedActions: current.allowedActions.filter(
							(action) => !["SAVE", "VALIDATE", "COMMIT", "EDIT_IMPLEMENTATION"].includes(action),
						),
					}
				: current,
		);
		try {
			await loadWorkbench(modelId);
			const refreshed = await getModelAuthoringContext(modelId);
			setAuthoringContext(refreshed);
			setFiles(authoringFilesOf(refreshed.openDraft));
			setSavedFiles(authoringFilesOf(refreshed.openDraft));
		} catch {
			throw new Error("模型代码已提交，但页面状态刷新失败。请刷新后继续。");
		}
	};
	const commitDraft = async () => {
		const open = authoringContext?.openDraft;
		const checked = validation?.implementationValidation;
		if (busy || !canMaintain || staleImplementation || !authoringContext || !open || !checked) return false;
		setBusy("commit");
		clearFailure();
		try {
			await finishCommit(authoringContext.model.id, open.draftId, checked);
			return true;
		} catch (error) {
			recordFailure(error, "模型代码提交失败，请刷新确认当前版本。");
			return false;
		} finally {
			setBusy("");
		}
	};
	const submitting = useRef(false);
	const submitImplementation = async (activeView: AuthoringView) => {
		if (busy || submitting.current || !canMaintain || staleImplementation || !selectedModelId) return false;
		submitting.current = true;
		setBusy("validate");
		clearFailure();
		try {
			const existing = authoringContext?.openDraft;
			const baseChanged = Boolean(
				existing &&
					(existing.baseModelRevision !== authoringContext?.model.revision ||
						existing.baseModelChecksum !== authoringContext?.model.checksum),
			);
			const open =
				!existing || shouldPersistBeforeAuthoringValidation(existing.state, dirty || baseChanged, codeDirty)
					? await persist(activeView)
					: existing;
			const checked = await validateModelAuthoringDraft(selectedModelId, open.draftId, open.etag);
			setValidation(checked);
			const current = await getModelAuthoringContext(selectedModelId);
			setAuthoringContext(current);
			setFiles(authoringFilesOf(current.openDraft));
			setSavedFiles(authoringFilesOf(current.openDraft));
			if (
				!current.allowedActions.includes("COMMIT") ||
				!hasCurrentAuthoringValidation(current, checked) ||
				!checked.implementationValidation
			) {
				throw new Error("加工检查未通过，请处理当前诊断后重新提交");
			}
			setBusy("commit");
			await finishCommit(selectedModelId, open.draftId, checked.implementationValidation);
			return true;
		} catch (error) {
			recordFailure(error, "提交加工配置失败，请修复后重试。");
			return false;
		} finally {
			submitting.current = false;
			setBusy("");
		}
	};

	const changeFiles = (nextFiles: DbtDraftFile[]) => {
		setFiles(nextFiles);
		setCodeDirty(true);
		setValidation(null);
		setCommit(null);
		clearFailure();
	};

	const invalidateValidation = () => {
		setValidation(null);
		setCommit(null);
		clearFailure();
	};

	const reload = useCallback(
		async (requestedModelId = selectedModelIdValue) => {
			const modelId = requestedModelId.trim();
			if (!modelId) {
				reset();
				return false;
			}
			const epoch = ++loadEpoch.current;
			setAuthoringContext(null);
			setFiles([]);
			setSavedFiles([]);
			setValidation(null);
			setCommit(null);
			setCodeDirty(false);
			clearFailure();
			setBusy("load");
			try {
				const value = await getModelAuthoringContext(modelId);
				if (loadEpoch.current !== epoch) return false;
				setAuthoringContext(value);
				setFiles(authoringFilesOf(value.openDraft));
				setSavedFiles(authoringFilesOf(value.openDraft));
				const open = value.openDraft;
				const matchesCurrentDefinition =
					open?.modelSpecId === value.model.id &&
					open.baseModelRevision === value.model.revision &&
					open.baseModelChecksum === value.model.checksum;
				if (open?.modelSpecSnapshot && matchesCurrentDefinition) {
					replaceDraft(
						modelDraftFromAuthoringSnapshot(value.model, value.implementation || null, open.modelSpecSnapshot),
					);
				} else if (open && !matchesCurrentDefinition) {
					if (open.modelSpecSnapshot && "modelSpec" in open.modelSpecSnapshot) {
						const currentDefinition = modelDraftToUpdateCommand(
							modelDraftFromView(value.model, value.implementation || null),
						);
						replaceDraft(
							modelDraftFromAuthoringSnapshot(value.model, value.implementation || null, {
								...open.modelSpecSnapshot,
								modelSpec: currentDefinition,
							}),
						);
						setAuthoringFailure(
							"模型定义已更新，已保留加工配置与 SQL。请核对后重新提交，系统将按当前模型版本重新校验。",
						);
					} else {
						setConflict(true);
						setAuthoringFailure(
							"加工草稿基于旧模型版本，已保留当前模型设计。请核对旧草稿后重新开始编辑，不可直接提交旧版本加工配置。",
						);
					}
				}
				if (hasStaleAuthoringImplementation(value)) {
					setConflict(true);
					setAuthoringFailure(
						"当前加工配置的版本已更新，旧草稿和已保存的 SQL 已保留。如需继续编辑，请在代码模式中从最新加工配置创建新草稿。",
					);
				}
				return true;
			} catch (error) {
				if (loadEpoch.current !== epoch) return false;
				recordFailure(error, "模型编辑环境读取失败。");
				return false;
			} finally {
				if (loadEpoch.current === epoch) setBusy("");
			}
		},
		[clearFailure, recordFailure, replaceDraft, reset, selectedModelIdValue],
	);

	// biome-ignore lint/correctness/useExhaustiveDependencies: a stable model id must reload when its pinned revision or checksum changes.
	useEffect(() => {
		void reload(selectedModelIdValue);
		return () => {
			loadEpoch.current += 1;
		};
	}, [reload, selectedModelChecksum, selectedModelIdValue, selectedModelRevision]);

	return {
		submitImplementation,
		busy,
		changeFiles,
		codeDirty,
		commit,
		commitDraft,
		conflict,
		staleImplementation,
		context: authoringContext,
		create,
		failure,
		failureAction,
		files,
		savedFiles,
		focusNode,
		invalidateValidation,
		reload,
		save,
		setFocusNode,
		validate,
		validation,
	};
}
