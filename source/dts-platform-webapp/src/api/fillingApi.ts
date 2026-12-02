import apiClient from "@/api/apiClient";

export type FillFieldType = "STRING" | "NUMBER" | "DATE" | "BOOLEAN" | "ENUM";

export type FillFieldSpec = {
	name: string;
	label: string;
	type: FillFieldType;
	required: boolean;
	options?: string[];
	defaultValue?: string | null;
};

export type FillForm = {
	id: string;
	code: string;
	name: string;
	description?: string | null;
	targetSchema: string;
	targetTable: string;
	fieldsJson: string;
	status: "DRAFT" | "PUBLISHED" | string;
	ownerDept?: string | null;
	createdBy?: string | null;
	createdAt?: string | null;
	updatedAt?: string | null;
};

export type FillFormUpsertPayload = {
	code?: string;
	name: string;
	description?: string;
	targetSchema?: string;
	targetTable: string;
	fields: FillFieldSpec[];
};

export type FillTaskView = {
	id: string;
	formId: string;
	formCode?: string | null;
	formName?: string | null;
	fields: FillFieldSpec[];
	title: string;
	periodKey?: string | null;
	assigneeLogin?: string | null;
	assigneeDept?: string | null;
	dueAt?: string | null;
	status: "OPEN" | "CLOSED" | string;
	createdBy?: string | null;
	createdAt?: string | null;
	mySubmissionId?: string;
	mySubmissionStatus?: string;
	myRowCount?: number;
	myReviewComment?: string | null;
	myRows?: Record<string, unknown>[];
};

export type FillTaskCreatePayload = {
	formId: string;
	title: string;
	periodKey?: string;
	assigneeLogin?: string;
	assigneeDept?: string;
	dueAt?: string;
};

export type FillSubmission = {
	id: string;
	taskId: string;
	formId: string;
	submitterLogin: string;
	submitterDept?: string | null;
	status: "DRAFT" | "SUBMITTED" | "APPROVED" | "REJECTED" | string;
	rowCount: number;
	rowsJson: string;
	reviewComment?: string | null;
	reviewedBy?: string | null;
	reviewedAt?: string | null;
	submittedAt?: string | null;
	createdAt?: string | null;
	updatedAt?: string | null;
};

export type FillValidationError = {
	rowNo: number;
	field: string;
	message: string;
};

export type FillSaveResult = {
	submission: FillSubmission;
	validationErrors: FillValidationError[];
};

export type FillImportResult = {
	saved?: boolean;
	importedCount: number;
	errorCount: number;
	errors: FillValidationError[];
	rows: Record<string, unknown>[];
	submission: FillSubmission | null;
};

export type FillDepartmentSummary = {
	deptCode: string;
	totalTasks: number;
	submittedTasks?: number;
	approvedTasks?: number;
	completionRate?: number;
	completionRatePct?: number;
	submittedCount?: number;
	approvedCount?: number;
};

export type FillSummary = {
	totalTasks: number;
	openTasks: number;
	totalSubmissions: number;
	draftCount: number;
	submittedCount: number;
	approvedCount: number;
	rejectedCount: number;
	approvedRows: number;
	byDepartment?: FillDepartmentSummary[] | null;
};

export function parseFillFormFields(fieldsJson?: string | null): FillFieldSpec[] {
	if (!fieldsJson) return [];
	try {
		const parsed = JSON.parse(fieldsJson);
		return Array.isArray(parsed) ? (parsed as FillFieldSpec[]) : [];
	} catch {
		return [];
	}
}

export const listFillForms = (params?: { status?: string; keyword?: string }) =>
	apiClient.get<FillForm[]>({ url: "/filling/forms", params });

export const getFillForm = (id: string) =>
	apiClient.get<FillForm>({ url: `/filling/forms/${encodeURIComponent(id)}` });

export const createFillForm = (data: FillFormUpsertPayload) =>
	apiClient.post<FillForm>({ url: "/filling/forms", data });

export const updateFillForm = (id: string, data: FillFormUpsertPayload) =>
	apiClient.put<FillForm>({ url: `/filling/forms/${encodeURIComponent(id)}`, data });

