import { validateModelDraftSaveInput } from "./services/modelDraftSaveValidation";
import { getDimensionDefinition, getDimensionDefinitionRevision } from "@/api/dimensionDefinitionApi";
import { MODEL_KIND_CONFIG } from "./services/modelWorkbenchService";
import { getModelSpec, getModelSpecRevision } from "@/api/modelSpecApi";
import { useWorkbenchSearchParams, useWorkbenchTabScope } from "./ModelWorkbenchTabScope";
import { type ModelDesignSection, normalizeDesignSection } from "./modelDesignSections";

import { normalizeModelWizardStep } from "@/api/modelDeliveryStatusApi";

import type { UnsavedEditorHandle } from "@/pages/catalog/CatalogDatasetGovernanceSummaryEditor";
import { confirmSimilarModel } from "./confirmSimilarModel";

import { resolveRequestedModelSelection } from "./modelingWorkbenchNavigation";
import { hydrateDefinitionInputs } from "./services/modelFieldSources";
import { useModelDeliveryStatus } from "./useModelDeliveryStatus";
import { useModelDraftFields } from "./useModelDraftFields";
import { useModelAccess } from "./useModelingAccess";

export { resolveRequestedModelSelection, shouldBlockWorkbenchNavigation } from "./modelingWorkbenchNavigation";

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { useUserInfo } from "@/store/userStore";

import { dataModelingPath } from "../navigation";

import { type WorkbenchDialog } from "./ModelWorkbenchDialog";
import { type ModelingWorkbenchView, normalizeWorkbenchView } from "./modelingWorkbenchMode";
import { modelDraftFingerprint } from "./modelWorkbenchPresentation";
import { useTransientMessage } from "./PrototypePrimitives";
import {
	saveExistingModelDefinition,
	saveModelDefinitionDraft,
	validateModelDefinitionInput,
} from "./services/modelDefinitionCreation";
import {
	conceptDimensionDraftFromView,
	emptyModelDraft,
	isConceptDimensionDraft,
	isDimensionTableDraft,
	isModelSpecDraft,
	loadModelWorkbenchContext,
	loadModelWorkbenchDraft,
	type ModelCreateKind,
	type ModelDraft,
	ModelDraftPartialSaveError,
	type ModelDraftValidationErrors,
	type ModelWorkbenchCatalogContext,
	type ModelWorkbenchContext,
	modelDraftFromView,
	modelDraftNeedsImplementationRecovery,
	normalizeModelDraftImplementation,
	prepareModelDraftForSave,
	saveDimensionDefinitionDraft,
	validateConceptDimensionDraftInput,
} from "./services/modelWorkbenchService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import { useCatalogActions } from "./useCatalogActions";
import { useConceptDimensionWorkflow } from "./useConceptDimensionWorkflow";
import { useDataModelingMenuGrant } from "./useDataModelingMenuGrant";
import { useModelAuthoringSession } from "./useModelAuthoringSession";
import { resolveWorkbenchEditorAccess } from "./workbenchEditorAccess";
import { loadModelSourceContext, sourceContextFailure, SOURCE_CONTEXT_FAILURE, useModelSourceContext } from "./useModelSourceContext";

const DISCARD_PROMPT = "当前工作区有未保存修改，确认放弃吗？";

const ownerIdOf = (userInfo: unknown) => {
	if (!userInfo || typeof userInfo !== "object") return "";
	const value = (userInfo as Record<string, unknown>).id;
	return value == null ? "" : String(value).trim();
};

