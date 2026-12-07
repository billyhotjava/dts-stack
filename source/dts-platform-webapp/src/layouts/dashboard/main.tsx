import { lazy, Suspense, useMemo } from "react";
import { Navigate, Outlet, ScrollRestoration, useLocation } from "react-router";
import type { MenuTree } from "#/entity";
import { AuthGuard } from "@/components/auth/auth-guard";
import { LineLoading } from "@/components/loading";
import { GLOBAL_CONFIG } from "@/global-config";
import NoMenuAccessPage from "@/pages/sys/error/NoMenuAccessPage";
import { useMenuStore } from "@/store/menuStore";
import { cn } from "@/utils";
import { isWorkbenchLandingPath, permittedLandingPath } from "@/utils/menuLanding";
import {
	collectMenuPaths,
	isPathInMenuTree,
	resolveMenuAuthorizationPath,
	resolveMovedMenuTab,
	resolveRedirectedRoute,
} from "@/utils/menuRouteAccess";
import {
	isExternalPath,
	isMenuDeleted,
	isMenuDisabled,
	isMenuHidden,
	parseMenuMetadata,
	resolveMenuPath,
} from "@/utils/menuTree";

const Page403 = lazy(() => import("@/pages/sys/error/Page403"));

const normalizeAuthCode = (value: unknown): string => {
	if (typeof value === "string") return value;
	if (value && typeof value === "object" && "code" in value && typeof (value as any).code === "string") {
		return (value as any).code as string;
	}
	return "";
};

const normalizeAuth = (value: unknown): string[] | undefined => {
	if (!value) return undefined;
	if (Array.isArray(value)) {
		const normalized = value.map((entry) => normalizeAuthCode(entry)).filter(Boolean);
		return normalized.length > 0 ? normalized : undefined;
	}
	if (typeof value === "string") {
		const normalized = normalizeAuthCode(value);
		return normalized ? [normalized] : undefined;
	}
	return undefined;
};

const buildAuthIndex = (menus: MenuTree[]): Map<string, string[]> => {
	const index = new Map<string, string[]>();
	const stack = Array.isArray(menus) ? [...menus] : [];
	while (stack.length) {
		const node = stack.pop();
		if (!node) continue;
		if (isMenuDeleted(node)) continue;
		const meta = parseMenuMetadata(node.metadata);
		if (isMenuHidden(node, meta) || isMenuDisabled(node, meta)) {
			continue;
		}
		const path = resolveMenuPath(node, meta);
		const auth = normalizeAuth(meta?.auth ?? node.auth);
		if (path && !isExternalPath(path) && auth && auth.length > 0) {
			index.set(path, auth);
		}
		if (Array.isArray(node.children)) {
			for (const child of node.children) {
				stack.push(child as MenuTree);
			}
		}
	}
	return index;
};

const resolveAuthForPath = (index: Map<string, string[]>, pathname: string): string[] => {
	let matchedAuth: string[] = [];
	let maxLength = -1;
	for (const [path, auth] of index.entries()) {
		if (!path || auth.length === 0) continue;
		if (path === pathname || pathname.startsWith(path.endsWith("/") ? path : `${path}/`)) {
			if (path.length > maxLength) {
				matchedAuth = auth;
				maxLength = path.length;
			}
		}
	}
	return matchedAuth;
};

export { isPathInMenuTree } from "@/utils/menuRouteAccess";

const Main = () => {
	const menus = useMenuStore((s) => s.menus);
	const loaded = useMenuStore((s) => s.loaded);

	const { pathname, search, hash } = useLocation();
	const movedTab = resolveMovedMenuTab(pathname + search + hash);
	const menuPaths = useMemo(() => collectMenuPaths(menus), [menus]);
	// Legacy routes are guarded as the page they redirect to.
	const guardPath = useMemo(
		() => resolveMenuAuthorizationPath(menuPaths, movedTab ?? resolveRedirectedRoute(pathname + search)),
		[menuPaths, movedTab, pathname, search],
	);
	const authIndex = useMemo(() => buildAuthIndex(menus), [menus]);
	const currentNavAuth = useMemo(() => resolveAuthForPath(authIndex, guardPath), [authIndex, guardPath]);
	const pathReachable = useMemo(() => isPathInMenuTree(menuPaths, guardPath), [menuPaths, guardPath]);

	if (!loaded) return <LineLoading />;

	// Loaded empty menus also deny business pages.
	if (!pathReachable) {
		// The workbench is only the default landing page: send the account to a page it was granted.
		if (isWorkbenchLandingPath(guardPath)) {
			const landing = permittedLandingPath(menus, GLOBAL_CONFIG.defaultRoute);
			if (landing && !isWorkbenchLandingPath(landing)) return <Navigate to={landing} replace />;
		}
		// No granted page at all (e.g. a new account without roles): explain instead of a 403 loop.
		if (menuPaths.size === 0) return <NoMenuAccessPage />;
		return (
			<Suspense fallback={<LineLoading />}>
				<Page403 />
			</Suspense>
		);
	}

	return (
		<AuthGuard
			checkAny={currentNavAuth}
			fallback={
				<Suspense fallback={<LineLoading />}>
					<Page403 />
				</Suspense>
			}
		>
			<main
				data-slot="slash-layout-main"
				className={cn(
					"flex-auto w-full max-w-none min-w-0 overflow-x-hidden flex flex-col text-sm",
					"px-4 sm:px-6 pb-6 pt-5 sm:pb-8 sm:pt-6 md:px-8 md:pb-10",
				)}
			>
				<Suspense fallback={<LineLoading />}>
					{movedTab ? <Navigate to={movedTab} replace /> : <Outlet />}
					<ScrollRestoration />
				</Suspense>
			</main>
		</AuthGuard>
	);
};

export default Main;
