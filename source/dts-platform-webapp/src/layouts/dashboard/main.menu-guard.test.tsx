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
vi.mock("@/pages/sys/error/NoMenuAccessPage", () => ({ default: () => <div>no-menu-guide</div> }));
vi.mock("@/global-config", () => ({ GLOBAL_CONFIG: { defaultRoute: "/workbench" } }));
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
const render = async (entry = "/security/dataset-access-approval") => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[entry]}>
				<Routes>
					<Route element={<Main />}>
						<Route path="security/dataset-access-approval" element={<Child />} />
						<Route path="security/data-security" element={<div>classification-page</div>} />
						<Route path="security/classification" element={<Child />} />
						<Route path="security/sensitive-detection" element={<Child />} />
						<Route path="security/masking" element={<Child />} />
						<Route path="security/permission-matrix" element={<Child />} />
						<Route path="security/baseline" element={<Child />} />
						<Route path="catalog/metadata-management" element={<div>metadata-page</div>} />
						<Route path="ops/backup-recovery" element={<Child />} />
						<Route path="catalog/unstructured-assets" element={<Child />} />
						<Route path="data-modeling/standards/documents" element={<Child />} />
						<Route path="data-modeling/standards/fields" element={<div>fields-page</div>} />
						<Route path="governance/standards/elements" element={<div>elements-page</div>} />
						<Route path="workbench" element={<Child />} />
						<Route path="dashboard/workbench" element={<Child />} />
						<Route path="bi/screens" element={<div>granted-screens</div>} />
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
it("does not mount a directly entered ungranted page", async () => {
	useMenuStore.getState().setMenus([menu("/workbench")]);
	await render();
	expect(container.textContent).toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it.each([
	["/security/data-security?tab=backup", "/ops/backup-recovery"],
	["/security/data-security?tab=masking", "/security/masking"],
	["/security/data-security?tab=sensitive", "/security/sensitive-detection"],
	["/security/data-security?tab=actionMatrix", "/security/permission-matrix"],
	["/security/data-security?tab=baseline", "/security/baseline"],
	["/security/data-security", "/security/classification"],
	["/catalog/metadata-management?view=unstructured", "/catalog/unstructured-assets"],
	["/governance/standards/elements?tab=documents", "/data-modeling/standards/documents"],
	["/data-modeling/standards/fields?tab=documents", "/data-modeling/standards/documents"],
])("opens the moved page from %s when its new menu is granted", async (entry, target) => {
	useMenuStore.getState().setMenus([menu(target)]);
	await render(entry);
	expect(container.textContent).toContain("protected-page");
	expect(read).toHaveBeenCalledTimes(1);
});
it.each([
	["/security/data-security?tab=backup", "/security/data-security"],
	["/catalog/metadata-management?view=unstructured", "/catalog/metadata-management"],
	["/governance/standards/elements?tab=documents", "/data-modeling/standards/fields"],
	["/data-modeling/standards/fields?tab=documents", "/data-modeling/standards/fields"],
])("denies the moved page from %s when only the old menu is granted", async (entry, oldMenu) => {
	useMenuStore.getState().setMenus([menu(oldMenu)]);
	await render(entry);
	expect(container.textContent).toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it.each(["/workbench", "/dashboard/workbench", "/security/dataset-access-approval"])(
	"guides an account without any granted menu instead of a 403 loop: %s",
	async (entry) => {
		useMenuStore.getState().setMenus([]);
		await render(entry);
		expect(container.textContent).toContain("no-menu-guide");
		expect(container.textContent).not.toContain("menu-denied");
		expect(read).not.toHaveBeenCalled();
	},
);
it("sends an account without the workbench grant to its first granted page", async () => {
	useMenuStore.getState().setMenus([menu("/bi/screens")]);
	await render("/workbench");
	expect(container.textContent).toContain("granted-screens");
	expect(container.textContent).not.toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it("keeps the workbench for an account that was granted it", async () => {
	useMenuStore.getState().setMenus([menu("/workbench")]);
	await render("/workbench");
	expect(container.textContent).toContain("protected-page");
	expect(read).toHaveBeenCalledTimes(1);
});
it("mounts granted content and removes it after menu revocation", async () => {
	useMenuStore.getState().setMenus([menu("/security/dataset-access-approval")]);
	await render();
	expect(container.textContent).toContain("protected-page");
	expect(read).toHaveBeenCalledTimes(1);
	await act(async () => useMenuStore.getState().setMenus([menu("/bi/screens")]));
	expect(container.textContent).toContain("menu-denied");
	expect(container.textContent).not.toContain("protected-page");
});
