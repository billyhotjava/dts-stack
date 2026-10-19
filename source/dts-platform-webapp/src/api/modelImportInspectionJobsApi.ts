import api from "@/api/apiClient";
import type { DbtArchiveInspection, ModelSpecImportPreviewJob } from "./modelSpecImportApi";

const base = "/modeling/model-spec-imports/dbt/inspection-jobs";
export const submitImportInspection = (planId: string, archive: File) => {
	const data = new FormData();
	data.append("archive", archive);
	return api.post<ModelSpecImportPreviewJob>({ url: base, params: { planId }, data, _skipErrorToast: true } as any);
};
export const getImportInspectionJob = (id: string) =>
	api.get<ModelSpecImportPreviewJob>({ url: `${base}/${encodeURIComponent(id)}`, _skipErrorToast: true } as any);
export const getImportInspectionResult = (id: string) =>
	api.get<DbtArchiveInspection>({ url: `${base}/${encodeURIComponent(id)}/result`, _skipErrorToast: true } as any);
export const cancelImportInspection = (id: string) =>
	api.post<ModelSpecImportPreviewJob>({
		url: `${base}/${encodeURIComponent(id)}/cancel`,
		_skipErrorToast: true,
	} as any);
export const listImportInspections = () =>
	api.get<ModelSpecImportPreviewJob[]>({ url: base, _skipErrorToast: true } as any);