export const publishFillForm = (id: string) =>
	apiClient.post<FillForm>({ url: `/filling/forms/${encodeURIComponent(id)}/publish` });

export const deleteFillForm = (id: string) =>
	apiClient.delete<boolean>({ url: `/filling/forms/${encodeURIComponent(id)}` });

export const listFillTasks = (params?: { formId?: string; status?: string }) =>
	apiClient.get<FillTaskView[]>({ url: "/filling/tasks", params });

export const createFillTask = (data: FillTaskCreatePayload) =>
	apiClient.post<FillTaskView>({ url: "/filling/tasks", data });

export const closeFillTask = (id: string) =>
	apiClient.post<FillTaskView>({ url: `/filling/tasks/${encodeURIComponent(id)}/close` });

export const listMyFillTasks = () =>
	apiClient.get<FillTaskView[]>({ url: "/filling/my-tasks" });

export const listFillSubmissions = (params?: { taskId?: string; formId?: string; status?: string }) =>
	apiClient.get<FillSubmission[]>({ url: "/filling/submissions", params });

export const saveFillDraft = (taskId: string, rows: Record<string, unknown>[]) =>
	apiClient.post<FillSaveResult>({
		url: `/filling/tasks/${encodeURIComponent(taskId)}/rows`,
		data: { rows },
	});

export const submitFillRows = (taskId: string, rows: Record<string, unknown>[]) =>
	apiClient.post<FillSaveResult>({
		url: `/filling/tasks/${encodeURIComponent(taskId)}/submit`,
		data: { rows },
	});

export const reviewFillSubmission = (id: string, payload: { approved: boolean; comment?: string }) =>
	apiClient.post<FillSubmission>({
		url: `/filling/submissions/${encodeURIComponent(id)}/review`,
		data: payload,
	});

export const getFillSummary = (params?: { formId?: string; taskId?: string }) =>
	apiClient.get<FillSummary>({ url: "/filling/summary", params });

export const queryFillRecords = (params?: {
	formId?: string;
	periodKey?: string;
	submitter?: string;
	limit?: number;
}) => apiClient.get<Record<string, unknown>[]>({ url: "/filling/records", params });

export const downloadFillTemplate = (formId: string) =>
	apiClient.get<Blob>({
		url: `/filling/forms/${encodeURIComponent(formId)}/template.xlsx`,
		responseType: "blob",
	});

export const downloadFillTaskTemplate = (taskId: string) =>
	apiClient.get<Blob>({
		url: `/filling/tasks/${encodeURIComponent(taskId)}/template.xlsx`,
		responseType: "blob",
	});

export const importFillExcel = (taskId: string, file: File) => {
	const formData = new FormData();
	formData.append("file", file);
	return apiClient.post<FillImportResult>({
		url: `/filling/tasks/${encodeURIComponent(taskId)}/import`,
		data: formData,
		headers: { "Content-Type": "multipart/form-data" },
	});
};

export const importFillFile = importFillExcel;

export const exportFillRecords = (formId: string, periodKey?: string) =>
	apiClient.get<Blob>({
		url: `/filling/forms/${encodeURIComponent(formId)}/export.xlsx`,
		params: periodKey?.trim() ? { periodKey: periodKey.trim() } : undefined,
		responseType: "blob",
	});

export const exportFillRecordsCsv = (
	formId: string,
	params?: string | { periodKey?: string; dept?: string; keyword?: string },
) => {
	const queryParams =
		typeof params === "string"
			? params.trim()
				? { periodKey: params.trim() }
				: undefined
			: params
				? {
						...(params.periodKey?.trim() ? { periodKey: params.periodKey.trim() } : {}),
						...(params.dept?.trim() ? { dept: params.dept.trim() } : {}),
						...(params.keyword?.trim() ? { keyword: params.keyword.trim() } : {}),
					}
				: undefined;
	return apiClient.get<Blob>({
		url: `/filling/forms/${encodeURIComponent(formId)}/export.csv`,
		params: queryParams && Object.keys(queryParams).length > 0 ? queryParams : undefined,
		responseType: "blob",
	});
};
