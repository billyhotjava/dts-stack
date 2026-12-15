// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter, useLocation } from "react-router";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useFilteredNavData } from "@/layouts/dashboard/nav/nav-data";
import { useMenuStore } from "@/store/menuStore";
import WindWorkspace from "./WindWorkspace";

vi.mock("@/store/userStore", () => ({ useUserRoles: () => [], useUserPermissions: () => [] }));
vi.mock("@/components/icon", () => ({ Icon: () => null }));

const menu = (path: string, title = path) =>
	({
		id: path,
		name: path,
		path,
		type: PermissionType.MENU,
		metadata: JSON.stringify({ title, titleKey: "sys.nav.portal.workbenchOverview" }),
		children: [],
	}) as MenuTree;

beforeAll(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
});
afterEach(() => useMenuStore.getState().clearMenus());

it("shows only granted operations, follows the existing route and removes revoked shortcuts", () => {
	const container = document.createElement("div");
	const root = createRoot(container);
	const Location = () => <output>{useLocation().pathname}</output>;
	const files = "/foundation/data-sources/files";
	useMenuStore.getState().setMenus([menu("/workbench"), menu(files)]);
	act(() =>
		root.render(
			<MemoryRouter>
				<WindWorkspace />
				<Location />
			</MemoryRouter>,
		),
	);
	expect(container.querySelectorAll("article")).toHaveLength(1);
	expect(container.textContent).toContain("全工况设计");
	expect(container.querySelectorAll("a")).toHaveLength(1);
	act(() => container.querySelector("a")?.click());
	expect(container.querySelector("output")?.textContent).toBe(files);
	act(() => useMenuStore.getState().setMenus([menu("/workbench")]));
	expect(container.querySelectorAll("article")).toHaveLength(0);
	act(() => root.unmount());
});

it("localizes the original built-in title but keeps an administrator's custom title", () => {
	const container = document.createElement("div");
	const root = createRoot(container);
	function Title() {
		return <span>{useFilteredNavData()[0]?.items[0]?.title}</span>;
	}
	useMenuStore.getState().setMenus([menu("/workbench", "我的概览")]);
	act(() => root.render(<Title />));
	expect(container.textContent).toBe("sys.nav.portal.workbenchOverview");
	act(() => useMenuStore.getState().setMenus([menu("/workbench", "项目首页")]));
	expect(container.textContent).toBe("项目首页");
	act(() => root.unmount());
});
