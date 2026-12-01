import axios, { type AxiosError, type AxiosInstance } from "axios";

/**
 * Sprint110 F3/T04 + Sprint110 F6: client for the dts-dataservice management API (`/dataservice/api/apps`).
 *
 * It deliberately does not use the shared apiClient: that client treats 502/503/504 as "back end
 * down, go to login". dts-dataservice is an independent service, so when it is unavailable only this
 * tab shows an error and the rest of the portal keeps working.
 */
export const DATASERVICE_API_BASE = "/dataservice/api";

export type AppStatus = "ACTIVE" | "DISABLED";
export type TokenState = "ACTIVE" | "EXPIRED" | "REVOKED";

export type ExternalAppListItem = {
	id: string;
	appCode: string;
	appName: string;
	ownerUnit?: string | null;
	contact?: string | null;
	status: AppStatus;
	qpsLimit?: number | null;
	maxLevel?: string | null;
	grants: string[];
	ipCount: number;
	activeTokenCount: number;
	todayCalls: number;
	createdAt?: string;
	updatedAt?: string;
};

export type PageResult<T> = { items: T[]; total: number; page: number; size: number };

export type ExternalAppToken = {
	id: string;
	tokenHint: string;
	expiresAt?: string | null;
	state: TokenState;
	revokedAt?: string | null;
	revokedBy?: string | null;
	createdBy?: string | null;
	createdAt?: string;
};

export type ExternalAppDetail = {
	id: string;
	appCode: string;
	appName: string;
	ownerUnit?: string | null;
	contact?: string | null;
	status: AppStatus;
	qpsLimit?: number | null;
	maxLevel?: string | null;
	remark?: string | null;
	createdBy?: string | null;
	createdAt?: string;
	updatedBy?: string | null;
	updatedAt?: string;
	grants: string[];
	/** Subset of granted DATA APIs that also have controlled write access (Sprint113 S8/T04). */
	writeGrants?: string[];
	cidrs: string[];
	tokens: ExternalAppToken[];
	apiCatalog: Record<string, string>;
	productOptions?: Record<string, string>;
	productGrants?: { productId: string; productCode: string; expiresAt?: string }[];
	apiOptions?: ApiOption[];
	/** False when dts-platform could not be reached: data APIs cannot be newly granted for now. */
	dataCatalogAvailable?: boolean;
};

export type ApiOptionGroup = "MDM" | "METADATA" | "DICT" | "DATA";

/** A grantable API: master data (MDM), built-in metadata (METADATA), data dictionary (DICT), or a published data API (DATA). */
export type ApiOption = {
	code: string;
	name: string;
	group: ApiOptionGroup;
	level?: string | null;
	/** False for a granted data API that is no longer published. */
	available: boolean;
	/** True when the underlying data API supports controlled write operations (Sprint113 S8/T04). */
	allowWrite?: boolean;
};

export type IssuedToken = { id: string; token: string; tokenHint: string; expiresAt?: string | null };

export type DailyStat = { day: string; apiCode: string; calls: number; denied: number };
export type StatsView = { days: number; items: DailyStat[] };

/** Apps holding a grant on one API and its calls over the last `days` days (used by the data product page). */
export type ApiUsage = {
	apiCode: string;
	apps: { id: string; appCode: string; appName: string; status: AppStatus }[];
	calls: number;
	denied: number;
};
export type ApiUsageView = { days: number; items: ApiUsage[] };

export type AppCreateInput = {
	appCode: string;
	appName: string;
	ownerUnit?: string;
	contact?: string;
	qpsLimit?: number | null;
	maxLevel?: string | null;
	remark?: string;
};

export type AppUpdateInput = {
	appName: string;
	ownerUnit?: string;
	contact?: string;
	status?: AppStatus;
	qpsLimit?: number | null;
	maxLevel?: string | null;
	remark?: string;
};

export type ExternalAppsErrorKind = "unavailable" | "unauthenticated" | "forbidden" | "notFound" | "rejected";

/** Error raised by every call; `kind` drives the tab's error state, `message` is safe to show. */
export class ExternalAppsApiError extends Error {
	readonly kind: ExternalAppsErrorKind;
	readonly code?: string;
	readonly httpStatus?: number;

	constructor(kind: ExternalAppsErrorKind, message: string, code?: string, httpStatus?: number) {
		super(message);
		this.name = "ExternalAppsApiError";
		this.kind = kind;
		this.code = code;
		this.httpStatus = httpStatus;
	}
}

type Envelope<T> = { status: number; code?: string | null; message?: string | null; data: T };

const UNAVAILABLE_MESSAGE = "数据服务暂不可用，请稍后重试；平台其他功能不受影响。";

