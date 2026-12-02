import apiClient from "@/api/apiClient";
import {
	createStandard,
	deleteStandardAttachment,
	getStandardSettings,
	listStandardAttachments,
	listStandards,
	uploadStandardAttachment,
} from "@/api/platformApi";

export type DocumentGroup = {
	id: string;
	code: string;
	name: string;
	domain?: string;
	currentVersion?: string;
	status?: string;
};
export type DocumentApprovalStatus =
	| "ACTIVE"
	| "APPROVED"
	| "PENDING_CREATE"
	| "PENDING_UPLOAD"
	| "PENDING_REPLACE"
	| "PENDING_UPDATE"
	| "PENDING_DELETE"
	| "WITHDRAWN"
	| "REJECTED"
	| "ARCHIVED"
	| string;

export type DocumentFile = {
	id: string;
	standardId?: string;
	fileName: string;
	contentType?: string;
	fileSize: number;
	sha256?: string;
	version?: string;
	createdDate?: string;
	createdBy?: string;
	approvalStatus?: DocumentApprovalStatus;
	supersedesAttachmentId?: string | null;
	replacedAttachmentId?: string | null;
	changeReason?: string | null;
	submittedBy?: string | null;
	submittedAt?: string | null;
	approvedBy?: string | null;
	approvedAt?: string | null;
	approvalComment?: string | null;
};
export type DocumentSettings = { allowedExtensions: string[]; maxFileSize: number };
export type DocumentGroups = { content: DocumentGroup[]; total: number };
export type UploadDocumentOptions = {
	replaceAttachmentId?: string;
	changeReason?: string;
};

export const listDocumentGroups = (keyword: string, page: number, size: number, domain?: string) => {
	const params: { keyword?: string; page: number; size: number; domain?: string } = {
		keyword: keyword.trim() || undefined,
		page,
		size,
	};
	const trimmedDomain = domain?.trim();
	if (trimmedDomain) {
		params.domain = trimmedDomain;
	}
	return listStandards(params) as Promise<DocumentGroups>;
};
export const createDocumentGroup = (values: { code: string; name: string; domain?: string; version: string }) =>
	createStandard({ ...values, status: "DRAFT", versionStatus: "DRAFT" }) as Promise<DocumentGroup>;
export const listDocumentFiles = (standardId: string, options?: { includePending?: boolean }) =>
	(options?.includePending
		? listStandardAttachments(standardId, true)
		: listStandardAttachments(standardId)) as Promise<DocumentFile[]>;
export const listPendingDocumentFiles = () =>
	apiClient.get<DocumentFile[]>({ url: "/modeling/standards/attachments/pending" });
export const getDocumentSettings = () => getStandardSettings() as Promise<DocumentSettings>;
export const deleteDocumentFile = (standardId: string, attachmentId: string) =>
	deleteStandardAttachment(standardId, attachmentId);
export const requestDeleteDocumentFile = (standardId: string, attachmentId: string, reason?: string) =>
	apiClient.post<DocumentFile>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/delete-request`,
		data: { reason: reason?.trim() || undefined },
	});
export const approveDocumentFile = (standardId: string, attachmentId: string, comment?: string) =>
	apiClient.post<DocumentFile>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/approve`,
		data: { comment: comment?.trim() || undefined },
		_skipErrorToast: true,
	} as any);
export const rejectDocumentFile = (standardId: string, attachmentId: string, comment?: string) =>
	apiClient.post<DocumentFile>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/reject`,
		data: { comment: comment?.trim() || undefined },
		_skipErrorToast: true,
	} as any);
export const withdrawDocumentFile = (standardId: string, attachmentId: string) =>
	apiClient.post<DocumentFile>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/withdraw`,
		_skipErrorToast: true,
	} as any);
export const downloadDocumentFile = (standardId: string, attachmentId: string) =>
	apiClient.get<Blob>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/download`,
		responseType: "blob",
	});

export function uploadDocumentFile(
	standardId: string,
	file: File,
	version: string,
	settings: DocumentSettings,
	options?: UploadDocumentOptions,
) {
	const extension = file.name.split(".").pop()?.toLowerCase() || "";
	if (!file.size) throw new Error("请选择非空文件");
	if (!version.trim()) throw new Error("请填写文件版本");
	if (!settings.allowedExtensions.map((value) => value.toLowerCase()).includes(extension))
		throw new Error("不支持的文件格式，请按允许的格式上传");
	if (file.size > settings.maxFileSize) throw new Error("文件大小超过允许的上限");
	const body = new FormData();
	body.append("file", file);
	body.append("version", version.trim());
	if (options?.replaceAttachmentId) {
		body.append("replaceAttachmentId", options.replaceAttachmentId);
	}
	if (options?.changeReason?.trim()) {
		body.append("changeReason", options.changeReason.trim());
	}
	return uploadStandardAttachment(standardId, body);
}
