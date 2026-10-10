// @vitest-environment jsdom
import { act, type ReactNode, useEffect } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useMenuStore } from "@/store/menuStore";

vi.mock("@/components/auth/auth-guard", () => ({
	AuthGuard: ({ children }: { children: ReactNode }) => <>{children}</>,
}));
vi.mock("@/components/loading", () => ({ LineLoading: () => <div>loading-menus</div> }));
vi.mock("@/pages/sys/error/Page403", () => ({ default: () => <div>menu-denied</div> }));
vi.mock("react-router", async (original) => ({
	...(await original<typeof import("react-router")>()),
	ScrollRestoration: () => null,
}));

import Main from "./main";

let container: HTMLDivElement;
let root: Root;
const read = vi.fn();
const Child = () => {
	useEffect(() => {
		read();
	}, []);
	return <div>protected-page</div>;
};
const menu = (path: string) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [] }) as unknown as MenuTree;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	useMenuStore.getState().clearMenus();
	read.mockClear();
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useMenuStore.getState().clearMenus();
});
const render = async () => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={["/security/dataset-access-approval"]}>
				<Routes>
					<Route element={<Main />}>
						<Route path="security/dataset-access-approval" element={<Child />} />
					</Route>
				</Routes>
			</MemoryRouter>,
		),
	);
};
it("does not mount protected content while menu grants are loading", async () => {
	await render();
	expect(container.textContent).toContain("loading-menus");
	expect(read).not.toHaveBeenCalled();
});
it.each([{ menus: [] }, { menus: [menu("/workbench")] }])(
	"does not mount a directly entered ungranted page: %j",
	async ({ menus }) => {
		useMenuStore.getState().setMenus(menus);
		await render();
		expect(container.textContent).toContain("menu-denied");
		expect(read).not.toHaveBeenCalled();
	},
);
it("mounts granted content and removes it after menu revocation", async () => {
	useMenuStore.getState().setMenus([menu("/security/dataset-access-approval")]);
	await render();
	expect(container.textContent).toContain("protected-page");
	expect(read).toHaveBeenCalledTimes(1);
	await act(async () => useMenuStore.getState().setMenus([]));
	expect(container.textContent).toContain("menu-denied");
	expect(container.textContent).not.toContain("protected-page");
});
