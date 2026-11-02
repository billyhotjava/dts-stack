import api from "@/api/apiClient";
import type { ModelSpecLayer } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { OdsPreparation } from "./odsPreparationApi";

export type MaterializationPlanStrategy = "WITH_MISSING_UPSTREAMS" | "CURRENT_ONLY";
export type MaterializationPlanAction = "BUILD" | "REUSE";
export type MaterializationPlanDependencyRole = "ROOT" | "UPSTREAM" | "DIMENSION" | "MIXED";
export type MaterializationPlanEntry = {
	modelSpecId: string;
	modelName: string;
	modelRevision: number;
	modelChecksum: string;
	implementationRevision: number;
	implementationChecksum: string;
	dependencyChecksum: string;
	layer: ModelSpecLayer;
	dependencyRole: MaterializationPlanDependencyRole;
	topologyLevel: number;
	action: MaterializationPlanAction;
	reasonCode: string;
	relationEvidenceId?: string | null;
	targetRelation?: string | null;
};
export type MaterializationPlanBlocker = {
	code: string;
	modelSpecId?: string | null;
	message: string;
	details: Record<string, unknown>;
};
export type MaterializationPlanPreview = {
	planId: string;
	environment: string;
	strategy: MaterializationPlanStrategy;
	planChecksum: string;
	canStart: boolean;
	requestedModelSpecIds: string[];
	orderedEntries: MaterializationPlanEntry[];
	blockers: MaterializationPlanBlocker[];
	odsPreparation?: OdsPreparation[];
};
export type MaterializationPlanPreviewRequest = {
	environment: string;
	requestedModelSpecIds: string[];
	strategy: MaterializationPlanStrategy;
};

const materializationPlanResource = (planId: string) =>
	`/modeling/plans/${encodeURIComponent(planId)}/materialization-plans`;

export const previewMaterializationPlan = (planId: string, data: MaterializationPlanPreviewRequest) =>
	api.post<MaterializationPlanPreview>({
		url: `${materializationPlanResource(planId)}/preview`,
		data,
		_skipErrorToast: true,
	} as any);
