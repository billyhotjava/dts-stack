import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Card } from "antd";
import { useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { registerBusinessObject } from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { PageHeader } from "@/components/page-header";
import { objectDetailPath, objectsPath } from "./masterDataRoutes";
import { DomainSelect, DomainsGate, useBusinessDomains, useMasterDataQueryKey } from "./masterDataScope";
import { ObjectDefinitionEditor } from "./ObjectDefinitionEditor";
import { ObjectDefinitionRequestError } from "./ObjectDefinitionRequestError";
import { type DefinitionRegistration, parseObjectDefinitionFile } from "./objectDefinitionFile";

const emptyDefinition: ObjectDefinition = { name: "", businessKey: "", fields: [] };

export default function MasterDataObjectCreatePage() {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const queryClient = useQueryClient();
	const [searchParams] = useSearchParams();
	const [domainId, setDomainId] = useState(searchParams.get("domain") ?? undefined);
	const [imported, setImported] = useState<DefinitionRegistration>();
	const [importError, setImportError] = useState<string>();
	const [importing, setImporting] = useState(false);
	const [importRevision, setImportRevision] = useState(0);
	const fileInput = useRef<HTMLInputElement>(null);
	const domains = useBusinessDomains(queryKey);
	const editable = (domains.data ?? []).filter(({ permissions }) => permissions.edit);
	const domain = editable.find(({ id }) => id === domainId) ?? editable[0];
	const registration = useMutation({
		mutationFn: ({ objectCode, definition }: { objectCode: string; definition: ObjectDefinition }) =>
			registerBusinessObject(domain?.id ?? "", objectCode, definition),
		onSuccess: async (_, { objectCode }) => {
			if (!domain) return;
			await queryClient.invalidateQueries({ queryKey: [...queryKey, "business-objects", domain.id] });
			navigate(objectDetailPath(domain.id, objectCode), { replace: true });
		},
	});
	const backToList = () => navigate(objectsPath(domain?.id ?? domainId));
	const readDefinition = async (file: File) => {
		setImportError(undefined);
		if (file.size > 1024 * 1024) {
			setImportError("定义文件不能超过 1 MB。");
			return;
		}
		setImporting(true);
		try {
			setImported(parseObjectDefinitionFile(await file.text()));
			setImportRevision((revision) => revision + 1);
			registration.reset();
		} catch (error) {
			setImportError(error instanceof Error ? error.message : "无法读取定义文件。");
		} finally {
			setImporting(false);
		}
	};
	const busy = registration.isPending || importing;
	return (
		<div className="space-y-4 p-4">
			<PageHeader title="新建业务对象" onBack={busy ? undefined : backToList} backLabel="返回业务对象" />
			<Card className="min-w-0">
				<DomainsGate domains={domains}>
					{() =>
						domain ? (
							<div className="space-y-4">
								<div className="flex flex-wrap items-center gap-3">
									<DomainSelect domains={editable} value={domain.id} onChange={setDomainId} />
									<Button
										loading={importing}
										disabled={registration.isPending}
										onClick={() => fileInput.current?.click()}
									>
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
								{registration.error && (
									<ObjectDefinitionRequestError error={registration.error} operation="保存对象定义" />
								)}
								{importError && <Alert showIcon type="error" message={importError} />}
								<ObjectDefinitionEditor
									key={importRevision}
									definition={imported?.definition ?? emptyDefinition}
									initialObjectCode={imported?.objectCode}
									registering
									saving={busy}
									onSave={(definition, objectCode) => objectCode && registration.mutate({ objectCode, definition })}
									onCancel={backToList}
								/>
							</div>
						) : (
							<Alert showIcon type="info" message="当前账号没有可新建业务对象的数据域。" />
						)
					}
				</DomainsGate>
			</Card>
		</div>
	);
}
