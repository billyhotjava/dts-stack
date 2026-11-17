import { type MutableRefObject, useCallback } from "react";
import {
	createDimensionDefinition,
	deleteDimensionDefinition,
	retireDimensionDefinition,
} from "@/api/dimensionDefinitionApi";
import { deleteModelSpec, previewModelDeletion } from "@/api/modelSpecApi";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { dataModelingPath } from "../navigation";
import { conceptDimensionDraftFromView, type ModelDraft } from "./services/modelWorkbenchService";
import { type ModelingRequestFailure, normalizeModelingRequestFailure } from "./services/planningProjectionService";

type WorkbenchFailure = ModelingRequestFailure | null;

const DELETION_HINTS: Record<string, string> = {
	MODEL_SPEC_DELETE_RUNNING: "相关任务正在运行或等待派发，请先停止或等待结束后再删除。",
	MODEL_SPEC_REVISION_CONFLICT: "模型已被其他操作更新，本次删除未执行。请刷新列表后基于最新版本重试。",
};

function deletionHint(failure: ModelingRequestFailure, name: string) {
	if (failure.code === "MODEL_SPEC_DELETE_REFERENCED")
		return `模型「${name}」正被其他模型引用，请先解除对该模型的依赖，再重试删除。`;
	return DELETION_HINTS[failure.code || ""] || failure.message;
}

function deletionConfirmText(models: ModelSpecView[], taskCount: number, runCount: number) {
	const tail =
		"任务中其他模型仍会保留，如需继续加工请重新部署任务。关联数据接入任务、执行记录和增量进度也会自动清理；正在运行的接入任务会在结束后清理。\n\n数仓物理表和数据保留。此操作不可恢复。";
	if (models.length === 1)
		return `确认永久删除模型「${models[0].name}」？\n\n将一并删除包含该模型的 ${taskCount} 个加工任务和 ${runCount} 条加工运行记录，以及该模型的发布、实现和导入关联记录。${tail}`;
	const names = models.slice(0, 5).map((model) => `「${model.name}」`).join("、");
	return `确认永久删除所选 ${models.length} 个模型？\n${names}${models.length > 5 ? ` 等` : ""}\n\n将一并删除包含这些模型的加工任务（合计 ${taskCount} 个）和 ${runCount} 条加工运行记录，以及这些模型的发布、实现和导入关联记录。按模型分别统计，同一任务包含多个所选模型时会重复计算。${tail}`;
}

export type CatalogActionOptions = {
	navigate: (to: string) => void;
	canMaintain: boolean;
	ownerId: string;
	savingRef: MutableRefObject<boolean>;
	confirmDiscard: () => boolean;
	selectedModelId: string;
	selectedDimensionId: string;
	replaceDraft: (draft: ModelDraft | null) => void;
	syncWorkbenchUrl: (mutate: (params: URLSearchParams) => void) => void;
	requestedModelIdRef: MutableRefObject<string>;
	requestedDimensionIdRef: MutableRefObject<string>;
	show: (message: string) => void;
	setSaving: (saving: boolean) => void;
	setFailure: (failure: WorkbenchFailure) => void;
	reload: () => Promise<void>;
};