export function toExternalAppsError(error: unknown): ExternalAppsApiError {
	if (error instanceof ExternalAppsApiError) return error;
	const axiosError = error as AxiosError<Partial<Envelope<unknown>>>;
	const response = axiosError?.response;
	if (!response) {
		return new ExternalAppsApiError("unavailable", UNAVAILABLE_MESSAGE);
	}
	const status = response.status;
	const body = response.data && typeof response.data === "object" ? response.data : undefined;
	const code = body?.code ?? undefined;
	const message = typeof body?.message === "string" && body.message.trim() ? body.message : undefined;
	if (status === 502 || status === 503 || status === 504) {
		return new ExternalAppsApiError("unavailable", UNAVAILABLE_MESSAGE, code, status);
	}
	if (status === 401) {
		return new ExternalAppsApiError("unauthenticated", "登录已失效，请刷新页面后重新登录。", code, status);
	}
	if (status === 403) {
		return new ExternalAppsApiError(
			"forbidden",
			"仅所级管理员（所级数据管理员、所级领导或运维管理员）可以管理外部应用。",
			code,
			status,
		);
	}
	if (status === 404) {
		return new ExternalAppsApiError("notFound", message ?? "外部应用不存在或已被删除。", code, status);
	}
	return new ExternalAppsApiError("rejected", message ?? `请求失败（HTTP ${status}）`, code, status);
}

export function createDataserviceClient(): AxiosInstance {
	return axios.create({
		baseURL: DATASERVICE_API_BASE,
		timeout: 15000,
		withCredentials: true,
		headers: { "Content-Type": "application/json;charset=utf-8" },
	});
}

let client: AxiosInstance = createDataserviceClient();

/** Test hook: replace the HTTP client. */
export function setDataserviceClient(next: AxiosInstance) {
	client = next;
}

async function call<T>(run: (http: AxiosInstance) => Promise<{ data: Envelope<T> }>): Promise<T> {
	try {
		const response = await run(client);
		const body = response.data;
		if (!body || typeof body !== "object" || body.status !== 200) {
			throw new ExternalAppsApiError(
				"rejected",
				body?.message || "数据服务返回了无法识别的结果",
				body?.code ?? undefined,
			);
		}
		return body.data;
	} catch (error) {
		throw toExternalAppsError(error);
	}
}

export const externalAppsApi = {
	apiUsage: (apiCodes: string[], days?: number) =>
		call<ApiUsageView>((http) =>
			http.get("/api-usage", { params: { codes: apiCodes, days }, paramsSerializer: { indexes: null } }),
		),
	list: (params: { keyword?: string; status?: string; page?: number; size?: number }) =>
		call<PageResult<ExternalAppListItem>>((http) => http.get("/apps", { params })),
	detail: (id: string) => call<ExternalAppDetail>((http) => http.get(`/apps/${encodeURIComponent(id)}`)),
	create: (input: AppCreateInput) => call<ExternalAppDetail>((http) => http.post("/apps", input)),
	update: (id: string, input: AppUpdateInput) =>
		call<ExternalAppDetail>((http) => http.put(`/apps/${encodeURIComponent(id)}`, input)),
	issueToken: (id: string, ttlDays: number) =>
		call<IssuedToken>((http) => http.post(`/apps/${encodeURIComponent(id)}/tokens`, { ttlDays })),
	revokeToken: (id: string, tokenId: string) =>
		call<ExternalAppDetail>((http) =>
			http.post(`/apps/${encodeURIComponent(id)}/tokens/${encodeURIComponent(tokenId)}/revoke`),
		),
	replaceGrants: (id: string, apiCodes: string[], writeApiCodes: string[] = []) =>
		call<ExternalAppDetail>((http) =>
			http.put(`/apps/${encodeURIComponent(id)}/grants`, { apiCodes, writeApiCodes }),
		),
	grantProduct: (id: string, productId: string, expiresAt?: string) =>
		call<ExternalAppDetail>((http) =>
			http.put(`/apps/${encodeURIComponent(id)}/product-grants/${encodeURIComponent(productId)}`, { expiresAt }),
		),
	revokeProduct: (id: string, productId: string) =>
		call<ExternalAppDetail>((http) =>
			http.delete(`/apps/${encodeURIComponent(id)}/product-grants/${encodeURIComponent(productId)}`),
		),
	replaceIps: (id: string, cidrs: string[]) =>
		call<ExternalAppDetail>((http) => http.put(`/apps/${encodeURIComponent(id)}/ips`, { cidrs })),
	stats: (id: string, days = 7) =>
		call<StatsView>((http) => http.get(`/apps/${encodeURIComponent(id)}/stats`, { params: { days } })),
};
