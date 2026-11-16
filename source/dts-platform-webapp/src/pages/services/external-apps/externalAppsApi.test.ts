import type { AxiosInstance } from "axios";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
	createDataserviceClient,
	DATASERVICE_API_BASE,
	ExternalAppsApiError,
	externalAppsApi,
	setDataserviceClient,
	toExternalAppsError,
} from "./externalAppsApi";

const httpError = (status: number, data?: unknown) =>
	Object.assign(new Error(`HTTP ${status}`), { response: { status, data } });

function fakeClient(impl: Partial<Record<"get" | "post" | "put", (...args: unknown[]) => Promise<unknown>>>) {
	return impl as unknown as AxiosInstance;
}

describe("externalAppsApi (Sprint110 F3/T04)", () => {
	afterEach(() => setDataserviceClient(createDataserviceClient()));

	it("talks to the dataservice route with the portal cookie, not the shared apiClient", () => {
		const client = createDataserviceClient();
		expect(DATASERVICE_API_BASE).toBe("/dataservice/api");
		expect(client.defaults.baseURL).toBe("/dataservice/api");
		expect(client.defaults.withCredentials).toBe(true);
		expect(client.defaults.timeout).toBeGreaterThan(0);
	});

	it("unwraps the {status:200,data} envelope", async () => {
		const get = vi.fn().mockResolvedValue({
			data: { status: 200, code: null, message: "OK", data: { items: [], total: 0, page: 0, size: 20 } },
		});
		setDataserviceClient(fakeClient({ get }));
		await expect(externalAppsApi.list({ page: 0 })).resolves.toEqual({ items: [], total: 0, page: 0, size: 20 });
		expect(get).toHaveBeenCalledWith("/apps", { params: { page: 0 } });
	});

	it("maps an unreachable service to a local 'unavailable' error instead of a login redirect", async () => {
		setDataserviceClient(fakeClient({ get: vi.fn().mockRejectedValue(httpError(502)) }));
		const error = await externalAppsApi.list({}).catch((e) => e);
		expect(error).toBeInstanceOf(ExternalAppsApiError);
		expect(error.kind).toBe("unavailable");
		expect(error.message).toContain("数据服务暂不可用");
		expect(toExternalAppsError(new Error("Network Error")).kind).toBe("unavailable");
	});

	it("keeps the server's business message for rejected writes", async () => {
		setDataserviceClient(
			fakeClient({
				post: vi
					.fn()
					.mockRejectedValue(httpError(409, { status: -1, code: "APP_CODE_EXISTS", message: "应用编码已存在" })),
			}),
		);
		const error = await externalAppsApi.create({ appCode: "oa", appName: "办公" }).catch((e) => e);
		expect(error.kind).toBe("rejected");
		expect(error.code).toBe("APP_CODE_EXISTS");
		expect(error.message).toBe("应用编码已存在");
	});

	it("explains 401 and 403 in plain words", () => {
		expect(toExternalAppsError(httpError(401)).kind).toBe("unauthenticated");
		const forbidden = toExternalAppsError(httpError(403, { status: -1, code: "FORBIDDEN" }));
		expect(forbidden.kind).toBe("forbidden");
		expect(forbidden.message).toContain("OP_ADMIN");
	});

	it("sends the chosen token lifetime and never caches the token itself", async () => {
		const post = vi
			.fn()
			.mockResolvedValue({ data: { status: 200, data: { id: "t1", token: "dtsmdm_x", tokenHint: "abcd" } } });
		setDataserviceClient(fakeClient({ post }));
		const issued = await externalAppsApi.issueToken("app-1", 90);
		expect(post).toHaveBeenCalledWith("/apps/app-1/tokens", { ttlDays: 90 });
		expect(issued.token).toBe("dtsmdm_x");
	});
});
