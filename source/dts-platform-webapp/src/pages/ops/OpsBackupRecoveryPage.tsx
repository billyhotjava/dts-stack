import { useTranslation } from "react-i18next";
import { PageHeader } from "@/components/page-header";
import { BackupRecoveryTabPanel } from "@/pages/security/BackupRecoveryTabPanel";

export default function OpsBackupRecoveryPage() {
	const { t } = useTranslation();

	return (
		<div className="space-y-6">
			<PageHeader title={t("sys.nav.portal.opsBackupRecovery")} />
			<BackupRecoveryTabPanel />
		</div>
	);
}
