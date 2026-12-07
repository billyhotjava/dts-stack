import { Navigate, useLocation } from "react-router";
import { legacySecurityTarget } from "./securityRoutes";

/**
 * Legacy compatibility route for `/security/data-security` (and `?tab=...`).
 * Forwards bookmarks onto the dedicated security submenu pages.
 */
export default function Page() {
	const location = useLocation();
	return <Navigate to={legacySecurityTarget(location.search, location.hash)} replace />;
}
