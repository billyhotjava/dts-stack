import apiClient from "@/api/apiClient";

export type UnstructuredAssetCategory = "DOCUMENT" | "DRAWING" | "MEDIA" | "ARCHIVE" | "OTHER";
export type UnstructuredAssetDataLevel = "DATA_PUBLIC" | "DATA_INTERNAL" | "DATA_SECRET" | "DATA_CONFIDENTIAL";

export interface UnstructuredAssetItem {
	id: string;
	name: string;
	originalFilename: string;
	fileExt: string;
	contentType?: string | null;
	fileSize: number;
	sha256: string;
	category: UnstructuredAssetCategory | string;
	domainId?: string | null;
	ownerDept?: string | null;
	dataLevel: UnstructuredAssetDataLevel | string;
	tags?: string | null;
	description?: string | null;
	status: string;
	uploadedBy?: string | null;
	createdDate?: string | null;
	lastModifiedDate?: string | null;
	canManage?: boolean;
}

export interface UnstructuredAssetPage {
	content: UnstructuredAssetItem[];
	page: number;
	size: number;
	total: number;
	totalPages: number;
}

export interface UnstructuredAssetListParams {
	keyword?: string;
	category?: string;
	dataLevel?: string;
	page?: number;
	size?: number;
}

export interface UnstructuredAssetUploadPayload {
	file: File;
	name?: string;
	category: string;
	dataLevel: string;
	domainId?: string;
	ownerDept?: string;
	tags?: string;
	description?: string;
}

export interface UnstructuredAssetUpdatePayload {
	name?: string;
	category?: string;
	dataLevel?: string;
	tags?: string;
	description?: string;
}

export const listUnstructuredAssets = (params?: UnstructuredAssetListParams) =>
	apiClient.get<UnstructuredAssetPage>({
		url: "/catalog/unstructured-assets",
		params,
	});

export const getUnstructuredAsset = (id: string) =>
	apiClient.get<UnstructuredAssetItem>({
		url: `/catalog/unstructured-assets/${encodeURIComponent(id)}`,
	});

export const uploadUnstructuredAsset = (payload: UnstructuredAssetUploadPayload) => {
	const formData = new FormData();
	formData.append("file", payload.file);
	if (payload.name?.trim()) formData.append("name", payload.name.trim());
	if (payload.category?.trim()) formData.append("category", payload.category.trim());
	if (payload.dataLevel?.trim()) formData.append("dataLevel", payload.dataLevel.trim());
	if (payload.domainId?.trim()) formData.append("domainId", payload.domainId.trim());
	if (payload.ownerDept?.trim()) formData.append("ownerDept", payload.ownerDept.trim());
	if (payload.tags !== undefined) formData.append("tags", payload.tags.trim());
	if (payload.description !== undefined) formData.append("description", payload.description.trim());
	return apiClient.post<UnstructuredAssetItem>({
		url: "/catalog/unstructured-assets",
		data: formData,
	});
};

export const updateUnstructuredAsset = (id: string, data: UnstructuredAssetUpdatePayload) =>
	apiClient.put<UnstructuredAssetItem>({
		url: `/catalog/unstructured-assets/${encodeURIComponent(id)}`,
		data,
	});

export const deleteUnstructuredAsset = (id: string) =>
	apiClient.delete<{ deleted: boolean; id: string }>({
		url: `/catalog/unstructured-assets/${encodeURIComponent(id)}`,
	});

export const downloadUnstructuredAssetBlob = (id: string) =>
	apiClient.get<Blob>({
		url: `/catalog/unstructured-assets/${encodeURIComponent(id)}/download`,
		responseType: "blob",
	});

export function triggerBlobDownload(blob: Blob, filename: string): void {
	const url = window.URL.createObjectURL(blob);
	const link = document.createElement("a");
	link.href = url;
	link.download = filename || "asset";
	document.body.appendChild(link);
	link.click();
	link.remove();
	window.URL.revokeObjectURL(url);
}
