import type { ReactNode } from "react";
import { Navigate } from "react-router";
import { LineLoading } from "@/components/loading";
import { GLOBAL_CONFIG } from "@/global-config";
import NoMenuAccessPage from "@/pages/sys/error/NoMenuAccessPage";
import { useMenuStore } from "@/store/menuStore";
import { hasAccessiblePage, permittedLandingPath, WORKBENCH_LANDING_PATHS } from "@/utils/menuLanding";

export { permittedLandingPath } from "@/utils/menuLanding";

export function AuthorizedWorkbenchRoute({ children }: { children?: ReactNode }) {
	const { menus, loaded } = useMenuStore();
	if (!loaded) return <LineLoading />;
	const workbench = WORKBENCH_LANDING_PATHS.some((path) => hasAccessiblePage(menus, path));
	if (children && workbench) return <>{children}</>;
	const target = permittedLandingPath(menus, GLOBAL_CONFIG.defaultRoute);
	if (target) return <Navigate to={target} replace />;
	return <NoMenuAccessPage />;
}
