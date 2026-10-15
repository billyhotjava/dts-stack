// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { useMenuStore } from "@/store/menuStore";

vi.mock("@/store/userStore", () => ({ useUserRoles: () => [], useUserPermissions: () => [] }));
vi.mock("@/components/icon", () => ({ Icon: () => null }));

import { useFilteredNavData } from "./index";

beforeAll(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
});
afterEach(() => {
	useMenuStore.getState().clearMenus();
});

const navPaths = () => {
	let paths: string[] = [];
	function Probe() {
		paths = useFilteredNavData().flatMap((group) => group.items.map((item) => item.path));
		return null;
	}
	const root = createRoot(document.createElement("div"));
	act(() => root.render(<Probe />));
	act(() => root.unmount());
	return paths;
};

it("does not offer the ungranted workbench to an account whose loaded menu tree is empty", () => {
	useMenuStore.getState().setMenus([]);
	expect(navPaths()).toEqual([]);
});

it("keeps the minimal fallback only while the menu tree has not loaded", () => {
	expect(navPaths()).toEqual(["/workbench"]);
});

it("lists the granted menus", () => {
	const menu = { id: "s", name: "大屏", path: "/bi/screens", type: PermissionType.MENU } as MenuTree;
	useMenuStore.getState().setMenus([menu]);
	expect(navPaths()).toEqual(["/bi/screens"]);
});
