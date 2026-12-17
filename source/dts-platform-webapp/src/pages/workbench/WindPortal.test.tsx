// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import type { MenuTree } from "#/entity";
import type { NavItemDataProps } from "@/components/nav/types";
import { isNavBranchActive, isNavItemActive } from "@/components/nav/utils/is-active";
import { useFilteredNavData } from "@/layouts/dashboard/nav/nav-data";
import { useMenuStore } from "@/store/menuStore";
import { type Center, WindCenterPage, WindHome } from "./WindPortal";
import { windLayout, windPath } from "./windNavigation";

vi.mock("@/store/userStore", () => ({ useUserRoles: () => [], useUserPermissions: () => [] }));
vi.mock("@/components/icon", () => ({ Icon: () => null }));

type Seed = { key: string; path: string; externalLink?: string; children?: Seed[] };
const data = JSON.parse(readFileSync("../dts-admin/src/main/resources/config/data/portal-menu-seed.json", "utf8"));
let nextId = 0;
const fixture = (node: Seed): MenuTree => {
	const { children, ...meta } = node;
	return {
		id: String(++nextId),
		name: node.key,
		type: children ? 1 : 2,
		path: node.externalLink ?? `/${node.path}`,
		metadata: JSON.stringify({ ...meta, windLayout: node.externalLink === "/workbench" ? data.windLayout : undefined }),
		children: children?.map(fixture) ?? [],
	} as MenuTree;
};
const menus: MenuTree[] = data.portalNavSections.map(fixture);
const centers = windLayout(menus).filter((item): item is Center => "views" in item);
const div = document.createElement("div");
beforeAll(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
});
afterEach(() => useMenuStore.getState().clearMenus());

it("keeps granted business routes, works with missing grants and preserves a local section", () => {
	const root = createRoot(div);
	let nav: NavItemDataProps[] = [];
	function Probe() {
		nav = useFilteredNavData().flatMap((g) => g.items);
		return null;
	}
	const leaves = (items: NavItemDataProps[]): string[] =>
		items.flatMap((item) => (item.children ? leaves(item.children) : [item.path]));
	const custom = fixture({ key: "site", path: "site" });
	useMenuStore.getState().setMenus([...menus, custom]);
	act(() => root.render(<Probe />));
	expect(nav.map((n) => n.title)).toEqual([
		"sys.nav.portal.workbench",
		"全工况设计中心",
		"全尺寸试验中心",
		"现场运行中心",
		"模型开发与训练",
		"数据分析与服务",
		"数据管理",
		"开发与运维",
		"site",
	]);
	const original = (items: MenuTree[]): string[] =>
		items.flatMap((n) => (n.children?.length ? original(n.children) : [n.path ?? ""]));
	expect(
		leaves(nav)
			.filter((p) => !p.startsWith("/workbench?"))
			.sort(),
	).toEqual(original([...menus, custom]).sort());
	expect(
		nav.filter((n) => isNavBranchActive(n, "/workbench", "?view=cases&center=design")).map((n) => n.title),
	).toEqual(["全工况设计中心"]);
	expect(nav.filter((n) => isNavBranchActive(n, "/foundation/data-sources/files", "")).map((n) => n.title)).toEqual([
		"数据管理",
	]);
	act(() => useMenuStore.getState().setMenus([menus[0], custom]));
	expect(leaves(nav)).not.toContain("/foundation/data-sources/files");
	act(() => useMenuStore.getState().setMenus([custom]));
	expect(leaves(nav)).toEqual(["/site"]);
	act(() => root.unmount());
});
it("renders 27 professional views and limits shortcuts to existing grants", () => {
	useMenuStore.getState().setMenus([menus[0]]);
	const root = createRoot(div);
	act(() =>
		root.render(
			<MemoryRouter>
				<WindHome centers={centers} />
			</MemoryRouter>,
		),
	);
	expect(div.querySelectorAll("article")).toHaveLength(3);
	let total = 0;
	for (const center of centers) {
		for (const [view, title] of Object.entries(center.views)) {
			act(() =>
				root.render(
					<MemoryRouter>
						<WindCenterPage center={center} view={view} />
					</MemoryRouter>,
				),
			);
			expect(div.textContent).toContain("示例数据");
			expect(div.querySelector('[aria-current="page"]')?.textContent).toBe(title);
			expect(div.querySelector('a[href^="/foundation"]')).toBeNull();
			expect(
				isNavItemActive("/workbench", windPath(center.key, view), false, `?center=${center.key}&view=${view}`),
			).toBe(true);
			total++;
		}
	}
	expect(total).toBe(27);
	act(() =>
		root.render(
			<MemoryRouter>
				<WindCenterPage center={centers[0]} view="intake" />
			</MemoryRouter>,
		),
	);
	expect(div.textContent).toContain("189 列");
	act(() => useMenuStore.getState().setMenus(menus));
	expect(div.querySelector('a[href*="format=res"]')).not.toBeNull();
	const source = Array.from(div.querySelectorAll("button")).find((button) => button.textContent?.includes("WeMoLab"));
	act(() => source?.click());
	expect(div.textContent).toContain("RotorDiameter");
	act(() => useMenuStore.getState().setMenus([menus[0]]));
	expect(div.querySelector('a[href*="format=res"]')).toBeNull();
	act(() => root.unmount());
});
