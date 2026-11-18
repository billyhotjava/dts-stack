// @vitest-environment jsdom
import { act, useEffect } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Navigate, Route, Routes } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { buildStandardPackageImportRoute } from "@/pages/governance/standardOwnerNavigation";
import { useMenuStore } from "@/store/menuStore";
import { collectMenuPaths, isPathInMenuTree } from "@/utils/menuRouteAccess";

const actor = vi.hoisted(() => ({ roles: ["ROLE_DEPT_DATA_OWNER"] }));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => actor, useUserToken: () => ({ authenticated: true }) }));
vi.mock("@/components/loading", () => ({ LineLoading: () => <div>loading-menus</div> }));
vi.mock("@/pages/sys/error/Page403", () => ({ default: () => <div>menu-denied</div> }));
vi.mock("@/pages/sys/error/NoMenuAccessPage", () => ({ default: () => <div>no-menu-guide</div> }));
vi.mock("react-router", async (original) => ({
	...(await original<typeof import("react-router")>()),
	ScrollRestoration: () => null,
}));

import Main from "./main";

const legacy = "/data-modeling/standards/fields";
const canonical = "/governance/standards/elements";
const read = vi.fn();
const FieldStandards = () => {
	useEffect(() => {
		read();
	}, []);
	return <div>field-standards</div>;
};
const menu = (path: string, extra = {}) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [], ...extra }) as unknown as MenuTree;
let container: HTMLDivElement;
let root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	actor.roles = ["ROLE_DEPT_DATA_OWNER"];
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
const render = async (path: string) => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[path]}>
				<Routes>
					<Route element={<Main />}>
						<Route path={legacy} element={<Navigate replace to={canonical} />} />
						<Route path={canonical} element={<FieldStandards />} />
						<Route path="/foundation/standard-package" element={<div>import-wizard</div>} />
					</Route>
				</Routes>
			</MemoryRouter>,
		),
	);
};
it.each([legacy, canonical])("opens %s with only the granted field-standard menu", async (path) => {
	useMenuStore.getState().setMenus([menu(legacy, { auth: ["ROLE_DEPT_DATA_OWNER"] })]);
	await render(path);
	expect(container.textContent).toContain("field-standards");
	expect(read).toHaveBeenCalledOnce();
});
it("inherits role restrictions when entering the canonical page directly", async () => {
	actor.roles = ["ROLE_EMPLOYEE"];
	useMenuStore.getState().setMenus([menu(legacy, { metadata: { auth: ["ROLE_DEPT_DATA_OWNER"] } })]);
	await render(canonical);
	expect(container.textContent).toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it("inherits parent restrictions from the original menu branch", async () => {
	actor.roles = ["ROLE_EMPLOYEE"];
	useMenuStore.getState().setMenus([
		menu("/data-modeling/standards", {
			type: PermissionType.CATALOGUE,
			auth: ["ROLE_DEPT_DATA_OWNER"],
			children: [menu(legacy)],
		}),
	]);
	await render(canonical);
	expect(container.textContent).toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it.each([
	{ menus: [], denial: "no-menu-guide" },
	{ menus: [menu("/workbench")], denial: "menu-denied" },
	{ menus: [menu(legacy, { hidden: true })], denial: "no-menu-guide" },
	{ menus: [menu(legacy, { disabled: true })], denial: "no-menu-guide" },
])("does not mount standards without an available matching grant: %j", async ({ menus, denial }) => {
	useMenuStore.getState().setMenus(menus);
	await render(canonical);
	expect(container.textContent).toContain(denial);
	expect(read).not.toHaveBeenCalled();
});
it("uses the actual menu metadata target and keeps sibling governance pages denied", async () => {
	const paths = collectMenuPaths([menu("/modeling/standards/fields", { metadata: { externalLink: legacy } })]);
	expect(isPathInMenuTree(paths, canonical)).toBe(true);
	for (const path of [
		"/governance/standards/reference",
		"/governance/standards/elements-extra",
		"/governance/rules/catalog",
	])
		expect(isPathInMenuTree(paths, path)).toBe(false);
});
it("preserves explicit canonical-page restrictions when both menus are granted", async () => {
	useMenuStore.getState().setMenus([menu(legacy), menu(canonical, { auth: ["ROLE_INST_LEADER"] })]);
	await render(canonical);
	expect(container.textContent).toContain("menu-denied");
	expect(read).not.toHaveBeenCalled();
});
it("removes canonical content after the field-standard menu is revoked", async () => {
	useMenuStore.getState().setMenus([menu(legacy)]);
	await render(canonical);
	expect(container.textContent).toContain("field-standards");
	await act(async () => useMenuStore.getState().setMenus([]));
	expect(container.textContent).toContain("no-menu-guide");
	expect(container.textContent).not.toContain("field-standards");
});

const importRoute = buildStandardPackageImportRoute(new URLSearchParams(), "elements");
it.each([legacy, canonical])("opens the import wizard from the granted field-standard menu %s", async (path) => {
	useMenuStore.getState().setMenus([menu(path, { auth: ["ROLE_DEPT_DATA_OWNER"] })]);
	await render(importRoute);
	expect(container.textContent).toContain("import-wizard");
});
it.each([
	[importRoute, [menu(legacy, { auth: ["ROLE_INST_LEADER"] })]],
	[importRoute, [menu(legacy), menu("/foundation/standard-package", { auth: ["ROLE_INST_LEADER"] })]],
	[importRoute, [menu("/workbench")]],
	["/foundation/standard-package?from=glossary", [menu(legacy)]],
	["/foundation/standard-package", [menu(legacy)]],
] as const)("checks the import target and its source grant for %s", async (path, menus) => {
	useMenuStore.getState().setMenus([...menus]);
	await render(path);
	expect(container.textContent).toContain("menu-denied");
});
