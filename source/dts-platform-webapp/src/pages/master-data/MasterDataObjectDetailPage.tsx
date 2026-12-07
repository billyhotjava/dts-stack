import { Button, Card, Result } from "antd";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { objectEditPath, objectScopeFromPath, objectsPath, positiveVersion, recordsPath } from "./masterDataRoutes";
import { useBusinessDomains, useBusinessObjects, useMasterDataQueryKey } from "./masterDataScope";
import { ObjectDefinitionsPanel, useObjectDefinitionCatalog } from "./ObjectDefinitionsPanel";

export default function MasterDataObjectDetailPage() {
	const { pathname } = useLocation();
	const scope = objectScopeFromPath(pathname);
	const navigate = useNavigate();
	if (!scope) {
		return (
			<Result
				status="404"
				title="业务对象地址无效"
				extra={<Button onClick={() => navigate(objectsPath())}>返回业务对象</Button>}
			/>
		);
	}
	return <ObjectDetail key={`${scope.domainId}/${scope.objectCode}`} scope={scope} />;
}

function ObjectDetail({ scope }: { scope: { domainId: string; objectCode: string } }) {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const catalog = useObjectDefinitionCatalog(queryKey, scope);
	const domains = useBusinessDomains(queryKey);
	const domainName = domains.data?.find(({ id }) => id === scope.domainId)?.name;
	const objects = useBusinessObjects(queryKey, scope.domainId);
	const name = objects.data?.find(({ objectCode }) => objectCode === scope.objectCode)?.name ?? scope.objectCode;
	return (
		<div className="space-y-4 p-4">
			<PageHeader
				title={`${name}定义`}
				onBack={() => navigate(objectsPath(scope.domainId))}
				backLabel="返回业务对象"
				actions={
					catalog.data?.currentVersion != null && (
						<Button onClick={() => navigate(recordsPath({ domain: scope.domainId, object: scope.objectCode }))}>
							管理记录
						</Button>
					)
				}
			/>
			<p className="m-0 text-sm text-gray-500">
				对象编码：{scope.objectCode}
				{domainName && ` · 数据域：${domainName}`}
			</p>
			<Card className="min-w-0">
				<ObjectDefinitionsPanel
					queryKey={queryKey}
					scope={scope}
					name={name}
					selectedVersion={positiveVersion(searchParams.get("version"))}
					onSelectVersion={(version) => setSearchParams({ version: String(version) }, { replace: true })}
					onEdit={(target) => navigate(objectEditPath(scope.domainId, scope.objectCode, target))}
				/>
			</Card>
		</div>
	);
}
