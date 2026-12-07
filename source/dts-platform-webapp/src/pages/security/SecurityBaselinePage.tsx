import { Button, Card, Space } from "antd";
import { PageHeader } from "@/components/page-header";
import { useRouter } from "@/routes/hooks";
import { SecurityBaselineTabPanel } from "./SecurityBaselineTabPanel";
import { SECURITY_CLASSIFICATION_PATH } from "./securityRoutes";

export default function SecurityBaselinePage() {
	const router = useRouter();

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据治理中心 / 安全保密基线"
				actions={
					<Space wrap>
						<Button onClick={() => router.push(SECURITY_CLASSIFICATION_PATH)}>分类分级</Button>
						<Button onClick={() => router.push("/governance/permission-audit")}>查看审计</Button>
					</Space>
				}
			/>
			<Card>
				<SecurityBaselineTabPanel />
			</Card>
		</div>
	);
}
