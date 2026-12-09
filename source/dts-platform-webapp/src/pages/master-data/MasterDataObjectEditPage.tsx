import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Card, Result, Spin } from "antd";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import {
	type BusinessObjectScope,
	createBusinessObjectDefinitionVersion,
	updateBusinessObjectDefinitionVersion,
} from "@/api/services/masterDataBusinessService";
import type { DefinitionVersion, ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { PageHeader } from "@/components/page-header";
import { objectDetailPath, objectScopeFromPath, objectsPath, positiveVersion } from "./masterDataRoutes";
import { useBusinessObjects, useMasterDataQueryKey } from "./masterDataScope";
import { ObjectDefinitionEditor } from "./ObjectDefinitionEditor";
import { ObjectDefinitionRequestError } from "./ObjectDefinitionRequestError";
import { objectDefinitionKey, ownDraft, sortedVersions, useObjectDefinitionCatalog } from "./ObjectDefinitionsPanel";

export default function MasterDataObjectEditPage() {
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
	return <DraftEditor key={`${scope.domainId}/${scope.objectCode}`} scope={scope} />;
}

type Target =
	| { kind: "edit"; version: DefinitionVersion }
	| { kind: "new"; definition: ObjectDefinition; source?: number }
	| { kind: "unavailable"; message: string };

function DraftEditor({ scope }: { scope: BusinessObjectScope }) {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const queryClient = useQueryClient();
	const [searchParams] = useSearchParams();
	const catalog = useObjectDefinitionCatalog(queryKey, scope);
	const objects = useBusinessObjects(queryKey, scope.domainId);
	const backToDetail = (version?: number) => navigate(objectDetailPath(scope.domainId, scope.objectCode, version));
	const save = useMutation({
		mutationFn: ({ target, definition }: { target: Target; definition: ObjectDefinition }) =>
			target.kind === "edit"
				? updateBusinessObjectDefinitionVersion(scope, target.version, definition)
				: createBusinessObjectDefinitionVersion(scope, definition),
		onSuccess: async ({ version }) => {
			await queryClient.invalidateQueries({ queryKey: objectDefinitionKey(queryKey, scope) });
			navigate(objectDetailPath(scope.domainId, scope.objectCode, version), { replace: true });
		},
	});
	if (catalog.isError && !catalog.isFetching) {
		return (
			<div className="p-4">
				<ObjectDefinitionRequestError
					operation="加载对象定义"
					error={catalog.error}
					onRetry={() => void catalog.refetch()}
				/>
			</div>
		);
	}
	if (!catalog.data || objects.isPending) return <Spin className="p-4" />;
	const data = catalog.data;
	const versions = sortedVersions(data);
	const lockedCodeRule =
		data.currentVersion == null
			? undefined
			: (versions.find(({ version }) => version === data.currentVersion)?.definition.codeRule ?? null);
	const name = objects.data?.find(({ objectCode }) => objectCode === scope.objectCode)?.name ?? scope.objectCode;
	const target = editTarget(
		data.permissions.edit,
		versions,
		ownDraft(data),
		data.currentVersion,
		positiveVersion(searchParams.get("version")),
		positiveVersion(searchParams.get("from")),
		name,
	);
	const title =
		target.kind === "edit"
			? `编辑${name} V${target.version.version} 草稿`
			: target.kind === "new" && target.source
				? `基于 V${target.source} 新建${name}草稿`
				: `新建${name}草稿`;
	return (
		<div className="space-y-4 p-4">
			<PageHeader title={title} onBack={save.isPending ? undefined : () => backToDetail()} backLabel="返回对象定义" />
			<Card className="min-w-0">
				{target.kind === "unavailable" ? (
					<Alert
						showIcon
						type="warning"
						message={target.message}
						action={<Button onClick={() => backToDetail()}>返回对象定义</Button>}
					/>
				) : (
					<div className="space-y-4">
						{save.error && (
							<ObjectDefinitionRequestError
								operation="保存草稿"
								error={save.error}
								onRefresh={() => backToDetail(target.kind === "edit" ? target.version.version : undefined)}
							/>
						)}
						<ObjectDefinitionEditor
							definition={target.kind === "edit" ? target.version.definition : target.definition}
							lockedCodeRule={lockedCodeRule}
							saving={save.isPending}
							onSave={(definition) => save.mutate({ target, definition })}
							onCancel={() => backToDetail(target.kind === "edit" ? target.version.version : undefined)}
						/>
					</div>
				)}
			</Card>
		</div>
	);
}

function editTarget(
	canEdit: boolean,
	versions: DefinitionVersion[],
	draft: DefinitionVersion | undefined,
	currentVersion: number | null,
	requested: number | undefined,
	from: number | undefined,
	name: string,
): Target {
	if (!canEdit) return { kind: "unavailable", message: "当前账号没有维护该业务对象定义的权限。" };
	if (requested !== undefined) {
		return draft?.version === requested
			? { kind: "edit", version: draft }
			: { kind: "unavailable", message: `V${requested} 不是你可以继续编辑的草稿，请返回对象定义刷新后重试。` };
	}
	const source =
		versions.find(({ version }) => version === (from ?? currentVersion)) ?? (from ? undefined : versions[0]);
	if (from !== undefined && !source)
		return { kind: "unavailable", message: `找不到 V${from}，请返回对象定义刷新后重试。` };
	return source
		? { kind: "new", definition: source.definition, source: source.version }
		: { kind: "new", definition: { name, businessKey: "", fields: [] } };
}
