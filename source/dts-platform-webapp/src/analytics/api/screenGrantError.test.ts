import { afterEach, expect, it, vi } from "vitest";
import { refreshPortalSessionIfPossible } from "@/api/apiClient";
import { analyticsApi } from "./analyticsApi";

vi.mock("@/api/apiClient", () => ({ refreshPortalSessionIfPossible: vi.fn() }));
vi.mock("@/store/userStore", () => ({ default: { getState: () => ({}) } }));
vi.mock("@/routes/constants", () => ({ resolveCurrentAppPath: vi.fn(), resolveLoginHref: vi.fn() }));

afterEach(() => vi.unstubAllGlobals());

it("explains manager delegation failures and keeps the request ID", async () => {
	const code = "SCREEN_MANAGER_GRANT_FORBIDDEN";
	vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json({ code }, {
		status: 403, headers: { "x-request-id": "grant-request" },
	})));
	await expect(analyticsApi.addScreenGrant(96, { granteeType: "USER", granteeId: "recipient", permission: "MANAGER" }))
		.rejects.toMatchObject({
			status: 403, code, requestId: "grant-request",
			message: "只有这张大屏的创建者或超级管理员可以授予「管理者」权限。请联系其中一位完成授权。",
		});
});

const addGrant = () => analyticsApi.addScreenGrant(96, { granteeType: "USER", granteeId: "recipient", permission: "VIEWER" });
const batchGrant = () => analyticsApi.batchAddScreenGrants({ screenIds: [96], targets: [{ granteeType: "USER", granteeId: "recipient" }] });

it.each([
	[400, "granteeType, granteeId, and permission are required", "请选择要授权的用户或角色"],
	[400, "granteeType must be USER or ROLE", "授权对象只能是用户或角色"],
	[400, "permission must be VIEWER or MANAGER (READ/EDIT accepted for backward compatibility)", "请选择「查看者」或「管理者」"],
	[400, "permission must be VIEWER or MANAGER", "请选择「查看者」或「管理者」"],
	[400, "cannot modify your own screen permission", "无法修改自己的大屏权限"],
	[400, "levelOverride is only allowed on VIEWER grants", "只有「查看者」权限支持越级访问"],
	[403, "levelOverride requires screen owner or institute admin", "当前账号无权授予越级访问权限"],
	[403, "only screen owner or superuser may grant MANAGER permission", "只有这张大屏的创建者或超级管理员"],
] as const)("explains single-screen error %s %s", async (status, error, expected) => {
	vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json({ error }, { status })));
	await expect(addGrant()).rejects.toMatchObject({ status, message: expect.stringContaining(expected) });
});

it.each([
	[400, "request body is required", "缺少批量授权信息"],
	[400, "batch grants only support VIEWER permission", "批量授权仅支持「查看者」权限"],
	[400, "screenIds must contain 1..100 screen IDs", "1 至 100 块大屏"],
	[400, "targets must contain 1..200 grantees", "1 至 200 个用户或角色"],
	[403, "no permission to manage grants on screen 96", "无权管理编号为 96 的大屏权限"],
	[404, "screen not found: 96", "找不到编号为 96 的大屏"],
] as const)("explains batch error %s %s", async (status, error, expected) => {
	vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json({ error }, { status })));
	await expect(batchGrant()).rejects.toMatchObject({ status, message: expect.stringContaining(expected) });
});

it.each([
	[403, "department leader/data-owner may only grant their own department data scope", "你只能授权查看本部门数据"],
	[403, "non-owner department leader/data-owner must include their own department scope when sharing", "授权时须包含本部门"],
	[403, "cross-department data grant requires institute or department leader/data-owner role", "当前账号只能授予大屏访问权限"],
	[400, "invalid department code: X;Y", "所选部门的编码无效"],
	[403, "forbidden", "当前账号无权执行这项授权操作"],
	[500, "internal_error", "请刷新权限列表确认结果后再试"],
] as const)("explains shared error %s %s at both entry points", async (status, error, expected) => {
	vi.stubGlobal("fetch", vi.fn().mockImplementation(() => Promise.resolve(Response.json({ error }, { status }))));
	for (const grant of [addGrant, batchGrant]) {
		await expect(grant()).rejects.toMatchObject({ status, message: expect.stringContaining(expected) });
	}
});

it.each([
	[403, "Forbidden", "当前账号无权执行这项授权操作"],
	[404, "", "找不到这张大屏"],
] as const)("explains a response without JSON (%s)", async (status, body, expected) => {
	vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(body, { status })));
	await expect(addGrant()).rejects.toMatchObject({ status, bodyText: body, message: expect.stringContaining(expected) });
});

it("explains an authorization request that still requires login after session refresh", async () => {
	vi.mocked(refreshPortalSessionIfPossible).mockResolvedValueOnce({ authenticated: true });
	vi.stubGlobal("fetch", vi.fn().mockImplementation(() => Promise.resolve(new Response("Unauthenticated", { status: 401 }))));
	await expect(batchGrant()).rejects.toMatchObject({ status: 401, message: "请重新登录后再授权。" });
});

it("returns the successful batch result", async () => {
	const result = { appliedCount: 1, skippedCount: 0, screenCount: 1, results: [] };
	vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json(result)));
	await expect(batchGrant()).resolves.toEqual(result);
});
