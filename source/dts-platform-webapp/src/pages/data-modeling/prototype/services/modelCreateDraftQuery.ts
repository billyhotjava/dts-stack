import { getModelSpecRevision } from "@/api/modelSpecApi";
import {
	emptyModelDraft,
	isModelSpecDraft,
	type ModelCreateKind,
	type ModelDraft,
	type ModelSpecDraft,
	type ModelWorkbenchContext,
} from "./modelWorkbenchService";

/** Reuses authorized canonical snapshots. Creating this draft never publishes, deploys or runs a model. */
export async function modelCreateDraftQuery(
	kind: ModelCreateKind,
	context: ModelWorkbenchContext,
	query: URLSearchParams,
): Promise<ModelDraft> {
	const draft = modelDraftForCategory(kind, context, query.get("categoryId") || "");
	const sourceId = query.get("fromOdsModelId");
	if (sourceId || query.has("fromOdsRevision") || query.has("fromOdsChecksum")) {
		const revision = query.get("fromOdsRevision") || "",
			checksum = query.get("fromOdsChecksum") || "";
		if (
			kind !== "fact" ||
			!isModelSpecDraft(draft) ||
			!sourceId ||
			!/^[1-9][0-9]{0,8}$/.test(revision) ||
			!/^[a-f0-9]{64}$/.test(checksum)
		)
			throw new Error("来源版本无效，请从来源模型重新发起草稿。");
		const source = await getModelSpecRevision(sourceId, Number(revision));
		if (
			source.compatibilityMode !== "CANONICAL" ||
			source.contractVersion !== 2 ||
			source.modelType !== "SOURCE" ||
			source.layer !== "ODS" ||
			source.revision !== Number(revision) ||
			source.checksum !== checksum
		) {
			throw new Error("所选来源不是可引用的贴源模型修订，请重新核对来源版本。");
		}
		Object.assign(draft, {
			planId: source.planId,
			domainId: source.domainId,
			name: `${source.name}明细`,
			description: source.description ?? "",
			physicalName: "",
			fields: source.fields.map((field) => ({ ...field, sourceFieldRef: null })),
			standardBindings: source.standardBindings.map((binding) => ({ ...binding })),
			implementationInputMode: "UPSTREAM_MODEL",
			sourceRefs: [],
			dependsOn: [{ modelSpecId: source.id, revision: source.revision }],
			authoringImplementationInputs: [{ modelSpecId: source.id, revision: source.revision, checksum: source.checksum }],
			fieldMappings: source.fields.map((field) => ({ sourceField: `src_0.${field.name}`, targetField: field.name })),
			grainStatement: "",
		} satisfies Partial<ModelSpecDraft>);
		return draft;
	}
	return draft;
}

function modelDraftForCategory(kind: ModelCreateKind, context: ModelWorkbenchContext, categoryId: string): ModelDraft {
	const draft = emptyModelDraft(kind === "dimension" ? "dimension-table" : kind, context);
	if (categoryId) {
		const matched = context.domains.find((domain) => domain.id === categoryId);
		if (matched) {
			const children = context.domains.filter((domain) => domain.parentCode === matched.code);
			draft.domainId = children.length === 1 ? children[0].id : matched.id;
		} else {
			draft.domainId = "";
		}
	}
	return draft;
}

export function createModelDraftFromMenu(
	kind: ModelCreateKind,
	category: string,
	actions: {
		createTab?: (kind: ModelCreateKind, category: string) => void;
		context: ModelWorkbenchContext | null;
		busy: boolean;
		confirmDiscard: () => boolean;
		replaceDraft: (draft: ModelDraft) => void;
		clearSelection: () => void;
		syncWorkbenchUrl: (update: (params: URLSearchParams) => void) => void;
	},
) {
	if (actions.createTab) {
		actions.createTab(kind, category);
		return;
	}
	if (actions.busy || !actions.context || !actions.confirmDiscard()) return;
	actions.replaceDraft(modelDraftForCategory(kind, actions.context, category));
	actions.clearSelection();
	actions.syncWorkbenchUrl((params) => {
		for (const key of [
			"modelSpecId",
			"dimensionDefinitionId",
			"fromOdsModelId",
			"fromOdsRevision",
			"fromOdsChecksum",
			"draftIntentId",
		])
			params.delete(key);
		params.set("step", "definition");
		params.set("view", "visual");
	});
}
