import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

describe("管理端登录落点", () => {
	it("令牌写入后先进入管理入口，由已验证的角色决定首页", () => {
		const loginPage = readFileSync(new URL("./index.tsx", import.meta.url), "utf8");

		expect(loginPage).toMatch(/if \(token\.accessToken\) \{\s*return <Navigate to="\/admin" replace \/>;/);
	});

	it("证书登录完成后按角色选择首页", () => {
		const loginForm = readFileSync(new URL("./login-form.tsx", import.meta.url), "utf8");

		expect(loginForm).toContain("navigate(resolveHomePathForRoles(rolesLower), { replace: true });");
	});
});
