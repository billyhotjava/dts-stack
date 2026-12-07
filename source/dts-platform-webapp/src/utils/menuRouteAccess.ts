import type { MenuTree } from "#/entity";
import { legacyDataModelingTarget } from "@/pages/data-modeling/LegacyDataModelingRedirect";
import { getStandardPackageSourceMeta } from "@/pages/governance/standardOwnerNavigation";
import { legacySecurityTarget, SECURITY_SUBMENU_PATHS } from "@/pages/security/securityRoutes";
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
export const EQUIVALENT_MENU_ROUTES: Record<string, string> = {
	"/data-modeling/standards/fields": "/governance/standards/elements",
	"/governance/standards/elements": "/data-modeling/standards/fields",
};

/** Reuse an existing equivalent grant, including its role restrictions; never create a grant. */
export const resolveMenuAuthorizationPath = (menuPaths: Set<string>, route: string): string => {
	const pathname = route.split(/[?#]/, 1)[0];
	const normalized = normalizeRoutePath(pathname);
	for (const menuPath of menuPaths) {
		if (normalizeRoutePath(menuPath) === normalized) return menuPath;
	}

	let owner = normalized;
	if (normalized === "/foundation/standard-package") {
		const sources = new URL(route, "http://dts.local").searchParams.getAll("from");
		const source = sources.length === 1 && getStandardPackageSourceMeta(sources[0]);
		if (!source || !source.path) return pathname;
		owner = source.path;
		for (const menuPath of menuPaths) {
			if (normalizeRoutePath(menuPath) === owner) return menuPath;
		}
	}
	const equivalent = EQUIVALENT_MENU_ROUTES[owner];
	if (equivalent) {
		for (const menuPath of menuPaths) {
			if (normalizeRoutePath(menuPath) === equivalent) return menuPath;
		}
	}
	return pathname;
};

// Redirect shell and personal help/profile pages have no independent business menu.
const INTERNAL_CORE_PATHS = new Set(["/", "/dashboard", "/settings/profile", "/help"]);

const CATALOG_MENUS = ["/catalog/assets", "/catalog/search", "/catalog/metadata-management", "/catalog/data-products"];
const BI_MENUS = ["/bi/dashboards", "/bi/questions", "/bi/data", "/bi/portal", "/bi/report-factory"];
export const OPS_MENUS = ["/ops/overview", "/ops/instances", "/ops/alerts", "/ops/backfill"];
const ACCESS_APPROVAL_MENUS = [
	"/security/dataset-access-approval",
	"/security/data-security",
	...SECURITY_SUBMENU_PATHS,
];

/**
 * Detail and sub pages without a menu of their own, keyed by path prefix. They are reachable only
 * through a granted menu page that links to them; the page APIs still enforce their own permissions.
 */
const INTERNAL_ROUTE_HOSTS: Record<string, string[]> = {
	"/data-architecture": ["/data-modeling/planning/spaces"],
	"/data-modeling/planning": ["/data-architecture"],
	"/bi/card": ["/bi/questions"],
	"/bi/metrics": ["/data-modeling/metrics/atomic"],
	"/bi/virtual-datasets": ["/bi/data", "/bi/questions"],
	"/bi/explore": ["/bi/questions"],
	"/bi/collections": ["/bi/dashboards", "/bi/questions"],
	"/bi/report-factory": [...BI_MENUS, "/bi/screens"],
	"/catalog/datasets": CATALOG_MENUS,
	"/catalog/metadata": ["/catalog/metadata-management"],
	// Same host as directOverrideParentPath in dynamic-resolver.tsx.
	"/governance/indicators/dictionary": ["/data-modeling/metrics/atomic"],
	"/governance/permission-audit": ACCESS_APPROVAL_MENUS,
	"/governance/asset-grants": ["/security/dataset-access-approval"],
	"/governance/rules/templates": ["/governance/rules", "/governance/rules/catalog"],
	"/governance/rules/config": ["/governance/rules", "/governance/rules/catalog"],
	"/governance/rules/noise": ["/governance/rules", "/governance/rules/monitors"],
	"/governance/rules/runs": ["/governance/rules", "/governance/rules/runs", "/governance/rules/issues", "/governance/rules/monitors"],
	"/my/asset-grants": [...CATALOG_MENUS, "/security/dataset-access-approval"],
	"/ops/events": OPS_MENUS,
	"/ops/logs": OPS_MENUS,
	"/ops/release-governance": OPS_MENUS,
	"/ops/audit-evidence": OPS_MENUS,
};

/** Hub pages hosted like INTERNAL_ROUTE_HOSTS, but without granting the pages beneath them. */
const INTERNAL_EXACT_ROUTE_HOSTS: Record<string, string[]> = {
	"/bi": BI_MENUS,
	"/explore/etl": ["/explore/etl/scripts", ...OPS_MENUS],
};

const LEGACY_DATA_MODELING_EXACT = new Set([
	"/studio/low-code-development",
	"/studio/projects",
	"/studio/sql-modeling",
]);

const isUnder = (path: string, prefix: string) => path === prefix || path.startsWith(`${prefix}/`);

export const resolveMovedMenuTab = (route: string): string | undefined => {
	const path = normalizeRoutePath(route);
	if (
		path !== "/catalog/metadata-management" &&
		path !== "/security/data-security" &&
		path !== "/governance/standards/elements" &&
		path !== "/data-modeling/standards/fields"
	) {
		return;
	}
	const { searchParams, hash } = new URL(route, "http://dts.local");
	if (path === "/governance/standards/elements" || path === "/data-modeling/standards/fields") {
		if (searchParams.get("tab") !== "documents") return;
		searchParams.delete("tab");
		const search = searchParams.toString();
		return `/data-modeling/standards/documents${search ? `?${search}` : ""}${hash}`;
	}
	if (path === "/security/data-security") {
		const query = searchParams.toString();
		return legacySecurityTarget(query ? `?${query}` : "", hash);
	}
	if (searchParams.get("view") !== "unstructured") return;
	searchParams.delete("view");
	const search = searchParams.toString();
	return `/catalog/unstructured-assets${search ? `?${search}` : ""}${hash}`;
};

/**
 * Authorize old tab links and legacy modeling redirects as their destination pages so the guard
 * can accept authorized bookmarks before the redirect runs.
 */
export const resolveRedirectedRoute = (route: string): string => {
	const movedTab = resolveMovedMenuTab(route);
	if (movedTab) return movedTab;
	const [pathAndSearch] = route.split("#", 1);
	const queryIndex = pathAndSearch.indexOf("?");
	const search = queryIndex >= 0 ? pathAndSearch.slice(queryIndex) : "";
	const path = normalizeRoutePath(route);
	if (isUnder(path, "/modeling") || isUnder(path, "/studio/modeling") || LEGACY_DATA_MODELING_EXACT.has(path)) {
		return legacyDataModelingTarget(path, search);
	}
	return route;
};

/** Business pages require a granted menu; a homepage grant never includes the todo page. */
export const isPathInMenuTree = (menuPaths: Set<string>, pathname: string): boolean => {
	const normalized = normalizeRoutePath(resolveMenuAuthorizationPath(menuPaths, resolveRedirectedRoute(pathname)));
	if (INTERNAL_CORE_PATHS.has(normalized)) return true;
	const reachablePaths = new Set(Array.from(menuPaths, normalizeRoutePath));
	if (reachablePaths.has(normalized)) return true;
	const hostGranted = (hosts: string[]) => hosts.some((host) => reachablePaths.has(host));
	for (const [internalPath, hosts] of Object.entries(INTERNAL_ROUTE_HOSTS)) {
		if (isUnder(normalized, internalPath) && hostGranted(hosts)) return true;
	}
	const exactHosts = INTERNAL_EXACT_ROUTE_HOSTS[normalized];
	if (exactHosts && hostGranted(exactHosts)) return true;
	for (const menuPath of reachablePaths) {
		if (menuPath !== "/" && menuPath !== "/workbench" && normalized.startsWith(`${menuPath}/`)) return true;
	}
	return false;
};
