import { describe, expect, it } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { collectMenuPaths, isPathInMenuTree, resolveRedirectedRoute } from "./menuRouteAccess";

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

describe("pages opened from a granted menu", () => {
	it("redirects only moved tab links and preserves the remaining URL", () => {
		expect(resolveRedirectedRoute("/catalog/metadata-management?view=unstructured#files")).toBe(
			"/catalog/unstructured-assets#files",
		);
		expect(resolveRedirectedRoute("/security/data-security/?tab=backup&datasetId=42")).toBe(
			"/ops/backup-recovery?datasetId=42",
		);
		expect(resolveRedirectedRoute("/governance/standards/elements?tab=documents&status=PENDING")).toBe(
			"/data-modeling/standards/documents?status=PENDING",
		);
		expect(resolveRedirectedRoute("/data-modeling/standards/fields?tab=documents#pending")).toBe(
			"/data-modeling/standards/documents#pending",
		);
		expect(resolveRedirectedRoute("/governance/standards/elements?tab=fields")).toBe(
			"/governance/standards/elements?tab=fields",
		);
		expect(resolveRedirectedRoute("/catalog/metadata-management?view=metamodel")).toBe(
			"/catalog/metadata-management?view=metamodel",
		);
		expect(resolveRedirectedRoute("/security/data-security")).toBe("/security/classification");
		expect(resolveRedirectedRoute("/security/data-security?tab=datasetSecurity&datasetId=ds-1")).toBe(
			"/security/classification?tab=datasetSecurity&datasetId=ds-1",
		);
		expect(resolveRedirectedRoute("/security/data-security?tab=sensitive")).toBe("/security/sensitive-detection");
		expect(resolveRedirectedRoute("/security/data-security?tab=masking")).toBe("/security/masking");
		expect(resolveRedirectedRoute("/security/data-security?tab=actionMatrix&datasetId=ds-2")).toBe(
			"/security/permission-matrix?datasetId=ds-2",
		);
		expect(resolveRedirectedRoute("/security/data-security?tab=baseline")).toBe("/security/baseline");
	});
	it("authorizes a legacy model route as the modeling workbench it redirects to", () => {
		expect(resolveRedirectedRoute("/modeling/models/m-1")).toBe("/data-modeling/dimensions/workbench?modelSpecId=m-1");
		expect(isPathInMenuTree(new Set(["/data-modeling/dimensions/workbench"]), "/modeling/models/m-1")).toBe(true);
		expect(isPathInMenuTree(new Set(["/catalog/assets"]), "/modeling/models/m-1")).toBe(false);
		// Rendered by the dynamic resolver (governance center), not a redirect: no borrowed grant.
		expect(isPathInMenuTree(new Set(["/data-architecture?view=subjects"]), "/governance/subjects")).toBe(false);
	});
	it("hosts asset detail pages under the catalog menus that open them", () => {
		expect(isPathInMenuTree(new Set(["/catalog/search"]), "/catalog/datasets/d-1?tab=governance")).toBe(true);
		expect(isPathInMenuTree(new Set(["/bi/data"]), "/bi/virtual-datasets/7")).toBe(true);
		expect(isPathInMenuTree(new Set(["/ops/overview"]), "/ops/events")).toBe(true);
		expect(isPathInMenuTree(new Set(["/bi/screens"]), "/catalog/datasets/d-1")).toBe(false);
		expect(isPathInMenuTree(new Set(["/catalog/assets"]), "/governance/indicators/dictionary")).toBe(false);
	});
	it("hosts the report factory under the BI and screen menus that link to it", () => {
		expect(isPathInMenuTree(new Set(["/bi/screens"]), "/bi/report-factory")).toBe(true);
		expect(isPathInMenuTree(new Set(["/bi/dashboards"]), "/bi/report-factory")).toBe(true);
		expect(isPathInMenuTree(new Set(["/bi/report-factory"]), "/bi/report-factory")).toBe(true);
		expect(isPathInMenuTree(new Set(["/catalog/assets"]), "/bi/report-factory")).toBe(false);
		expect(isPathInMenuTree(new Set(), "/bi/report-factory")).toBe(false);
	});
	it("hosts quality deep routes and permission audit under split submenus", () => {
		expect(isPathInMenuTree(new Set(["/governance/rules/catalog"]), "/governance/rules/templates")).toBe(true);
		expect(isPathInMenuTree(new Set(["/governance/rules/catalog"]), "/governance/rules/config/tables/ds-1")).toBe(true);
		expect(isPathInMenuTree(new Set(["/governance/rules/monitors"]), "/governance/rules/noise")).toBe(true);
		expect(isPathInMenuTree(new Set(["/governance/rules/issues"]), "/governance/rules/runs/run-9")).toBe(true);
		expect(isPathInMenuTree(new Set(["/security/masking"]), "/governance/permission-audit")).toBe(true);
		expect(isPathInMenuTree(new Set(["/security/baseline"]), "/governance/permission-audit")).toBe(true);
		expect(isPathInMenuTree(new Set(["/catalog/assets"]), "/governance/rules/templates")).toBe(false);
	});
	it("keeps hub hosts exact so they never grant sibling pages", () => {
		expect(isPathInMenuTree(new Set(["/bi/dashboards"]), "/bi")).toBe(true);
		expect(isPathInMenuTree(new Set(["/bi/dashboards"]), "/bi/screens")).toBe(false);
		expect(isPathInMenuTree(new Set(["/ops/overview"]), "/explore/etl")).toBe(true);
		expect(isPathInMenuTree(new Set(["/ops/overview"]), "/explore/etl/scripts")).toBe(false);
	});
});
