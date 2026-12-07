import apiClient from "@/api/apiClient";
import {
	createStandard,
	deleteStandard,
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

export type DocumentReferencedElement = {
	elementId: string;
	fieldNameCn?: string;
	fieldNameEn?: string;
	domain?: string;
	status?: string;
	elementVersion?: number;
	basisAttachmentId?: string;
	basisVersion?: string;
	currentVersion?: string;
	outdated?: boolean;
};

export type DocumentReferencedCodeSet = {
	codeTypeId: string;
	codeTypeCode?: string;
	codeTypeName?: string;
	bizCatalog?: string;
	status?: number;
	version?: string;
	basisAttachmentId?: string;
	basisVersion?: string;
	currentVersion?: string;
	outdated?: boolean;
};

export type BasisDocumentRef = {
	documentStandardId: string;
	documentStandardCode?: string;
	documentStandardName?: string;
	documentDomain?: string;
	attachmentId: string;
	fileName?: string;
	basisVersion?: string;
	currentAttachmentId?: string;
	currentFileName?: string;
	currentVersion?: string;
	outdated?: boolean;
	archived?: boolean;
};

export type DocumentFile = {
	id: string;
	standardId?: string;
	standardCode?: string;
	standardName?: string;
	standardDomain?: string;
	format?: string;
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
	pendingAttachmentId?: string | null;
	pendingApprovalStatus?: string | null;
	pendingVersion?: string | null;
	pendingSubmittedBy?: string | null;
	versionCount?: number;
	referencedElements?: DocumentReferencedElement[];
	referencedCodeSets?: DocumentReferencedCodeSet[];
};

export type DocumentLedgerCounts = {
	all: number;
	active: number;
	pending: number;
	archived: number;
	rejected: number;
};

export type DocumentFileLedgerPage = {
	content: DocumentFile[];
	total: number;
	page: number;
	size: number;
	counts?: DocumentLedgerCounts;
};

export type DocumentFileLedgerQuery = {
	keyword?: string;
	domain?: string;
	format?: string;
	status?: "ALL" | "ACTIVE" | "PENDING" | "ARCHIVED" | "REJECTED" | string;
	standardId?: string;
	page?: number;
	size?: number;
};

export type DocumentSettings = { allowedExtensions: string[]; maxFileSize: number };
export type DocumentGroups = { content: DocumentGroup[]; total: number };
export type UploadDocumentOptions = {
	replaceAttachmentId?: string;
	changeReason?: string;
	elementIds?: string[];
};

export const DOCUMENT_DOMAIN_PRESETS = ["管理制度", "数据规范", "操作规程"] as const;

export const suggestNextVersion = (currentVersion?: string | null): string => {
	const raw = String(currentVersion || "").trim();
	if (!raw) return "v1";
	const dotted = raw.match(/^(.*?)(\d+)$/);
	if (dotted) {
		const prefix = dotted[1];
		const nextNum = Number.parseInt(dotted[2], 10) + 1;
		return `${prefix}${nextNum}`;
	}
	return `${raw}.1`;
};

export const generateDocumentGroupCode = (seed?: string): string => {
	const now = new Date();
	const y = now.getFullYear();
	const m = String(now.getMonth() + 1).padStart(2, "0");
	const d = String(now.getDate()).padStart(2, "0");
	const clean = String(seed || "")
		.replace(/[^A-Za-z0-9]+/g, "_")
		.replace(/^_+|_+$/g, "")
		.toUpperCase()
		.slice(0, 20);
	const rand = Math.random().toString(36).slice(2, 6).toUpperCase();
	return `DOC_${clean ? `${clean}_` : ""}${y}${m}${d}_${rand}`.slice(0, 64);
};

export const validateDocumentMagicBytes = async (file: File): Promise<string | null> => {
	const ext = file.name.split(".").pop()?.toLowerCase() || "";
	if (!["pdf", "docx", "doc"].includes(ext)) return null;
	if (!file.size || file.size < 4 || typeof file.slice !== "function") return null;
	const headSlice = file.slice(0, 8);
	if (typeof headSlice.arrayBuffer !== "function") return null;
	try {
		const buf = new Uint8Array(await headSlice.arrayBuffer());
		if (buf.length < 4) return null;
		if (ext === "pdf") {
			// %PDF
			if (buf[0] !== 0x25 || buf[1] !== 0x50 || buf[2] !== 0x44 || buf[3] !== 0x46) {
				return "文件内容签名与 .pdf 格式不符，请确认上传真实 PDF 文档";
			}
		} else if (ext === "docx") {
			// ZIP PK\x03\x04 or PK\x05\x06
			if (buf[0] !== 0x50 || buf[1] !== 0x4b) {
				return "文件内容签名与 .docx 格式不符，请确认上传真实 Word(.docx) 文档";
			}
		} else if (ext === "doc") {
			// OLE2 D0 CF 11 E0
			if (buf[0] !== 0xd0 || buf[1] !== 0xcf || buf[2] !== 0x11 || buf[3] !== 0xe0) {
				return "文件内容签名与 .doc 格式不符，请确认上传真实 Word(.doc) 文档";
			}
		}
	} catch {
		// Fall through to backend signature validation if browser slice read fails
	}
	return null;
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

export const deleteDocumentGroup = (standardId: string) =>
	deleteStandard(standardId) as Promise<unknown>;

export const listDocumentFileLedger = (query: DocumentFileLedgerQuery = {}) => {
	const params: Record<string, unknown> = {
		page: query.page ?? 0,
		size: query.size ?? 10,
	};
	if (query.keyword?.trim()) params.keyword = query.keyword.trim();
	if (query.domain?.trim()) params.domain = query.domain.trim();
	if (query.format?.trim()) params.format = query.format.trim().toUpperCase();
	if (query.status?.trim()) params.status = query.status.trim().toUpperCase();
	if (query.standardId?.trim()) params.standardId = query.standardId.trim();
	return apiClient.get<DocumentFileLedgerPage>({
		url: "/modeling/standards/attachments",
		params,
	});
};

export const listDocumentFileVersions = (standardId: string, attachmentId: string) =>
	apiClient.get<DocumentFile[]>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/versions`,
	});

export const bindDocumentBasisElements = (standardId: string, attachmentId: string, elementIds: string[]) =>
	apiClient.put<DocumentReferencedElement[]>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/basis-elements`,
		data: { elementIds },
		_skipErrorToast: true,
	} as any);

export const bindDocumentBasisCodeSets = (standardId: string, attachmentId: string, codeTypeIds: string[]) =>
	apiClient.put<DocumentReferencedCodeSet[]>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/basis-code-sets`,
		data: { codeTypeIds },
		_skipErrorToast: true,
	} as any);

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
		_skipErrorToast: true,
	} as any);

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
	if (options?.elementIds?.length) {
		for (const id of options.elementIds) {
			if (id?.trim()) body.append("elementIds", id.trim());
		}
	}
	return uploadStandardAttachment(standardId, body);
}
