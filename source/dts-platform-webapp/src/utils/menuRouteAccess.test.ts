import { describe, expect, it } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { collectMenuPaths, isPathInMenuTree } from "./menuRouteAccess";

const menu = (path: string, extra = {}) =>
	({ id: path, name: path, path, type: PermissionType.MENU, children: [], ...extra }) as unknown as MenuTree;
describe("granted menu route collection", () => {
	it("does not turn a directory node into a grant for unrelated siblings", () => {
		const paths = collectMenuPaths([
			menu("/governance", { type: PermissionType.GROUP, children: [menu("/governance/reports")] }),
		]);
		expect([...paths]).toEqual(["/governance/reports"]);
		expect(isPathInMenuTree(paths, "/governance/rules/catalog")).toBe(false);
	});
	it.each([{ hidden: true }, { disabled: true }, { deleted: true }, { metadata: { visible: false } }])(
		"excludes unavailable branches and their descendants: %j",
		(flags) => {
			expect(
				collectMenuPaths([
					menu("/governance", { type: PermissionType.GROUP, children: [menu("/governance/reports")], ...flags }),
				]).size,
			).toBe(0);
		},
	);
	it("resolves relative child paths against their directory", () => {
		const paths = collectMenuPaths([menu("/governance", { type: PermissionType.GROUP, children: [menu("reports")] })]);
		expect([...paths]).toEqual(["/governance/reports"]);
	});
	it("excludes external links from local page grants", () => {
		expect(collectMenuPaths([menu("https://example.org/report")]).size).toBe(0);
	});
	it("allows an explicitly navigable container without treating missing menus as access", () => {
		expect(
			collectMenuPaths([menu("/governance/overview", { type: PermissionType.GROUP, component: "overview" })]).has(
				"/governance/overview",
			),
		).toBe(true);
		expect(isPathInMenuTree(new Set(), "/workbench/todo")).toBe(false);
	});
	it("keeps workbench aliases exact and does not inherit todo access", () => {
		expect(isPathInMenuTree(new Set(["/dashboard/workbench"]), "/workbench")).toBe(true);
		expect(isPathInMenuTree(new Set(["/workbench"]), "/dashboard/workbench")).toBe(true);
		expect(isPathInMenuTree(new Set(["/workbench"]), "/workbench/todo")).toBe(false);
	});
	it("matches path segments, not similarly named sibling pages", () => {
		expect(isPathInMenuTree(new Set(["/catalog/assets"]), "/catalog/assets-extra")).toBe(false);
		expect(isPathInMenuTree(new Set(["/catalog/assets/"]), "/catalog/assets/asset-1")).toBe(true);
	});
	it("allows only personal/core redirect routes without business grants", () => {
		for (const route of ["/", "/dashboard", "/settings/profile", "/help"])
			expect(isPathInMenuTree(new Set(), route)).toBe(true);
		expect(isPathInMenuTree(new Set(), "/settings/other")).toBe(false);
	});
});
