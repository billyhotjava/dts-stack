import { Button, Space } from "antd";
import { PageHeader } from "@/components/page-header";
import { useRouter } from "@/routes/hooks";
import { SensitiveFieldDetectionPanel } from "./SensitiveFieldDetectionPanel";
import { notifySecurityLinkageChanged, useSecurityDatasets } from "./securityData";
import { SECURITY_CLASSIFICATION_PATH, SECURITY_MASKING_PATH } from "./securityRoutes";

export default function SecuritySensitiveDetectionPage() {
	const router = useRouter();
	const { datasets } = useSecurityDatasets();

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据治理中心 / 敏感识别"
				actions={
					<Space wrap>
						<Button onClick={() => router.push(SECURITY_CLASSIFICATION_PATH)}>分类分级</Button>
						<Button type="primary" onClick={() => router.push(SECURITY_MASKING_PATH)}>
							脱敏管理
						</Button>
						<Button onClick={() => router.push("/governance/permission-audit")}>查看审计</Button>
					</Space>
				}
			/>
			<SensitiveFieldDetectionPanel
				datasets={datasets}
				onComplete={async () => {
					notifySecurityLinkageChanged();
				}}
			/>
		</div>
	);
}
