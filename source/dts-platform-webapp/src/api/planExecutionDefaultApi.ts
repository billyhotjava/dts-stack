import api from "@/api/apiClient";
import type { PlanExecutionDeployment } from "@/api/modelSpecApi";

export type PlanningDefaultTarget = { environment: string; executionTargetKey: string };

export type PlanningDefaultModel = {
	modelSpecId: string;
	name: string;
	modelRevision: number;
	implementationRevision: number;
	targetIdentifier: string;
	inCurrentScope: boolean;
};

export type PlanningDefaultPreview = PlanningDefaultTarget & {
	bindingId: string | null;
	bindingVersion: number | null;
	scopeChecksum: string | null;
	models: PlanningDefaultModel[];
	eligibleExistingBindings: {
		bindingId: string;
		bindingVersion: number;
		jobRevision: number;
		modelCount: number;
		defaultBinding: boolean;
	}[];
	previewChecksum: string;
	canSync: boolean;
};

export type PlanningDefaultSync = PlanningDefaultTarget & {
	previewChecksum: string;
	deploymentId: string;
	bindingId?: string;
	expectedBindingVersion?: number;
};

const resource = (planId: string) =>
	`/modeling/plans/${encodeURIComponent(planId)}/execution-bindings/planning-default`;

export const getPlanningDefaultPreview = (planId: string, params: PlanningDefaultTarget) =>
	api.get<PlanningDefaultPreview>({ url: resource(planId), params, _skipErrorToast: true } as any);

export const syncPlanningDefault = (planId: string, data: PlanningDefaultSync) =>
	api.post<PlanExecutionDeployment>({ url: `${resource(planId)}/sync`, data, _skipErrorToast: true } as any);
