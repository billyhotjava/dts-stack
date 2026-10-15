// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const state = vi.hoisted(() => ({
	user: {} as Record<string, unknown>,
	signOut: vi.fn(async () => undefined),
}));
vi.mock("@/store/userStore", () => ({
	useUserInfo: () => state.user,
	useSignOut: () => state.signOut,
}));

import NoMenuAccessPage, { describeAccount, describeDepartment } from "./NoMenuAccessPage";

let container: HTMLDivElement;
let root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	state.user = { username: "test2", fullName: "测试二", deptName: "项目部", deptCode: "D-PROJ" };
	state.signOut.mockClear();
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

const render = async () => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={["/workbench"]}>
				<Routes>
					<Route path="/workbench" element={<NoMenuAccessPage />} />
					<Route path="/auth/login" element={<div>login-page</div>} />
				</Routes>
			</MemoryRouter>,
		),
	);
};

it("explains that roles must be assigned and shows the current account and department", async () => {
	await render();
	const text = container.textContent ?? "";
	expect(text).toContain("当前账号尚未分配平台角色或权限");
	expect(text).toContain("请联系系统管理员为您分配角色");
	expect(container.querySelector('[data-testid="no-menu-access-account"]')?.textContent).toBe("测试二（test2）");
	expect(container.querySelector('[data-testid="no-menu-access-department"]')?.textContent).toBe("项目部");
	expect(text).not.toContain("403");
	expect(text).not.toContain("Go to Home");
});

it("signs out and returns to the login page", async () => {
	await render();
	const logout = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "退出登录");
	expect(logout).toBeTruthy();
	await act(async () => logout?.click());
	expect(state.signOut).toHaveBeenCalledOnce();
	expect(container.textContent).toContain("login-page");
});

it("falls back to the username and department code when names are missing", () => {
	expect(describeAccount({ username: "test2" })).toBe("test2");
	expect(describeAccount({ username: "test2", firstName: "二", lastName: "测试" })).toBe("测试二（test2）");
	expect(describeAccount({})).toBe("未知账号");
	expect(describeDepartment({ deptCode: "D-PROJ" })).toBe("D-PROJ");
	expect(describeDepartment({ department: "项目部", deptCode: "D-PROJ" })).toBe("项目部");
	expect(describeDepartment({})).toBe("未设置");
});
