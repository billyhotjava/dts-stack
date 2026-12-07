import { useTranslation } from "react-i18next";
import { PageHeader } from "@/components/page-header";
import { useCatalogMaintainerAccess } from "@/hooks/useModuleManageAccess";
import { UnstructuredAssetPanel } from "./UnstructuredAssetPanel";

export default function UnstructuredAssetsPage() {
	const { t } = useTranslation();
	const canManage = useCatalogMaintainerAccess();

	return (
		<div className="space-y-4">
			<PageHeader title={t("sys.nav.portal.dataPortalUnstructuredAssets")} />
			<UnstructuredAssetPanel canManage={canManage} />
		</div>
	);
}