export function useModelingWorkbenchController() {
	const navigate = useNavigate();
	const canModel = useDataModelingMenuGrant();
	const userInfo = useUserInfo();
	const requestEpoch = useRef(0);
	const savingRef = useRef(false);
	const [searchParams, setSearchParams] = useWorkbenchSearchParams();
	const tabScope = useWorkbenchTabScope();
	const loadContext = tabScope?.loadContext || loadModelWorkbenchContext;
	const tabScopeRef = useRef(tabScope);
	tabScopeRef.current = tabScope;
	const requestedRevision = searchParams.get("revision") || "";
	const historical = Boolean(requestedRevision);
	const setSearchParamsRef = useRef(setSearchParams);
	setSearchParamsRef.current = setSearchParams;
	const requestedModelId = searchParams.get("modelSpecId") || "";
	const requestedDimensionId = searchParams.get("dimensionDefinitionId") || "";
	const { view: requestedView, legacyAdvanced } = normalizeWorkbenchView(searchParams);
	const requestedModelIdRef = useRef(requestedModelId);
	const requestedDimensionIdRef = useRef(requestedDimensionId);
	const searchParamsRef = useRef(searchParams);
	requestedModelIdRef.current = requestedModelId;
	requestedDimensionIdRef.current = requestedDimensionId;
	searchParamsRef.current = searchParams;
	const syncWorkbenchUrl = useCallback((mutate: (params: URLSearchParams) => void) => {
		const normalized = new URLSearchParams(searchParamsRef.current);
		mutate(normalized);
		if (normalized.toString() === searchParamsRef.current.toString()) return;
		searchParamsRef.current = normalized;
		// The router setter changes with the query; keep the initial loader stable across wizard navigation.
		setSearchParamsRef.current(normalized, { replace: true });
	}, []);
	const [context, setContext] = useState<ModelWorkbenchContext | null>(null);
	const [catalogContext, setCatalogContext] = useState<ModelWorkbenchCatalogContext | null>(null);
	const [draft, setDraft] = useState<ModelDraft | null>(null);
	const cleanDraftRef = useRef<ModelDraft | null>(null);
	const [cleanFingerprint, setCleanFingerprint] = useState<string | null>(null);
	const [validationErrors, setValidationErrors] = useState<ModelDraftValidationErrors>({});
	const [fieldRowIds, setFieldRowIds] = useState<string[]>([]);
	const [dimensionDefinitions, setDimensionDefinitions] = useState<DimensionDefinitionView[]>([]);
	const [dimensionDefinitionFailure, setDimensionDefinitionFailure] = useState("");
	const [selectedModelId, setSelectedModelId] = useState("");
	const modelAccess = useModelAccess(selectedModelId ? [selectedModelId] : []);
	const selectedAccess = modelAccess.isError ? undefined : modelAccess.data?.[selectedModelId];
	const canMaintain = !historical && canModel && (!selectedModelId || selectedAccess?.canEdit === true);
	const [sharingOpen, setSharingOpen] = useState(false);
	const [selectedDimensionId, setSelectedDimensionId] = useState("");
	const [dialog, setDialog] = useState<WorkbenchDialog>(null);
	const [batchMaterializationModels, setBatchMaterializationModels] = useState<ModelSpecView[]>([]);
	const [listDialogMode, setListDialogMode] = useState<"build" | "release">("build");
	const [materializationRefreshKey, setMaterializationRefreshKey] = useState(0);
	const [loading, setLoading] = useState(true);
	const [contextReady, setContextReady] = useState(false);
	const [editorLoading, setEditorLoading] = useState(false);
	const [saving, setSaving] = useState(false);
	const [failure, setFailure] = useState<{ kind: "permission" | "request"; message: string } | null>(null);
	const { message, show } = useTransientMessage();
	const draftBase = draft && isModelSpecDraft(draft) ? draft.base : null;
	const selectedModel = draftBase;
	const delivery = useModelDeliveryStatus(
		selectedModel,
		searchParams.get("environment") || "",
		searchParams.get("candidateId") || "",
		materializationRefreshKey,
	);
	const wizardStep = historical
		? "definition"
		: normalizeModelWizardStep(searchParams.get("step")) ||
			(tabScope ? "definition" : delivery.data?.recommendedStep) ||
			"definition";
	// Design sections share the wizard's one tab row; the URL keeps the chosen section like the step.
	const designSection = normalizeDesignSection(searchParams.get("section"));
	const setDesignSection = useCallback(
		(section: ModelDesignSection) =>
			syncWorkbenchUrl((params) => {
				params.set("step", "definition");
				params.set("section", section);
			}),
		[syncWorkbenchUrl],
	);
	const conceptDraft = draft && isConceptDimensionDraft(draft) ? draft : null;
	const draftCreateKind = draft?.createKind || null;
	const draftDimensionDefinitionId = draft && isDimensionTableDraft(draft) ? draft.dimensionDefinitionId : "";
	const draftDomainId = draft?.domainId || "";
	const draftPlanId = draft && isModelSpecDraft(draft) ? draft.planId : "";
	const { editorContext, setEditorSources, setModelSourceContext } = useModelSourceContext(context, draftPlanId, setContext);
	const editorAccess = useMemo(
		() => resolveWorkbenchEditorAccess(canMaintain, draft, wizardStep === "definition"),
		[canMaintain, draft, wizardStep],
	);
	const dirty = draft !== null && cleanFingerprint !== null && modelDraftFingerprint(draft) !== cleanFingerprint;
	const saveNeeded = dirty || modelDraftNeedsImplementationRecovery(draft, context?.implementationCapabilities);
	const replaceDraft = useCallback((nextDraft: ModelDraft | null) => {
		cleanDraftRef.current = nextDraft;
		setDraft(nextDraft);
		setCleanFingerprint(nextDraft ? modelDraftFingerprint(nextDraft) : null);
		setFieldRowIds(nextDraft && isModelSpecDraft(nextDraft) ? nextDraft.fields.map(() => crypto.randomUUID()) : []);
		setValidationErrors({});
	}, []);
	const { confirmConceptVersion, recoverConflictingDimensionDefinition } = useConceptDimensionWorkflow({
		canMaintain,
		conceptDraft,
		draftBase,
		draftCreateKind,
		draftDimensionDefinitionId,
		draftDomainId,
		replaceDraft,
		savingRef,
		setDimensionDefinitionFailure,
		setDimensionDefinitions,
		setDraft,
		setFailure,
		setSaving,
		show,
	});

	const load = useCallback(
		async (preferredModelId?: string) => {
			const epoch = ++requestEpoch.current;
			setLoading(true);
			setContextReady(false);
			setEditorLoading(false);
			setFailure(null);
			try {
				const next = await loadContext((catalog) => {
					if (requestEpoch.current === epoch) setCatalogContext(catalog);
				});
				if (requestEpoch.current !== epoch) return null;
				setContext(next);
				setModelSourceContext(null);
				setContextReady(true);
				if (!preferredModelId && requestedDimensionIdRef.current) {
					let dimension = next.dimensions.find((item) => item.id === requestedDimensionIdRef.current);
					if (!dimension) dimension = await getDimensionDefinition(requestedDimensionIdRef.current);
					const revision = searchParamsRef.current.get("revision");
					if (revision) {
						if (!/^[1-9][0-9]{0,8}$/.test(revision)) throw new Error("设计修订号无效");
						dimension = await getDimensionDefinitionRevision(requestedDimensionIdRef.current, Number(revision));
					}
					if (requestEpoch.current !== epoch) return null;
					if (dimension) {
						replaceDraft(conceptDimensionDraftFromView(dimension));
						setSelectedModelId("");
						setSelectedDimensionId(dimension.id);
						requestedModelIdRef.current = "";
						requestedDimensionIdRef.current = dimension.id;
						syncWorkbenchUrl((params) => {
							params.set("dimensionDefinitionId", dimension.id);
							params.delete("modelSpecId");
						});
						return null;
					}
					requestedDimensionIdRef.current = "";
					syncWorkbenchUrl((params) => params.delete("dimensionDefinitionId"));
				}
				const createKind = searchParamsRef.current.get("createKind") as ModelCreateKind | null;
				if (
					!preferredModelId &&
					!requestedModelIdRef.current &&
					createKind &&
					Object.prototype.hasOwnProperty.call(MODEL_KIND_CONFIG, createKind)
				) {
					const nextDraft = emptyModelDraft(createKind, next);
					const category = next.domains.find(
						(d) => d.id === searchParamsRef.current.get("categoryId") && !d.parentCode,
					);
					const domains = category ? next.domains.filter((d) => d.parentCode === category.code) : [];
					if (searchParamsRef.current.has("categoryId") && searchParamsRef.current.get("categoryId"))
						nextDraft.domainId = domains.length === 1 ? domains[0].id : "";
					replaceDraft(nextDraft);
					setSelectedModelId("");
					setSelectedDimensionId("");
					return null;
				}
				const targetId = preferredModelId ?? requestedModelIdRef.current;
				if (!targetId) {
					setSelectedModelId("");
					setSelectedDimensionId("");
					replaceDraft(null);
					return null;
				}
				let { selectedModel } = resolveRequestedModelSelection(next.models, targetId);
				if (!selectedModel) selectedModel = await getModelSpec(targetId);
				const revision = searchParamsRef.current.get("revision");
				if (revision) {
					if (!/^[1-9][0-9]{0,8}$/.test(revision)) throw new Error("设计修订号无效，请从版本记录重新打开。");
					selectedModel = await getModelSpecRevision(targetId, Number(revision));
				}
				if (requestEpoch.current !== epoch) return null;
				const normalizedModelId = selectedModel?.id || "";
				setSelectedModelId(selectedModel?.id || "");
				setSelectedDimensionId("");
				if (selectedModel) {
					try {
						let sourceFailure: unknown = null;
						const [nextDraft, sourceContext] = await Promise.all([
							revision ? modelDraftFromView(selectedModel) : loadModelWorkbenchDraft(selectedModel),
							loadModelSourceContext(selectedModel.planId, next).catch((error: unknown) => {
								sourceFailure = error;
								return null;
							}),
						]);
						if (requestEpoch.current !== epoch) return null;
						setModelSourceContext(sourceContext);
						replaceDraft(nextDraft);
						if (sourceFailure) setFailure(sourceContextFailure(sourceFailure));
					} catch (error) {
						if (requestEpoch.current !== epoch) return null;
						replaceDraft(modelDraftFromView(selectedModel));
						setFailure(normalizeModelingRequestFailure(error, "模型编辑信息读取失败。"));
					}
				} else replaceDraft(null);
				if (normalizedModelId !== requestedModelIdRef.current) {
					requestedModelIdRef.current = normalizedModelId;
					requestedDimensionIdRef.current = "";
					syncWorkbenchUrl((params) => {
						if (normalizedModelId) params.set("modelSpecId", normalizedModelId);
						else params.delete("modelSpecId");
						params.delete("dimensionDefinitionId");
					});
				}
				return selectedModel || null;
			} catch (error) {
				if (requestEpoch.current !== epoch) return null;
				setContext(null);
				setSelectedModelId("");
				setSelectedDimensionId("");
				replaceDraft(null);
				setFailure(normalizeModelingRequestFailure(error, "模型列表读取失败。"));
				return null;
			} finally {
				if (requestEpoch.current === epoch) setLoading(false);
			}
		},
		[replaceDraft, syncWorkbenchUrl, loadContext],
	);
	const authoring = useModelAuthoringSession({
		canMaintain,
		context: editorContext,
		dimensionDefinitions,
		dirty,
		draft,
		loadWorkbench: async (preferredModelId) => {
			await load(preferredModelId);
		},
		ownerId: ownerIdOf(userInfo),
		replaceDraft,
		selectedModel,
		selectedModelId,
		setContext,
		setValidationErrors,
		show,
	});
	const {
		busy: authoringBusy,
		changeFiles: setAuthoringFiles,
		codeDirty: authoringCodeDirty,
		commit: authoringCommit,
		commitDraft: commitAuthoring,
		conflict: authoringConflict,
		context: authoringContext,
		create: createAuthoring,
		failure: authoringFailure,
		files: authoringFiles,
		focusNode: authoringFocusNode,
		invalidateValidation,
		reload: reloadAuthoring,
		save: saveAuthoring,
		setFocusNode: setAuthoringFocusNode,
		validate: validateAuthoring,
		validation: authoringValidation,
	} = authoring;
	const [assetGuard, setAssetGuard] = useState<UnsavedEditorHandle | null>(null);
	const unsavedChanges = dirty || authoringCodeDirty || Boolean(assetGuard?.dirty);
	// S10DC-108: once the user confirmed here, the route guard must not ask again for the same navigation.
	const discardConfirmedRef = useRef(false);
	const confirmDiscard = useCallback(() => {
		if (!unsavedChanges) return true;
		const confirmed = window.confirm(DISCARD_PROMPT);
		discardConfirmedRef.current = confirmed;
		return confirmed;
	}, [unsavedChanges]);
	useEffect(() => {
		if (!unsavedChanges) discardConfirmedRef.current = false;
	}, [unsavedChanges]);

	const directoryActive = Boolean(
		tabScope?.active && !requestedModelId && !requestedDimensionId && !searchParams.get("createKind"),
	);
	// biome-ignore lint/correctness/useExhaustiveDependencies: reload the directory on activation without reloading mounted editors.
	useEffect(() => {
		void load();
		return () => {
			requestEpoch.current += 1;
		};
	}, [load, requestedModelId, requestedDimensionId, requestedRevision, directoryActive]);

	useEffect(() => {
		const activeModelId = selectedModelId;
		if (!context || !requestedModelId || requestedModelId === activeModelId) return;
		if (savingRef.current || !confirmDiscard()) {
			const restored = new URLSearchParams(searchParams);
			if (activeModelId) restored.set("modelSpecId", activeModelId);
			else restored.delete("modelSpecId");
			setSearchParams(restored, { replace: true });
			return;
		}
		void load(requestedModelId);
	}, [confirmDiscard, context, load, requestedModelId, searchParams, selectedModelId, setSearchParams]);

	const chooseModel = async (model: ModelSpecView) => {
		if (tabScope) {
			tabScope.openModel(model.id);
			return;
		}
		if (savingRef.current || !confirmDiscard()) return;
		const epoch = ++requestEpoch.current;
		setSelectedModelId(model.id);
		setSelectedDimensionId("");
		setEditorLoading(true);
		setModelSourceContext(null);
		setFailure(null);
		requestedModelIdRef.current = model.id;
		requestedDimensionIdRef.current = "";
		syncWorkbenchUrl((params) => {
			params.set("modelSpecId", model.id);
			params.delete("dimensionDefinitionId");
		});
		try {
			let sourceFailure: unknown = null;
			const [nextDraft, sourceContext] = await Promise.all([
				loadModelWorkbenchDraft(model),
				loadModelSourceContext(model.planId, context).catch((error: unknown) => {
					sourceFailure = error;
					return null;
				}),
			]);
			if (requestEpoch.current === epoch) {
				setModelSourceContext(sourceContext);
				replaceDraft(nextDraft);
				if (sourceFailure) setFailure(sourceContextFailure(sourceFailure));
			}
		} catch (error) {
			if (requestEpoch.current === epoch) {
				replaceDraft(modelDraftFromView(model));
				setFailure(normalizeModelingRequestFailure(error, "模型编辑信息读取失败。"));
			}
		} finally {
			if (requestEpoch.current === epoch) setEditorLoading(false);
		}
	};
	const chooseDimension = (definition: DimensionDefinitionView) => {
		if (tabScope) {
			tabScope.openDimension(definition.id);
			return;
		}
		if (savingRef.current || !confirmDiscard()) return;
		requestEpoch.current += 1;
		replaceDraft(conceptDimensionDraftFromView(definition));
		setEditorLoading(false);
		setSelectedModelId("");
		setSelectedDimensionId(definition.id);
		setDialog(null);
		requestedModelIdRef.current = "";
		requestedDimensionIdRef.current = definition.id;
		syncWorkbenchUrl((params) => {
			params.set("dimensionDefinitionId", definition.id);
			params.delete("modelSpecId");
		});
	};

	const createModel = (kind: ModelCreateKind, categoryId = "") => {
		if (tabScope) {
			tabScope.create(kind, categoryId);
			return;
		}
		if (savingRef.current || !context || !confirmDiscard()) return;
		const next = emptyModelDraft(kind, context);
		if (categoryId) {
			const category = context.domains.find((item) => item.id === categoryId && !item.parentCode);
			const domains = category ? context.domains.filter((item) => item.parentCode === category.code) : [];
			next.domainId = domains.length === 1 ? domains[0].id : "";
		}
		replaceDraft(next);
		setSelectedModelId("");
		setSelectedDimensionId("");
		setDialog(null);
		syncWorkbenchUrl((params) => {
			params.delete("modelSpecId");
			params.delete("dimensionDefinitionId");
			params.set("step", "definition");
			params.set("view", "visual");
		});
	};

	const save = async (advance = true): Promise<boolean> => {
		if (savingRef.current || !draft || !context || !canMaintain) return false;
		setFailure(null);
		if (isConceptDimensionDraft(draft)) {
			const nextValidationErrors = validateConceptDimensionDraftInput(draft);
			setValidationErrors(nextValidationErrors);
			if (Object.keys(nextValidationErrors).length) return false;
			savingRef.current = true;
			setSaving(true);
			try {
				const saved = await saveDimensionDefinitionDraft(draft, ownerIdOf(userInfo));
				replaceDraft(conceptDimensionDraftFromView(saved));
				setContext((current) =>
					current
						? { ...current, dimensions: [...current.dimensions.filter((item) => item.id !== saved.id), saved] }
						: current,
				);
				setSelectedModelId("");
				setSelectedDimensionId(saved.id);
				requestedModelIdRef.current = "";
				requestedDimensionIdRef.current = saved.id;
				syncWorkbenchUrl((params) => {
					params.set("dimensionDefinitionId", saved.id);
					params.delete("modelSpecId");
				});
				show(`维度草稿已保存：${saved.systemCode}`);
				return true;
			} catch (error) {
				const failure = normalizeModelingRequestFailure(error, "维度保存失败。");
				if (failure.code === "DIMENSION_DEFINITION_NAME_CONFLICT") {
					const recovered = await recoverConflictingDimensionDefinition(draft, failure);
					if (recovered) {
						setSaving(false);
						savingRef.current = false;
						return true;
					}
				}
				setFailure(failure);
			} finally {
				savingRef.current = false;
				setSaving(false);
			}
			return false;
		}
		const preparedDraft = normalizeModelDraftImplementation(
			prepareModelDraftForSave(draft, dimensionDefinitions),
			context.implementationCapabilities,
		);
		const nextValidationErrors =
			wizardStep === "definition" || !preparedDraft.base
				? validateModelDefinitionInput(preparedDraft)
				: validateModelDraftSaveInput(preparedDraft, context.implementationCapabilities);
		setValidationErrors(nextValidationErrors);
		if (Object.keys(nextValidationErrors).length) return false;
		if (preparedDraft.base && wizardStep !== "definition") {
			return await authoring.save("VISUAL");
		}
		savingRef.current = true;
		setSaving(true);
		try {
			if (!(await confirmSimilarModel(preparedDraft))) return false;
			const persistDraft = !preparedDraft.base ? saveModelDefinitionDraft : saveExistingModelDefinition;
			const saved = await persistDraft(preparedDraft, {
				ownerId: ownerIdOf(userInfo),
				dimensionDefinitions,
				models: context.models,
				implementationCapabilities: context.implementationCapabilities,
			});
			tabScopeRef.current?.invalidateContext();
			const projectedDraft = hydrateDefinitionInputs(
				modelDraftFromView(saved.model, saved.implementation),
				saved.definitionInputs || null,
			);
			const savedDraft =
				saved.model.implementationMode === "DBT_MANAGED" && !saved.implementation
					? { ...projectedDraft, physicalName: preparedDraft.physicalName }
					: projectedDraft;
			replaceDraft(savedDraft);
			setContext((current) =>
				current
					? { ...current, models: [...current.models.filter((item) => item.id !== saved.model.id), saved.model] }
					: current,
			);
			setSelectedModelId(saved.model.id);
			setSelectedDimensionId("");
			requestedModelIdRef.current = saved.model.id;
			requestedDimensionIdRef.current = "";
			syncWorkbenchUrl((params) => {
				params.set("modelSpecId", saved.model.id);
				params.delete("dimensionDefinitionId");
				if (advance && (wizardStep === "definition" || !preparedDraft.base)) {
					params.set("step", "implementation");
					params.set("view", "visual");
				}
			});
			show(`模型草稿已保存：r${saved.model.revision}`);
			setMaterializationRefreshKey((value) => value + 1);
			return true;
		} catch (error) {
			if (error instanceof ModelDraftPartialSaveError) {
				const recovered = {
					...preparedDraft,
					base: error.savedModel,
					implementationIdempotencyKey: crypto.randomUUID(),
				};
				replaceDraft(recovered);
				setContext((current) =>
					current
						? {
								...current,
								models: [...current.models.filter((item) => item.id !== error.savedModel.id), error.savedModel],
							}
						: current,
				);
			}
			setFailure(
				normalizeModelingRequestFailure(
					error instanceof ModelDraftPartialSaveError ? error.failure : error,
					"模型保存失败。",
				),
			);
			return false;
		} finally {
			savingRef.current = false;
			setSaving(false);
		}
	};
	const { updateField, addFields, removeBlankFields, deleteField, updateStandardBinding } = useModelDraftFields(
		draft,
		savingRef,
		setDraft,
		setFieldRowIds,
	);
	useEffect(() => {
		if (!legacyAdvanced || !requestedModelId || selectedModel?.id !== requestedModelId) return;
		syncWorkbenchUrl((params) => {
			params.set("view", "code");
			params.delete("open");
		});
	}, [legacyAdvanced, requestedModelId, selectedModel?.id, syncWorkbenchUrl]);
	const setWorkbenchView = async (view: ModelingWorkbenchView) => {
		if (view === requestedView || savingRef.current || authoringBusy) return;
		savingRef.current = true;
		try {
			if ((dirty || authoringCodeDirty) && !(await authoring.save(requestedView === "code" ? "CODE" : "VISUAL")))
				return;
			syncWorkbenchUrl((params) => {
				params.set("view", view);
				params.delete("open");
			});
		} finally {
			savingRef.current = false;
		}
	};
	const refresh = async () => {
		if (savingRef.current || !confirmDiscard()) return;
		tabScope?.invalidateContext();
		const refreshedModel = await load(selectedModelId || undefined);
		if (
			refreshedModel &&
			selectedModelId &&
			refreshedModel.revision === selectedModel?.revision &&
			refreshedModel.checksum === selectedModel?.checksum
		) {
			await reloadAuthoring(selectedModelId);
		}
	};
	const navigateToReverseModeling = () => {
		if (!savingRef.current) navigate(dataModelingPath("dimensions", "reverse"));
	};
	const returnToList = () => {
		if (tabScope) {
			tabScope.directory();
			return;
		}
		if (savingRef.current || !confirmDiscard()) return;
		requestEpoch.current += 1;
		setEditorLoading(false);
		replaceDraft(null);
		setSelectedModelId("");
		setSelectedDimensionId("");
		setDialog(null);
		setFailure(null);
		requestedModelIdRef.current = "";
		requestedDimensionIdRef.current = "";
		syncWorkbenchUrl((params) => {
			params.delete("modelSpecId");
			params.delete("dimensionDefinitionId");
			params.delete("open");
			params.delete("view");
			params.delete("step");
		});
	};
	const { goToGraph, removeModel, archiveModel, goToDimensionGraph, cloneDimension, removeDimension } =
		useCatalogActions({
			canMaintain,
			confirmDiscard,
			navigate,
			ownerId: ownerIdOf(userInfo),
			reload: async () => {
				tabScopeRef.current?.invalidateContext();
				await load();
			},
			replaceDraft,
			requestedDimensionIdRef,
			requestedModelIdRef,
			savingRef,
			selectedDimensionId,
			selectedModelId,
			setFailure,
			setSaving,
			show,
			syncWorkbenchUrl,
		});
	const listContext = contextReady ? context : catalogContext;
	const showEarlyList = Boolean(listContext && !draft && !editorLoading && !requestedModelId && !requestedDimensionId);
	const refreshReferences = async () => {
		const epoch = ++requestEpoch.current;
		tabScopeRef.current?.invalidateContext();
		const refreshed = await loadContext();
		const sourceContext = await loadModelSourceContext(draftPlanId, refreshed);
		if (requestEpoch.current !== epoch) return;
		setContext(refreshed);
		setModelSourceContext(sourceContext);
		setFailure((current) => current?.kind === "request" && current.message === SOURCE_CONTEXT_FAILURE ? null : current);
		setDimensionDefinitions(refreshed.dimensions);
		setDimensionDefinitionFailure("");
	};
	const openRevision = (revision: number) => {
		if (!selectedModel || !Number.isSafeInteger(revision) || revision < 1) return;
		setDialog(null);
		if (tabScope) tabScope.openModel(selectedModel.id, revision);
		else
			navigate(
				dataModelingPath("dimensions", "workbench") +
					"?" +
					new URLSearchParams({ modelSpecId: selectedModel.id, revision: String(revision) }),
			);
	};
	useLayoutEffect(() => {
		tabScopeRef.current?.register({
			title: draft?.name || (draft ? "新建" + MODEL_KIND_CONFIG[draft.createKind].label : "模型"),
			dirty: unsavedChanges,
			saving: saving || Boolean(authoringBusy),
			save: () =>
				assetGuard?.dirty ? assetGuard.save() : requestedView === "code" ? saveAuthoring("CODE") : save(false),
			discard: () => {
				assetGuard?.discard();
				replaceDraft(cleanDraftRef.current);
				void reloadAuthoring();
			},
		});
	});
	useEffect(() => () => tabScopeRef.current?.unregister(), []);
	return {
		historical,
		tabManaged: Boolean(tabScope),
		tabActive: tabScope?.active !== false,
		openRevision, refreshReferences,
		selectedModel,
		selectedAccess,
		setSharingOpen,
		sharingOpen,
		loading,
		showEarlyList,
		failure,
		listContext,
		draft,
		editorLoading,
		saving,
		context: editorContext,
		contextReady,
		canMaintain,
		materializationRefreshKey,
		archiveModel,
		cloneDimension,
		chooseDimension,
		chooseModel,
		createModel,
		goToDimensionGraph,
		goToGraph,
		navigateToReverseModeling,
		setListDialogMode,
		setBatchMaterializationModels,
		refresh,
		removeDimension,
		removeModel,
		conceptDraft,
		returnToList,
		delivery,
		setMaterializationRefreshKey,
		dirty,
		authoringCodeDirty,
		setAssetGuard,
		unsavedChanges,
		wizardStep,
		designSection,
		setDesignSection,
		requestedView,
		authoringBusy,
		authoringCommit,
		authoringConflict,
		authoringContext,
		authoringFailure,
		authoringFiles,
		authoringFocusNode,
		setWorkbenchView,
		commitAuthoring,
		authoring,
		syncWorkbenchUrl,
		createAuthoring,
		setAuthoringFiles,
		saveAuthoring,
		validateAuthoring,
		authoringValidation,
		dimensionDefinitionFailure,
		dimensionDefinitions,
		saveNeeded,
		editorAccess,
		fieldRowIds, setFieldRowIds,
		addFields,
		savingRef,
		setDraft,
		setValidationErrors,
		invalidateValidation,
		deleteField,
		confirmConceptVersion,
		setDialog,
		setAuthoringFocusNode,
		removeBlankFields,
		save,
		updateStandardBinding,
		setContext,
		setEditorSources,
		updateField,
		validationErrors,
		discardConfirmedRef,
		assetGuard,
		replaceDraft,
		cleanDraftRef,
		reloadAuthoring,
		dialog,
		batchMaterializationModels,
		listDialogMode,
		message,
		load,
		currentOwnerId: ownerIdOf(userInfo),
	};
}
