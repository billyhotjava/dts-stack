import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button, Drawer, Empty, Select, Spin } from "antd";
import { useState } from "react";
import { useSearchParams } from "react-router";
import {
	listBusinessObjectTemplates,
	listMasterDataBusinessDomains,
	listMasterDataBusinessObjects,
	registerBusinessObject,
} from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { BusinessActionError } from "./BusinessActionError";
import { BusinessRecordPanel } from "./BusinessRecordPanel";
import { ProjectArchiveDefinitionEditor } from "./ProjectArchiveDefinitionEditor";
import { ProjectArchiveDefinitionsPanel } from "./ProjectArchiveDefinitionsPanel";

const emptyDefinition: ObjectDefinition = { name: "", businessKey: "", fields: [] };

export function BusinessMasterDataWorkspace({
	queryKey,
	mode,
}: {
	queryKey: readonly unknown[];
	mode: "objects" | "records";
}) {
	const [searchParams, setSearchParams] = useSearchParams();
	const [createInDomain, setCreateInDomain] = useState<string>();
	const [templateCode, setTemplateCode] = useState<string>();
	const queryClient = useQueryClient();
	const domains = useQuery({
		queryKey: [...queryKey, "business-domains"],
		queryFn: ({ signal }) => listMasterDataBusinessDomains(signal),
		gcTime: 0,
		retry: false,
	});
	const domain =
		domains.data?.find(({ id }) => id === searchParams.get("domain")) ??
		domains.data?.find(({ code }) => code?.toLowerCase() === "domain_prj") ??
		domains.data?.[0];
	const objects = useQuery({
		queryKey: [...queryKey, "business-objects", domain?.id],
		queryFn: ({ signal }) => listMasterDataBusinessObjects(domain?.id ?? "", signal),
		enabled: Boolean(domain),
		gcTime: 0,
		retry: false,
	});
	const templates = useQuery({
		queryKey: [...queryKey, "business-object-templates", createInDomain],
		queryFn: ({ signal }) => listBusinessObjectTemplates(createInDomain ?? "", signal),
		enabled: Boolean(createInDomain),
		gcTime: 0,
		retry: false,
	});
	const registrationTemplates = templates.data?.filter(({ objectCode }) => objectCode !== "PROJECT_ARCHIVE") ?? [];
	const template = registrationTemplates.find(({ objectCode }) => objectCode === templateCode);
	const objectChoices = (objects.data ?? []).filter(
		(object) => mode === "objects" || (object.currentVersion != null && object.definition != null),
	);
	const object =
		objectChoices.find(({ objectCode }) => objectCode === searchParams.get("object")) ??
		objectChoices.find(({ objectCode }) => objectCode === "PROJECT_ARCHIVE") ??
		objectChoices[0];
	const selectScope = (domainId: string, objectCode?: string, nextMode = mode) => {
		const next = new URLSearchParams(searchParams);
		if (nextMode === "records") next.delete("tab");
		else next.set("tab", nextMode);
		next.set("domain", domainId);
		if (objectCode) next.set("object", objectCode);
		else next.delete("object");
		setSearchParams(next);
	};
	const registration = useMutation({
		mutationFn: ({
			domainId,
			objectCode,
			definition,
		}: {
			domainId: string;
			objectCode: string;
			definition: ObjectDefinition;
		}) => registerBusinessObject(domainId, objectCode, definition),
		onSuccess: async (_, { domainId, objectCode }) => {
			setCreateInDomain(undefined);
			await queryClient.invalidateQueries({ queryKey: [...queryKey, "business-objects", domainId] });
			selectScope(domainId, objectCode);
		},
	});
	if (domains.isError) {
		return (
			<BusinessActionError error={domains.error} operation="业务数据域加载" onRetry={() => void domains.refetch()} />
		);
	}
	if (domains.isPending) return <Spin />;
	if (!domain) return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无可访问的业务数据域" />;
	const scope = object ? { domainId: domain.id, objectCode: object.objectCode } : undefined;
	const scopeKey = JSON.stringify(scope);
	return (
		<div className="space-y-4">
			<div className="flex flex-wrap items-center gap-3">
				<Select
					aria-label="业务数据域"
					className="w-full min-w-40 sm:w-auto"
					value={domain.id}
					showSearch
					optionFilterProp="label"
					options={domains.data.map(({ id, name }) => ({ value: id, label: name }))}
					onChange={(id) => selectScope(id)}
				/>
				<Select
					aria-label="业务对象"
					className="w-full min-w-40 sm:w-auto"
					value={object?.objectCode}
					placeholder={mode === "records" ? "请选择已发布对象" : "请选择业务对象"}
					showSearch
					optionFilterProp="label"
					loading={objects.isPending}
					options={objectChoices.map(({ objectCode, name }) => ({ value: objectCode, label: name }))}
					onChange={(code) => selectScope(domain.id, code)}
				/>
				{mode === "objects" && domain.permissions.edit && (
					<Button
						onClick={() => {
							registration.reset();
							setCreateInDomain(domain.id);
							setTemplateCode(undefined);
						}}
					>
						新建业务对象
					</Button>
				)}
				{mode === "objects" && object?.definition && (
					<Button onClick={() => selectScope(domain.id, object.objectCode, "records")}>管理记录</Button>
				)}
				{mode === "records" && (
					<Button onClick={() => selectScope(domain.id, object?.objectCode, "objects")}>
						{!object && domain.permissions.edit ? "配置对象定义" : "查看对象定义"}
					</Button>
				)}
			</div>
			{objects.isError ? (
				<BusinessActionError error={objects.error} operation="业务对象加载" onRetry={() => void objects.refetch()} />
			) : objects.isPending ? (
				<Spin />
			) : object && scope ? (
				mode === "objects" ? (
					<ProjectArchiveDefinitionsPanel
						key={scopeKey}
						scope={scope}
						name={object.name}
						domainName={domain.name}
						queryKey={queryKey}
					/>
				) : (
					object.definition && (
						<BusinessRecordPanel
							key={scopeKey}
							scope={scope}
							object={{ ...object, definition: object.definition }}
							domain={domain}
							queryKey={queryKey}
						/>
					)
				)
			) : (
				<Empty
					image={Empty.PRESENTED_IMAGE_SIMPLE}
					description={mode === "records" ? "该数据域暂无已发布的业务对象" : "该数据域暂无业务对象"}
				/>
			)}
			{createInDomain && (
				<Drawer
					title="新建业务对象"
					open
					width="min(1120px, 100vw)"
					onClose={() => setCreateInDomain(undefined)}
					closable={!registration.isPending}
					maskClosable={!registration.isPending}
					keyboard={!registration.isPending}
				>
					{registration.error && <BusinessActionError error={registration.error} operation="保存对象定义" />}
					{templates.isError && (
						<BusinessActionError
							error={templates.error}
							operation="对象模板加载"
							onRetry={() => void templates.refetch()}
						/>
					)}
					{registrationTemplates.length > 0 && (
						<div className="mb-4 space-y-2">
							<h3 className="m-0 text-base font-semibold">定义模板</h3>
							<Select
								aria-label="定义模板"
								className="w-full sm:w-64"
								value={templateCode}
								allowClear
								placeholder="按需套用模板"
								disabled={registration.isPending}
								options={registrationTemplates.map(({ name, objectCode }) => ({ value: objectCode, label: name }))}
								onChange={(value) => {
									registration.reset();
									setTemplateCode(value);
								}}
							/>
						</div>
					)}
					<ProjectArchiveDefinitionEditor
						key={templateCode ?? "custom"}
						definition={template?.definition ?? emptyDefinition}
						initialObjectCode={template?.objectCode}
						project={false}
						registering
						saving={registration.isPending}
						onSave={(definition, objectCode) =>
							objectCode && registration.mutate({ domainId: createInDomain, objectCode, definition })
						}
						onCancel={() => setCreateInDomain(undefined)}
					/>
				</Drawer>
			)}
		</div>
	);
}
