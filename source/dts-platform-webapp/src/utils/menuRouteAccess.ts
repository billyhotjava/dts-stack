import type { MenuTree } from "#/entity";
import {
	hasMenuComponent,
	isContainerMenu,
	isExternalPath,
	isMenuDeleted,
	isMenuDisabled,
	isMenuHidden,
	parseMenuMetadata,
	resolveMenuPath,
} from "@/utils/menuTree";

/** Resolve granted page paths; directory nodes do not grant their sibling pages. */
export const collectMenuPaths = (menus: MenuTree[]): Set<string> => {
	const paths = new Set<string>();
	const stack: Array<{ node: MenuTree; parentPath?: string }> = Array.isArray(menus)
		? menus.map((node) => ({ node }))
		: [];
	while (stack.length) {
		const { node, parentPath } = stack.pop()!;
		const meta = parseMenuMetadata(node.metadata);
		if (isMenuDeleted(node) || isMenuHidden(node, meta) || isMenuDisabled(node, meta)) continue;
		const path = resolveMenuPath(node, meta, parentPath);
		if (
			path &&
			!isExternalPath(path) &&
			(hasMenuComponent(node) || (!isContainerMenu(node) && !node.children?.length))
		) {
			paths.add(path);
		}
		for (const child of node.children || []) stack.push({ node: child, parentPath: path || parentPath });
	}
	return paths;
};

const normalizeRoutePath = (value: string): string => {
	const path = value.split(/[?#]/, 1)[0] || "/";
	const normalized = path.length > 1 && path.endsWith("/") ? path.slice(0, -1) : path;
	return normalized === "/dashboard/workbench" ? "/workbench" : normalized;
};

// These two exact routes open the same field-standard page through a compatibility redirect.
const EQUIVALENT_MENU_ROUTES: Record<string, string> = {
	"/data-modeling/standards/fields": "/governance/standards/elements",
	"/governance/standards/elements": "/data-modeling/standards/fields",
};

/** Reuse an existing equivalent grant, including its role restrictions; never create a grant. */
export const resolveMenuAuthorizationPath = (menuPaths: Set<string>, pathname: string): string => {
	const normalized = normalizeRoutePath(pathname);
	for (const menuPath of menuPaths) {
		if (normalizeRoutePath(menuPath) === normalized) return pathname;
	}
	const equivalent = EQUIVALENT_MENU_ROUTES[normalized];
	if (equivalent) {
		for (const menuPath of menuPaths) {
			if (normalizeRoutePath(menuPath) === equivalent) return menuPath;
		}
	}
	return pathname;
};

// Redirect shell and personal help/profile pages have no independent business menu.
const INTERNAL_CORE_PATHS = new Set(["/", "/dashboard", "/settings/profile", "/help"]);
const INTERNAL_ROUTE_HOSTS: Record<string, string[]> = {
	"/data-architecture": ["/data-modeling/planning/spaces"],
	"/bi/card": ["/bi/questions"],
	"/bi/metrics": ["/data-modeling/metrics/atomic"],
};

/** Business pages require a granted menu; a homepage grant never includes the todo page. */
export const isPathInMenuTree = (menuPaths: Set<string>, pathname: string): boolean => {
	const normalized = normalizeRoutePath(resolveMenuAuthorizationPath(menuPaths, pathname));
	if (INTERNAL_CORE_PATHS.has(normalized)) return true;
	const reachablePaths = new Set(Array.from(menuPaths, normalizeRoutePath));
	if (reachablePaths.has(normalized)) return true;
	for (const [internalPath, hosts] of Object.entries(INTERNAL_ROUTE_HOSTS)) {
		if (
			(normalized === internalPath || normalized.startsWith(`${internalPath}/`)) &&
			hosts.some((host) => reachablePaths.has(host))
		)
			return true;
	}
	for (const menuPath of reachablePaths) {
		if (menuPath !== "/" && menuPath !== "/workbench" && normalized.startsWith(`${menuPath}/`)) return true;
	}
	return false;
};
