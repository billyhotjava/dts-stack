import { Button, Card, Tag } from "antd";
import { useNavigate, useSearchParams } from "react-router";
import type { BusinessObject } from "@/api/services/masterDataBusinessService";
import { PageHeader } from "@/components/page-header";
import { type CompactColumns, CompactTable } from "@/components/table";
import { BusinessActionError } from "./BusinessActionError";
import { objectCreatePath, objectDetailPath, objectsPath, recordsPath } from "./masterDataRoutes";
import {
	DomainSelect,
	DomainsGate,
	useBusinessDomains,
	useBusinessObjects,
	useMasterDataQueryKey,
} from "./masterDataScope";

export default function MasterDataObjectsPage() {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const [searchParams] = useSearchParams();
	const domains = useBusinessDomains(queryKey);
	const domain = domains.data?.find(({ id }) => id === searchParams.get("domain")) ?? domains.data?.[0];
	const objects = useBusinessObjects(queryKey, domain?.id);
	const columns: CompactColumns<BusinessObject> = [
		{ title: "对象名称", dataIndex: "name", width: 200 },
		{ title: "对象编码", dataIndex: "objectCode", width: 180 },
		{
			title: "正式版本",
			dataIndex: "currentVersion",
			width: 110,
			render: (value: number | null) => (value == null ? "尚未发布" : <Tag color="green">V{value}</Tag>),
		},
		{
			title: "操作",
			key: "actions",
			width: 180,
			render: (_, { objectCode, name, currentVersion }) =>
				domain && (
					<div className="flex flex-wrap gap-1">
						<Button
							type="link"
							size="small"
							aria-label={`查看${name}定义`}
							onClick={() => navigate(objectDetailPath(domain.id, objectCode))}
						>
							查看定义
						</Button>
						{currentVersion != null && (
							<Button
								type="link"
								size="small"
								aria-label={`管理${name}记录`}
								onClick={() => navigate(recordsPath({ domain: domain.id, object: objectCode }))}
							>
								管理记录
							</Button>
						)}
					</div>
				),
		},
	];
	return (
		<div className="space-y-4 p-4">
			<PageHeader
				title="业务对象"
				actions={
					domain?.permissions.edit && (
						<Button type="primary" onClick={() => navigate(objectCreatePath(domain.id))}>
							新建业务对象
						</Button>
					)
				}
			/>
			<Card className="min-w-0">
				<DomainsGate domains={domains}>
					{(available) =>
						domain && (
							<div className="space-y-4">
								<DomainSelect
									domains={available}
									value={domain.id}
									onChange={(id) => navigate(objectsPath(id), { replace: true })}
								/>
								{objects.isError ? (
									<BusinessActionError
										error={objects.error}
										operation="业务对象加载"
										onRetry={() => void objects.refetch()}
									/>
								) : (
									<CompactTable
										rowKey="objectCode"
										columns={columns}
										dataSource={objects.data ?? []}
										loading={objects.isFetching}
										pagination={(objects.data?.length ?? 0) > 20 ? { defaultPageSize: 20 } : false}
										scroll={{ x: 670 }}
										locale={{ emptyText: objects.isPending ? null : "该数据域暂无业务对象" }}
									/>
								)}
							</div>
						)
					}
				</DomainsGate>
			</Card>
		</div>
	);
}
