import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Tag } from "antd";
import { isAxiosError } from "axios";
import dataSourcesService, { type DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { useActiveDept } from "@/store/contextStore";
import { useUserInfo } from "@/store/userStore";

const ERP_CONNECTOR_KEY = "erp_yonbip_opm";

const columns: CompactColumns<DataSourceSelectionItem> = [
	{ title: "接入名称", dataIndex: "name", width: 220 },
	{
		title: "连接器",
		dataIndex: "connectorName",
		width: 200,
		render: (_, row) => row.connectorName || row.connectorKey || "—",
	},
	{
		title: "配置状态",
		dataIndex: "status",
		width: 100,
		render: (status: DataSourceSelectionItem["status"]) =>
			status?.trim().toUpperCase() === "ACTIVE" ? <Tag color="green">已启用</Tag> : "—",
	},
];

export function ErpSourcesPanel() {
	const { id } = useUserInfo();
	const activeDept = useActiveDept();
	const query = useQuery({
		queryKey: ["master-data", id, activeDept, "erp-sources"],
		queryFn: async () => {
			const { items } = await dataSourcesService.selections({ capability: "INGESTION_SOURCE" });
			return items.filter((item) => item.connectorKey?.trim().toLowerCase().replace(/-/g, "_") === ERP_CONNECTOR_KEY);
		},
		gcTime: 0,
		retry: false,
	});

	if (query.isError) {
		const forbidden = isAxiosError(query.error) && query.error.response?.status === 403;
		return (
			<Alert
				showIcon
				type={forbidden ? "warning" : "error"}
				message={forbidden ? "当前账号无权查看 ERP 接入配置。" : "ERP 接入配置加载失败，请重试。"}
				action={forbidden ? undefined : <Button onClick={() => void query.refetch()}>重试</Button>}
			/>
		);
	}

	return (
		<CompactTable
			rowKey="id"
			columns={columns}
			dataSource={query.data ?? []}
			scroll={{ x: 520 }}
			loading={query.isFetching}
			pagination={{ defaultPageSize: 10, hideOnSinglePage: true }}
			locale={{ emptyText: query.isPending ? null : "当前没有可用的 ERP 接入配置" }}
		/>
	);
}
