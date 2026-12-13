import api from "./apiClient";

export type StorageApprovalEffectiveStatus =
	| "UNSUBMITTED"
	| "PENDING"
	| "APPROVED"
	| "REJECTED"
	| "STALE"
	| string;

export interface TableStorageApprovalItemDTO {
	requestId?: string | null;
	sourceTable?: string | null;
	targetSchema?: string | null;
	targetTable: string;
	targetTableKey: string;
	writeMode?: string | null;
	taskConfigChecksum?: string | null;
	status: StorageApprovalEffectiveStatus;
	approved: boolean;
	canApprove: boolean;
	mismatchReason?: string | null;
	requester?: string | null;
	reason?: string | null;
	requestedAt?: string | null;
	approver?: string | null;
	decidedAt?: string | null;
	decisionNotes?: string | null;
	lastExecutionId?: string | null;
	lastExecutedAt?: string | null;
	lastExecutedBy?: string | null;
}

export interface TaskStorageApprovalSummaryDTO {
	taskId: number;
	taskName?: string | null;
	ownerDept?: string | null;
	strictMode: boolean;
	autoApproval?: boolean;
	allApproved: boolean;
	totalTables: number;
	approvedCount: number;
	pendingCount: number;
	rejectedCount: number;
	unsubmittedCount: number;
	staleCount: number;
	blockingReason?: string | null;
	tables: TableStorageApprovalItemDTO[];
}

export interface StorageApprovalRequestDTO {
	id: string;
	taskId: number;
	taskName?: string | null;
	ownerDept?: string | null;
	sourceTable?: string | null;
	targetSchema?: string | null;
	targetTable: string;
	targetTableKey: string;
	writeMode?: string | null;
	taskConfigChecksum?: string | null;
	status: string;
	requester?: string | null;
	reason?: string | null;
	approver?: string | null;
	decidedAt?: string | null;
	decisionNotes?: string | null;
	lastExecutionId?: string | null;
	lastExecutedAt?: string | null;
	lastExecutedBy?: string | null;
	createdAt?: string | null;
}

export function getTaskStorageApprovals(taskId: number): Promise<TaskStorageApprovalSummaryDTO> {
	return api.get<TaskStorageApprovalSummaryDTO>({
		url: `/ingestion/tasks/${taskId}/storage-approvals`,
		_skipErrorToast: true,
	} as any);
}

export function submitTaskStorageApprovals(
	taskId: number,
	payload?: { targetTables?: string[]; reason?: string },
): Promise<TaskStorageApprovalSummaryDTO> {
	return api.post<TaskStorageApprovalSummaryDTO>({
		url: `/ingestion/tasks/${taskId}/storage-approvals`,
		data: payload || {},
		_skipErrorToast: true,
	} as any);
}

export function decideStorageApproval(
	requestId: string,
	payload: { approved: boolean; notes?: string },
): Promise<StorageApprovalRequestDTO> {
	return api.post<StorageApprovalRequestDTO>({
		url: `/ingestion/storage-approvals/${requestId}/decide`,
		data: payload,
		_skipErrorToast: true,
	} as any);
}

export function listPendingStorageApprovals(params?: {
	ownerDept?: string;
	limit?: number;
}): Promise<StorageApprovalRequestDTO[]> {
	return api.get<StorageApprovalRequestDTO[]>({
		url: "/ingestion/storage-approvals/pending",
		params,
		_skipErrorToast: true,
	} as any);
}
