import { Card, Tabs } from "antd";
import { useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { DataDomainsPanel } from "./DataDomainsPanel";
import { ErpSourcesPanel } from "./ErpSourcesPanel";

export default function MasterDataSourcesPage() {
	const [searchParams, setSearchParams] = useSearchParams();
	const tab = searchParams.get("tab") === "erp" ? "erp" : "domains";
	return (
		<div className="space-y-4 p-4">
			<PageHeader title="数据域与来源" />
			<Card className="min-w-0">
				<Tabs
					activeKey={tab}
					onChange={(key) => setSearchParams(key === "erp" ? { tab: key } : {})}
					items={[
						{ key: "domains", label: "数据域", children: tab === "domains" && <DataDomainsPanel /> },
						{ key: "erp", label: "ERP 来源", children: tab === "erp" && <ErpSourcesPanel /> },
					]}
				/>
			</Card>
		</div>
	);
}
