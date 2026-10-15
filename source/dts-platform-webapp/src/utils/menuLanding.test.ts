import { expect, it } from "vitest";
import type { MenuTree } from "#/entity";
import { PermissionType } from "#/enum";
import { isWorkbenchLandingPath, permittedLandingPath, resolveErrorHomePath } from "./menuLanding";

const menu = (path: string): MenuTree => ({ id: path, name: path, path, type: PermissionType.MENU }) as MenuTree;

it("recognises the workbench landing routes only", () => {
	expect(isWorkbenchLandingPath("/workbench")).toBe(true);
	expect(isWorkbenchLandingPath("/dashboard/workbench/")).toBe(true);
	expect(isWorkbenchLandingPath("/workbench?tab=todo")).toBe(true);
	expect(isWorkbenchLandingPath("/workbench/todo")).toBe(false);
	expect(isWorkbenchLandingPath("/")).toBe(false);
});

it("computes the landing page from granted menus only", () => {
	expect(permittedLandingPath([menu("/bi/screens")], "/workbench")).toBe("/bi/screens");
	expect(permittedLandingPath([], "/workbench")).toBeNull();
});

it("never points the error-page home button at the page that is denied", () => {
	// Granted landing page differs from the denied page.
	expect(resolveErrorHomePath([menu("/bi/screens")], "/workbench", "/catalog/assets")).toBe("/bi/screens");
	// The old loop: no grant, default route /workbench, denied page /workbench.
	expect(resolveErrorHomePath([], "/workbench", "/workbench")).not.toBe("/workbench");
	expect(resolveErrorHomePath([], "/workbench", "/workbench/")).not.toBe("/workbench");
	// Without a landing page the default route is used; its layout guard shows the guidance page.
	expect(resolveErrorHomePath([], "/workbench", "/catalog/assets")).toBe("/workbench");
	expect(resolveErrorHomePath(null, "/bi/screens", "/bi/screens")).toBe("/workbench");
	for (const current of ["/workbench", "/bi/screens", "/catalog/assets", "/"]) {
		for (const menus of [null, [], [menu("/bi/screens")], [menu("/workbench")]]) {
			expect(resolveErrorHomePath(menus, "/workbench", current)).not.toBe(current);
		}
	}
});
