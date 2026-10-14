import { afterEach, beforeEach, expect, it, vi } from "vitest";

vi.mock("@/api/apiClient", () => ({ refreshPortalSessionIfPossible: vi.fn() }));
vi.mock("@/store/userStore", () => ({
	default: { getState: () => ({ actions: { clearUserInfoAndToken: vi.fn() } }) },
}));
vi.mock("@/utils/portalSessionStorage", () => ({ markPortalSessionLogout: vi.fn() }));
vi.mock("@/routes/constants", () => ({
	resolveCurrentAppPath: () => "/bi/screens",
	resolveLoginHref: (path: string) => `/login?redirect=${encodeURIComponent(path)}`,
}));

import { analyticsApi, fetchWithPlatformAuth, HttpError } from "./analyticsApi";

const request = vi.fn();
beforeEach(() => {
	vi.useFakeTimers();
	request.mockReset();
	vi.stubGlobal("fetch", request);
});
afterEach(() => {
	vi.useRealTimers();
	vi.unstubAllGlobals();
});

const settle = async <T>(promise: Promise<T>) => {
	await vi.runAllTimersAsync();
	return await promise;
};

it("retries a read that failed inside the gateway with an empty 500", async () => {
	request
		.mockResolvedValueOnce(new Response(null, { status: 500 }))
		.mockResolvedValueOnce(new Response("[]", { status: 200 }));

	const response = await settle(fetchWithPlatformAuth("/bi/api/screen-templates"));

	expect(response.status).toBe(200);
	expect(request).toHaveBeenCalledTimes(2);
});

it("does not retry writes or errors that carry a body from the service", async () => {
	request.mockResolvedValue(new Response(null, { status: 500 }));
	await settle(fetchWithPlatformAuth("/bi/api/screen-templates", { method: "POST" }));
	expect(request).toHaveBeenCalledTimes(1);

	request.mockReset();
	request.mockResolvedValue(new Response('{"code":"BOOM"}', { status: 500 }));
	await settle(fetchWithPlatformAuth("/bi/api/screen-templates"));
	expect(request).toHaveBeenCalledTimes(1);
});

it("explains a persistent empty gateway failure instead of an empty HTTP 500", async () => {
	request.mockImplementation(async () => new Response(null, { status: 500 }));

	const failure = settle(analyticsApi.listScreenTemplates().catch((error: unknown) => error));
	const error = (await failure) as HttpError;

	expect(request).toHaveBeenCalledTimes(3);
	expect(error).toBeInstanceOf(HttpError);
	expect(error.message).toContain("平台服务可能正在重启");
	expect(error.code).toBe("GATEWAY_UPSTREAM_UNAVAILABLE");
	expect(error.retryable).toBe(true);
});
