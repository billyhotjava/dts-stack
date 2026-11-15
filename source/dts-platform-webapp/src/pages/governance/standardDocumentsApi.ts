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
export type DocumentFile = {
	id: string;
	fileName: string;
	fileSize: number;
	version?: string;
	createdDate?: string;
};
export type DocumentSettings = { allowedExtensions: string[]; maxFileSize: number };
export type DocumentGroups = { content: DocumentGroup[]; total: number };

export const listDocumentGroups = (keyword: string, page: number, size: number) =>
	listStandards({ keyword: keyword.trim() || undefined, page, size }) as Promise<DocumentGroups>;
export const createDocumentGroup = (values: { code: string; name: string; domain?: string; version: string }) =>
	createStandard({ ...values, status: "DRAFT", versionStatus: "DRAFT" }) as Promise<DocumentGroup>;
export const listDocumentFiles = (standardId: string) => listStandardAttachments(standardId) as Promise<DocumentFile[]>;
export const getDocumentSettings = () => getStandardSettings() as Promise<DocumentSettings>;
export const deleteDocumentFile = (standardId: string, attachmentId: string) =>
	deleteStandardAttachment(standardId, attachmentId);
export const downloadDocumentFile = (standardId: string, attachmentId: string) =>
	apiClient.get<Blob>({
		url: `/modeling/standards/${standardId}/attachments/${attachmentId}/download`,
		responseType: "blob",
	});

export function uploadDocumentFile(standardId: string, file: File, version: string, settings: DocumentSettings) {
	const extension = file.name.split(".").pop()?.toLowerCase() || "";
	if (!file.size) throw new Error("请选择非空文件");
	if (!version.trim()) throw new Error("请填写文件版本");
	if (!settings.allowedExtensions.map((value) => value.toLowerCase()).includes(extension))
		throw new Error("不支持的文件格式，请按允许的格式上传");
	if (file.size > settings.maxFileSize) throw new Error("文件大小超过允许的上限");
	const body = new FormData();
	body.append("file", file);
	body.append("version", version.trim());
	return uploadStandardAttachment(standardId, body);
}
