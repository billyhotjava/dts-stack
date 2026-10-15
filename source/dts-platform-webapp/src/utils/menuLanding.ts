import type { MenuTree } from "#/entity";
import {
	firstAccessibleMenuPath,
	hasMenuComponent,
	isContainerMenu,
	isMenuDeleted,
	isMenuDisabled,
	isMenuHidden,
	parseMenuMetadata,
	resolveMenuPath,
} from "@/utils/menuTree";

/** Routes that open the workbench, the default landing page; it still needs a menu grant to open. */
export const WORKBENCH_LANDING_PATHS = ["/workbench", "/dashboard/workbench"] as const;

const normalizePath = (path: string) => (path.split(/[?#]/, 1)[0] || "/").replace(/(.)\/+$/, "$1");

export const isWorkbenchLandingPath = (path: string): boolean =>
	(WORKBENCH_LANDING_PATHS as readonly string[]).includes(normalizePath(path));

export function hasAccessiblePage(menus: MenuTree[], target: string, parentPath?: string): boolean {
	return menus.some((menu) => {
		const meta = parseMenuMetadata(menu.metadata);
		if (isMenuDeleted(menu) || isMenuDisabled(menu, meta) || isMenuHidden(menu, meta)) return false;
		const path = resolveMenuPath(menu, meta, parentPath);
		if (path === target && (hasMenuComponent(menu) || !isContainerMenu(menu))) return true;
		return hasAccessiblePage(menu.children || [], target, path);
	});
}

/** Landing page computed from the granted menus only; null means the account has no page at all. */
export function permittedLandingPath(menus: MenuTree[], preferred: string): string | null {
	if (hasAccessiblePage(menus, preferred)) return preferred;
	return firstAccessibleMenuPath(menus);
}

/**
 * Home target for error pages: a granted landing page, never the page that is currently denied.
 * Without loaded menus it falls back to the default route, whose layout guard resolves a granted
 * page or the no-access guidance page.
 */
export function resolveErrorHomePath(menus: MenuTree[] | null, defaultRoute: string, currentPath: string): string {
	const landing = menus ? permittedLandingPath(menus, defaultRoute) : null;
	const candidates = [landing, defaultRoute, WORKBENCH_LANDING_PATHS[0]];
	const current = normalizePath(currentPath);
	return candidates.find((path): path is string => Boolean(path) && normalizePath(path as string) !== current) ?? "/";
}
