import apiClient from "@/api/apiClient";
import { resolveScreenImageUploadUrl } from "../pages/screens/utils/screenImageUpload";

export type ScreenImageCategory = "BACKGROUND" | "ICON" | "DECORATION" | "GENERAL";

export interface ScreenImageAsset {
	id: string;
	filename: string;
	url: string;
	originalName?: string | null;
	displayName: string;
	category: string;
	contentType?: string | null;
	sizeBytes?: number | null;
	uploadedBy?: string | null;
	canManage?: boolean;
	createdAt?: string | null;
	updatedAt?: string | null;
}

export interface ScreenImageAssetPage {
	items: ScreenImageAsset[];
	page: number;
	size: number;
	total: number;
	totalPages: number;
}

export const SCREEN_IMAGE_CATEGORY_OPTIONS: Array<{ value: ScreenImageCategory; label: string }> = [
	{ value: "BACKGROUND", label: "背景图" },
	{ value: "ICON", label: "图标" },
	{ value: "DECORATION", label: "装饰" },
	{ value: "GENERAL", label: "通用" },
];

export const SCREEN_IMAGE_FILTER_OPTIONS: Array<{ value: "ALL" | ScreenImageCategory; label: string }> = [
	{ value: "ALL", label: "全部" },
	...SCREEN_IMAGE_CATEGORY_OPTIONS,
];

export function screenImageCategoryLabel(category?: string | null): string {
	const upper = String(category ?? "").trim().toUpperCase();
	for (let i = 0; i < SCREEN_IMAGE_CATEGORY_OPTIONS.length; i++) {
		if (SCREEN_IMAGE_CATEGORY_OPTIONS[i].value === upper) {
			return SCREEN_IMAGE_CATEGORY_OPTIONS[i].label;
		}
	}
	return upper || "通用";
}

function unwrapPayload<T>(res: unknown): T {
	if (res && typeof res === "object" && "data" in (res as Record<string, unknown>)) {
		const inner = (res as Record<string, unknown>).data;
		if (inner !== undefined) {
			return inner as T;
		}
	}
	return res as T;
}

export async function listScreenImageAssets(params?: {
	category?: string;
	keyword?: string;
	page?: number;
	size?: number;
}): Promise<ScreenImageAssetPage> {
	const query: Record<string, string | number> = {};
	if (params?.category && params.category !== "ALL") {
		query.category = params.category;
	}
	if (params?.keyword && params.keyword.trim()) {
		query.keyword = params.keyword.trim();
	}
	if (typeof params?.page === "number") {
		query.page = params.page;
	}
	if (typeof params?.size === "number") {
		query.size = params.size;
	}

	const raw = await apiClient.get<unknown>({
		url: "/infra/screen-images",
		params: query,
		_skipErrorToast: true,
	} as any);
	const payload = unwrapPayload<Partial<ScreenImageAssetPage> | null>(raw);
	return {
		items: Array.isArray(payload?.items) ? payload.items : [],
		page: typeof payload?.page === "number" ? payload.page : 0,
		size: typeof payload?.size === "number" ? payload.size : 24,
		total: typeof payload?.total === "number" ? payload.total : 0,
		totalPages: typeof payload?.totalPages === "number" ? payload.totalPages : 0,
	};
}

export async function uploadScreenImageAsset(
	file: File,
	options?: { category?: string; displayName?: string },
): Promise<{ url: string; filename?: string; id?: string; displayName?: string; category?: string }> {
	const formData = new FormData();
	formData.append("file", file);
	if (options?.category) {
		formData.append("category", options.category);
	}
	if (options?.displayName && options.displayName.trim()) {
		formData.append("displayName", options.displayName.trim());
	}
	const raw = await apiClient.post<unknown>({
		url: "/infra/screen-images/upload",
		data: formData,
		_skipErrorToast: true,
	} as any);
	const url = resolveScreenImageUploadUrl(raw);
	const unwrapped = unwrapPayload<Record<string, unknown> | null>(raw);
	if (!url) {
		throw new Error("上传返回格式异常");
	}
	return {
		url,
		filename: typeof unwrapped?.filename === "string" ? unwrapped.filename : undefined,
		id: typeof unwrapped?.id === "string" ? unwrapped.id : undefined,
		displayName: typeof unwrapped?.displayName === "string" ? unwrapped.displayName : undefined,
		category: typeof unwrapped?.category === "string" ? unwrapped.category : undefined,
	};
}

export async function updateScreenImageAsset(
	id: string,
	body: { displayName?: string; category?: string },
): Promise<ScreenImageAsset> {
	const raw = await apiClient.put<unknown>({
		url: `/infra/screen-images/${encodeURIComponent(id)}`,
		data: body,
		_skipErrorToast: true,
	} as any);
	return unwrapPayload<ScreenImageAsset>(raw);
}

export async function deleteScreenImageAsset(id: string): Promise<{ deleted: boolean; id: string }> {
	const raw = await apiClient.delete<unknown>({
		url: `/infra/screen-images/${encodeURIComponent(id)}`,
		_skipErrorToast: true,
	} as any);
	return unwrapPayload<{ deleted: boolean; id: string }>(raw);
}
