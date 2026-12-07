import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Drawer, Empty, Select, Spin } from "antd";
import { useRef, useState } from "react";
import { useSearchParams } from "react-router";
import {
	listMasterDataBusinessDomains,
	listMasterDataBusinessObjects,
	registerBusinessObject,
} from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { BusinessActionError } from "./BusinessActionError";
import { BusinessRecordPanel } from "./BusinessRecordPanel";
import { ObjectDefinitionEditor } from "./ObjectDefinitionEditor";
import { ObjectDefinitionRequestError } from "./ObjectDefinitionRequestError";
import { ObjectDefinitionsPanel } from "./ObjectDefinitionsPanel";
import { type DefinitionRegistration, parseObjectDefinitionFile } from "./objectDefinitionFile";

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
	const [importedDefinition, setImportedDefinition] = useState<DefinitionRegistration>();
	const [importError, setImportError] = useState<string>();
	const [importing, setImporting] = useState(false);
	const [importRevision, setImportRevision] = useState(0);
	const fileInput = useRef<HTMLInputElement>(null);
	const queryClient = useQueryClient();
	const domains = useQuery({
		queryKey: [...queryKey, "business-domains"],
		queryFn: ({ signal }) => listMasterDataBusinessDomains(signal),
		gcTime: 0,
		retry: false,
	});
	const domain = domains.data?.find(({ id }) => id === searchParams.get("domain")) ?? domains.data?.[0];
	const objects = useQuery({
		queryKey: [...queryKey, "business-objects", domain?.id],
		queryFn: ({ signal }) => listMasterDataBusinessObjects(domain?.id ?? "", signal),
		enabled: Boolean(domain),
		gcTime: 0,
		retry: false,
	});
	const objectChoices = (objects.data ?? []).filter(
		(object) => mode === "objects" || (object.currentVersion != null && object.definition != null),
	);
	const object = objectChoices.find(({ objectCode }) => objectCode === searchParams.get("object"));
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
	const domainNames = new Map<string, number>();
	for (const { name } of domains.data) domainNames.set(name, (domainNames.get(name) ?? 0) + 1);
	const readDefinition = async (file: File) => {
		setImportError(undefined);
		if (file.size > 1024 * 1024) {
			setImportError("定义文件不能超过 1 MB。");
			return;
		}
		setImporting(true);
		try {
			const content = await file.text();
			const parsed = parseObjectDefinitionFile(content);
			setImportedDefinition(parsed);
			setImportRevision((revision) => revision + 1);
			registration.reset();
		} catch (error) {
			setImportError(error instanceof Error ? error.message : "无法读取定义文件。");
		} finally {
			setImporting(false);
		}
	};
	const registrationBusy = registration.isPending || importing;
	return (
		<div className="space-y-4">
			<div className="flex flex-wrap items-center gap-3">
				<Select
					aria-label="业务数据域"
					className="w-full min-w-40 sm:w-auto"
					value={domain.id}
					showSearch
					optionFilterProp="label"
					options={domains.data.map(({ id, name, code }) => ({
						value: id,
						label: (domainNames.get(name) ?? 0) > 1 ? `${name}（${code ?? id.slice(-8)}）` : name,
					}))}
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
							setImportedDefinition(undefined);
							setImportError(undefined);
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
					<ObjectDefinitionsPanel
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
					description={
						objectChoices.length
							? "请选择业务对象"
							: mode === "records"
								? "该数据域暂无已发布的业务对象"
								: "该数据域暂无业务对象"
					}
				/>
			)}
			{createInDomain && (
				<Drawer
					title="新建业务对象"
					open
					width="min(1120px, 100vw)"
					onClose={() => setCreateInDomain(undefined)}
					closable={!registrationBusy}
					maskClosable={!registrationBusy}
					keyboard={!registrationBusy}
				>
					<div className="mb-4 space-y-2">
						{registration.error && (
							<ObjectDefinitionRequestError
								error={registration.error}
								operation="保存对象定义"
								onRetry={() => void objects.refetch()}
							/>
						)}
						{importError && <Alert showIcon type="error" message={importError} />}
						<Button loading={importing} disabled={registration.isPending} onClick={() => fileInput.current?.click()}>
							导入定义文件
						</Button>
						<input
							ref={fileInput}
							type="file"
							accept=".json,application/json"
							aria-label="选择 JSON 定义文件"
							hidden
							onChange={({ currentTarget }) => {
								const file = currentTarget.files?.[0];
								currentTarget.value = "";
								if (file) void readDefinition(file);
							}}
						/>
					</div>
					<ObjectDefinitionEditor
						key={importRevision}
						definition={importedDefinition?.definition ?? emptyDefinition}
						initialObjectCode={importedDefinition?.objectCode}
						registering
						saving={registrationBusy}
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