export function useCatalogActions(options: CatalogActionOptions) {
	const {
		navigate,
		canMaintain,
		ownerId,
		savingRef,
		confirmDiscard,
		selectedModelId,
		selectedDimensionId,
		replaceDraft,
		syncWorkbenchUrl,
		requestedModelIdRef,
		requestedDimensionIdRef,
		show,
		setSaving,
		setFailure,
		reload,
	} = options;

	const goToGraph = useCallback(
		(model: ModelSpecView) => {
			if (savingRef.current || !confirmDiscard()) return;
			const params = new URLSearchParams({ query: model.name });
			if (model.planId) params.set("planId", model.planId);
			navigate(`${dataModelingPath("graphs", "models")}?${params}`);
		},
		[confirmDiscard, navigate, savingRef],
	);

	/** One confirmation for the whole selection; each model is still deleted by its own versioned request. */
	const removeModels = useCallback(
		async (targets: ModelSpecView[]) => {
			const models: ModelSpecView[] = targets.filter((model) => model.compatibilityMode === "CANONICAL");
			if (savingRef.current || !canMaintain || !models.length) return;
			setFailure(null);
			savingRef.current = true;
			setSaving(true);
			const deleted: ModelSpecView[] = [];
			const failed: Array<{ model: ModelSpecView; failure: ModelingRequestFailure }> = [];
			try {
				let taskCount = 0;
				let runCount = 0;
				for (const model of models) {
					const preview = await previewModelDeletion(model.id);
					taskCount += preview.taskCount;
					runCount += preview.runCount;
				}
				if (!window.confirm(deletionConfirmText(models, taskCount, runCount))) return;
				let pending = models;
				while (pending.length) {
					const referenced: typeof failed = [];
					let progressed = false;
					for (const model of pending) {
						try {
							await deleteModelSpec({ id: model.id, revision: model.revision, checksum: model.checksum });
							deleted.push(model);
							progressed = true;
						} catch (error) {
							const failure = normalizeModelingRequestFailure(error, "模型删除失败。");
							(failure.code === "MODEL_SPEC_DELETE_REFERENCED" ? referenced : failed).push({ model, failure });
						}
					}
					// A model referenced only by other selected models becomes deletable once they are gone.
					if (!progressed || !referenced.length) {
						failed.push(...referenced);
						break;
					}
					pending = referenced.map((item) => item.model);
				}
			} catch (error) {
				const failure = normalizeModelingRequestFailure(error, "模型删除失败。");
				setFailure({ ...failure, message: deletionHint(failure, models.length === 1 ? models[0].name : "") });
				return;
			} finally {
				savingRef.current = false;
				setSaving(false);
			}
			const messages: string[] = [];
			let base: ModelingRequestFailure | null = failed.length === 1 ? failed[0].failure : null;
			if (deleted.length) {
				if (deleted.some((model) => model.id === selectedModelId)) {
					requestedModelIdRef.current = "";
					syncWorkbenchUrl((params) => params.delete("modelSpecId"));
				}
				show(deleted.length === 1 ? `模型已删除：${deleted[0].name}` : `已删除 ${deleted.length} 个模型`);
				try {
					await reload();
				} catch (error) {
					base = normalizeModelingRequestFailure(error, "列表刷新失败。");
					messages.push("模型已删除，但列表刷新失败，请手动刷新。");
				}
			}
			if (failed.length === 1 && models.length === 1) messages.push(deletionHint(failed[0].failure, models[0].name));
			else if (failed.length)
				messages.push(
					`${failed.length} 个模型未删除，仍保留勾选：${failed
						.map(({ model, failure }) =>
							(failure.code === "MODEL_SPEC_DELETE_REFERENCED"
								? deletionHint(failure, model.name)
								: `「${model.name}」${deletionHint(failure, model.name)}`
							).replace(/。$/, ""),
						)
						.join("；")}。`,
				);
			if (messages.length) setFailure({ kind: "request", ...base, message: messages.join(" ") });
		},
		[
			canMaintain,
			reload,
			requestedModelIdRef,
			savingRef,
			selectedModelId,
			setFailure,
			setSaving,
			show,
			syncWorkbenchUrl,
		],
	);

	const removeModel = useCallback((model: ModelSpecView) => removeModels([model]), [removeModels]);

	const goToDimensionGraph = useCallback(
		(definition: DimensionDefinitionView) => {
			if (savingRef.current || !confirmDiscard()) return;
			navigate(`${dataModelingPath("graphs", "models")}?query=${encodeURIComponent(definition.name)}`);
		},
		[confirmDiscard, navigate, savingRef],
	);

	const cloneDimension = useCallback(
		async (definition: DimensionDefinitionView) => {
			if (savingRef.current || !canMaintain) return;
			setFailure(null);
			savingRef.current = true;
			setSaving(true);
			try {
				const cloned = await createDimensionDefinition({
					domainId: definition.domainId,
					name: `${definition.name}（副本）`,
					definition: definition.definition,
					ownerId,
					reuseScope: definition.reuseScope,
					scopeType: definition.scopeType,
					dataMartId: definition.dataMartId,
					hierarchies: definition.hierarchies,
					attributes: definition.attributes,
					idempotencyKey: crypto.randomUUID(),
				});
				replaceDraft(conceptDimensionDraftFromView(cloned));
				requestedModelIdRef.current = "";
				requestedDimensionIdRef.current = cloned.id;
				syncWorkbenchUrl((params) => {
					params.set("dimensionDefinitionId", cloned.id);
					params.delete("modelSpecId");
				});
				show(`已克隆维度：${cloned.name}`);
				await reload();
			} catch (error) {
				setFailure(normalizeModelingRequestFailure(error, "维度克隆失败。"));
			} finally {
				savingRef.current = false;
				setSaving(false);
			}
		},
		[
			canMaintain,
			ownerId,
			reload,
			replaceDraft,
			requestedDimensionIdRef,
			requestedModelIdRef,
			savingRef,
			setFailure,
			setSaving,
			show,
			syncWorkbenchUrl,
		],
	);

	const removeDimension = useCallback(
		async (definition: DimensionDefinitionView) => {
			if (savingRef.current || !canMaintain) return;
			const action = definition.status === "DRAFT" ? "删除" : "退役";
			if (!window.confirm(`确认${action}维度「${definition.name}」？`)) return;
			setFailure(null);
			savingRef.current = true;
			setSaving(true);
			try {
				const token = { id: definition.id, revision: definition.revision, checksum: definition.checksum };
				if (definition.status === "DRAFT") {
					await deleteDimensionDefinition(token);
				} else {
					await retireDimensionDefinition(token);
				}
				if (selectedDimensionId === definition.id) {
					requestedDimensionIdRef.current = "";
					syncWorkbenchUrl((params) => params.delete("dimensionDefinitionId"));
				}
				show(`维度已${action}：${definition.name}`);
				await reload();
			} catch (error) {
				setFailure(normalizeModelingRequestFailure(error, `${action}维度失败。`));
			} finally {
				savingRef.current = false;
				setSaving(false);
			}
		},
		[
			canMaintain,
			reload,
			requestedDimensionIdRef,
			savingRef,
			selectedDimensionId,
			setFailure,
			setSaving,
			show,
			syncWorkbenchUrl,
		],
	);

	return { goToGraph, removeModel, removeModels, goToDimensionGraph, cloneDimension, removeDimension };
}
