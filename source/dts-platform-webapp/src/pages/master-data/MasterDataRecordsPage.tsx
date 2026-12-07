import { Button, Card, Empty, Select, Spin } from "antd";
import { useNavigate, useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { BusinessActionError } from "./BusinessActionError";
import { BusinessRecordPanel } from "./BusinessRecordPanel";
import { objectDetailPath, objectsPath, positiveVersion, recordsPath } from "./masterDataRoutes";
import {
	DomainSelect,
	DomainsGate,
	useBusinessDomains,
	useBusinessObjects,
	useMasterDataQueryKey,
} from "./masterDataScope";

export default function MasterDataRecordsPage() {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const [searchParams] = useSearchParams();
	const domains = useBusinessDomains(queryKey);
	const domain = domains.data?.find(({ id }) => id === searchParams.get("domain")) ?? domains.data?.[0];
	const objects = useBusinessObjects(queryKey, domain?.id);
	const published = (objects.data ?? []).filter((object) => object.currentVersion != null && object.definition != null);
	const object = published.find(({ objectCode }) => objectCode === searchParams.get("object"));
	const recordId = searchParams.get("record");
	const select = (domainId: string, objectCode?: string) =>
		navigate(recordsPath({ domain: domainId, object: objectCode }), { replace: true });
	return (
		<div className="space-y-4 p-4">
			<PageHeader
				title="业务记录"
				actions={
					domain && (
						<Button
							onClick={() => navigate(object ? objectDetailPath(domain.id, object.objectCode) : objectsPath(domain.id))}
						>
							{object ? "查看对象定义" : domain.permissions.edit ? "配置对象定义" : "查看业务对象"}
						</Button>
					)
				}
			/>
			<Card className="min-w-0">
				<DomainsGate domains={domains}>
					{(available) =>
						domain && (
							<div className="space-y-4">
								<div className="flex flex-wrap items-center gap-3">
									<DomainSelect domains={available} value={domain.id} onChange={(id) => select(id)} />
									<Select
										aria-label="业务对象"
										className="w-full min-w-40 sm:w-auto"
										value={object?.objectCode}
										placeholder="请选择已发布对象"
										showSearch
										optionFilterProp="label"
										loading={objects.isPending}
										options={published.map(({ objectCode, name }) => ({ value: objectCode, label: name }))}
										onChange={(code) => select(domain.id, code)}
									/>
								</div>
								{objects.isError ? (
									<BusinessActionError
										error={objects.error}
										operation="业务对象加载"
										onRetry={() => void objects.refetch()}
									/>
								) : objects.isPending ? (
									<Spin />
								) : object?.definition ? (
									<BusinessRecordPanel
										key={JSON.stringify([domain.id, object.objectCode, recordId])}
										scope={{ domainId: domain.id, objectCode: object.objectCode }}
										object={{ ...object, definition: object.definition }}
										domain={domain}
										queryKey={queryKey}
										initialRecord={
											recordId ? { id: recordId, version: positiveVersion(searchParams.get("version")) } : undefined
										}
									/>
								) : (
									<Empty
										image={Empty.PRESENTED_IMAGE_SIMPLE}
										description={published.length ? "请选择业务对象" : "该数据域暂无已发布的业务对象"}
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
