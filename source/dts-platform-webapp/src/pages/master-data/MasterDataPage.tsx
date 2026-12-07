import { Navigate, useLocation } from "react-router";
import { legacyMasterDataTarget } from "./masterDataRoutes";

/** The former single master data page; its links and `?tab=` bookmarks now open the matching submenu. */
export default function MasterDataPage() {
	const { search } = useLocation();
	return <Navigate to={legacyMasterDataTarget(search)} replace />;
}
