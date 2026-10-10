import { useCallback, useMemo } from "react";
import { useMenuStore } from "@/store/menuStore";
import { collectMenuPaths, isPathInMenuTree } from "@/utils/menuRouteAccess";

/** Shared menu check for the dashboard guard and in-page navigation actions. */
export function useMenuRouteAccess(): (route: string) => boolean {
	const menus = useMenuStore((state) => state.menus);
	const loaded = useMenuStore((state) => state.loaded);
	const paths = useMemo(() => collectMenuPaths(menus), [menus]);
	return useCallback((route: string) => loaded && isPathInMenuTree(paths, route), [loaded, paths]);
}
