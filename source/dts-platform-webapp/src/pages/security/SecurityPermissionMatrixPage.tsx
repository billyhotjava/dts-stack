import { Button, Card, Space } from "antd";
import { useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { useRouter } from "@/routes/hooks";
import { AssetActionMatrixPanel } from "./AssetActionMatrixPanel";
import { useSecurityDatasets } from "./securityData";
import { SECURITY_CLASSIFICATION_PATH } from "./securityRoutes";

export default function SecurityPermissionMatrixPage() {
	const router = useRouter();
	const [searchParams] = useSearchParams();
	const { datasets } = useSecurityDatasets();
	const initialDatasetId = searchParams.get("datasetId") || undefined;

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据治理中心 / 操作权限矩阵"
				actions={
					<Space wrap>
						<Button onClick={() => router.push(SECURITY_CLASSIFICATION_PATH)}>分类分级</Button>
						<Button onClick={() => router.push("/security/dataset-access-approval")}>权限申请审批</Button>
						<Button onClick={() => router.push("/governance/permission-audit")}>查看审计</Button>
					</Space>
				}
			/>
			<Card>
				<AssetActionMatrixPanel datasets={datasets} initialDatasetId={initialDatasetId} />
			</Card>
		</div>
	);
}
