import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Drawer, Form, Input, Modal, Select, Spin, Tag } from "antd";
import { useState } from "react";
import {
	type BusinessDomain,
	type BusinessObject,
	type BusinessObjectScope,
	type BusinessRecordDetail,
	type BusinessRecordInput,
	type BusinessRecordStatus,
	type BusinessRecordSummary,
	type BusinessRecordVersion,
	changeBusinessRecordLifecycle,
	createBusinessRecord,
	getBusinessObjectDefinitions,
	getBusinessRecord,
	listBusinessRecords,
	reviseBusinessRecord,
	transitionBusinessRecord,
	updateBusinessRecordDraft,
} from "@/api/services/masterDataBusinessService";
import type { DefinitionAction, ObjectDefinition } from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { BusinessActionError, readBusinessProblem } from "./BusinessActionError";
import { BusinessRecordEditor, formatBusinessValue, recordClassificationOptions } from "./BusinessRecordEditor";
import { BusinessRecordHistory, RecordWorkflowStatus } from "./BusinessRecordHistory";

type Editor =
	| { kind: "create"; requestId: string }
	| { kind: "revise"; record: BusinessRecordDetail; source: BusinessRecordVersion; requestId: string }
	| { kind: "edit"; record: BusinessRecordDetail; version: BusinessRecordVersion };

type Operation =
	| { kind: "transition"; action: DefinitionAction; id: string; version: BusinessRecordVersion }
	| {
			kind: "lifecycle";
			action: "retire" | "restore";
			id: string;
			baseVersion: number;
			requestId: string;
			targets: number[];
	  };

const actionLabels = {
	submit: "提交审核",
	approve: "审核通过",
	reject: "驳回",
	publish: "发布生效",
	retire: "申请退役",
	restore: "申请恢复",
};

function OperationDialog({
	operation,
	busy,
	error,
	onCancel,
	onApply,
	onRefresh,
}: {
	operation: Operation;
	busy: boolean;
	error: Error | null;
	onCancel: () => void;
	onApply: (comment?: string, targetVersion?: number) => void;
	onRefresh: () => void;
}) {
	const [form] = Form.useForm<{ comment?: string; targetVersion?: number }>();
	const label = actionLabels[operation.action];
	const commentRequired = operation.action === "reject" || operation.kind === "lifecycle";
	return (
		<Modal
			title={label}
			open
			okText={label}
			cancelText="取消"
			confirmLoading={busy}
			cancelButtonProps={{ disabled: busy }}
			closable={!busy}
			keyboard={!busy}
			maskClosable={false}
			onOk={() => form.submit()}
			onCancel={onCancel}
		>
			{error && <BusinessActionError error={error} operation={label} onRefresh={onRefresh} />}
			<Form
				form={form}
				layout="vertical"
				disabled={busy}
				onFinish={({ comment, targetVersion }) => onApply(comment?.trim() || undefined, targetVersion)}
			>
				{operation.kind === "lifecycle" && operation.action === "restore" && (
					<Form.Item
						name="targetVersion"
						label="恢复版本"
						rules={[{ required: true, message: "请选择要恢复的历史版本" }]}
					>
						<Select options={operation.targets.map((version) => ({ value: version, label: `V${version}` }))} />
					</Form.Item>
				)}
				<Form.Item
					name="comment"
					label={commentRequired ? "原因" : "说明"}
					rules={commentRequired ? [{ required: true, whitespace: true, message: "请输入原因" }] : []}
				>
					<Input.TextArea rows={3} maxLength={1000} />
				</Form.Item>
			</Form>
		</Modal>
	);
}

const activeWorkflow = (version: BusinessRecordVersion) =>
	version.status === "DRAFT" || version.status === "IN_REVIEW" || version.status === "APPROVED";

export function BusinessRecordPanel({
	scope,
	domain,
	object,
	queryKey,
	initialRecord,
}: {
	scope: BusinessObjectScope;
	domain: BusinessDomain;
	object: BusinessObject & { definition: ObjectDefinition };
	queryKey: readonly unknown[];
	/** Opens this record (and version) on arrival, e.g. from the approval list. */
	initialRecord?: { id: string; version?: number };
}) {
	const client = useQueryClient();
	const listKey = [...queryKey, "business-records", scope.domainId, scope.objectCode];
	const [keyword, setKeyword] = useState("");
	const [page, setPage] = useState(1);
	const [size, setSize] = useState(10);
	const [recordId, setRecordId] = useState(initialRecord?.id);
	const [selectedVersion, setSelectedVersion] = useState(initialRecord?.version);
	const [editor, setEditor] = useState<Editor>();
	const [operation, setOperation] = useState<Operation>();
	const [notice, setNotice] = useState<{ message: string; generatedCode?: string }>();
	const records = useQuery({
		queryKey: [...listKey, page, size, keyword],
		queryFn: ({ signal }) =>
			listBusinessRecords(scope, { page: page - 1, size, keyword: keyword || undefined }, signal),
		gcTime: 0,
		retry: false,
	});
	const detail = useQuery({
		queryKey: [...listKey, "detail", recordId],
		queryFn: ({ signal }) => getBusinessRecord(scope, recordId ?? "", signal),
		enabled: Boolean(recordId),
		gcTime: 0,
		retry: false,
	});
	const afterSave = async (version: BusinessRecordVersion, message: string, generatedCode?: string) => {
		setEditor(undefined);
		setOperation(undefined);
		setRecordId(version.recordId);
		setSelectedVersion(version.version);
		setNotice({ message, generatedCode });
		await client.invalidateQueries({ queryKey: listKey });
	};
	const save = useMutation({
		mutationFn: ({ mode, input }: { mode: Editor; input: BusinessRecordInput }) => {
			if (mode.kind === "create") return createBusinessRecord(scope, { ...input, requestId: mode.requestId });
			if (mode.kind === "edit")
				return updateBusinessRecordDraft(scope, mode.record.id, mode.version.version, {
					...input,
					revision: mode.version.revision,
				});
			return reviseBusinessRecord(scope, mode.record.id, {
				...input,
				baseVersion: mode.record.currentVersion,
				requestId: mode.requestId,
			});
		},
		onSuccess: (version, { mode }) => {
			const generatedCode =
				mode.kind === "create" && object.definition.codeRule
					? version.values[object.definition.businessKey]
					: undefined;
			return afterSave(
				version,
				`V${version.version} 草稿已保存`,
				typeof generatedCode === "string" ? generatedCode : undefined,
			);
		},
	});
	const workflow = useMutation({
		mutationFn: ({
			command,
			comment,
			targetVersion,
		}: {
			command: Operation;
			comment?: string;
			targetVersion?: number;
		}) => {
			if (command.kind === "transition") {
				return transitionBusinessRecord(scope, command.id, command.version.version, command.action, {
					revision: command.version.revision,
					comment,
				});
			}
			return changeBusinessRecordLifecycle(scope, command.id, command.action, {
				baseVersion: command.baseVersion,
				requestId: command.requestId,
				targetVersion,
				comment,
			});
		},
		onSuccess: (version) => afterSave(version, `V${version.version} 操作已保存`),
	});
	const definition = object.definition;
	const minimum = definition.minimumClassification ?? "INTERNAL";
	const classificationField = definition.fields.find(({ code }) => code === definition.classificationField);
	const departmentField = definition.fields.find(({ code }) => code === definition.ownerDepartmentField);
	const businessKeyField = definition.fields.find(({ code }) => code === definition.businessKey);
	const fieldClassification = classificationField?.allowedValues;
	const classificationOptions = recordClassificationOptions(minimum, domain.maxDataLevel).filter(
		({ value }) => !fieldClassification?.length || fieldClassification.includes(value),
	);
	const canEdit = domain.recordPermissions.edit && classificationOptions.length > 0;
	const busy = save.isPending || workflow.isPending || (Boolean(recordId) && detail.isFetching);
	const record = detail.data;
	const current = record?.versions.find(({ version }) => version === record.currentVersion);
	const selected =
		record?.versions.find(({ version }) => version === selectedVersion) ?? current ?? record?.versions[0];
	const baseline = record?.versions.find(({ version }) => version === selected?.baseVersion) ?? current;
	const needsHistoryDefinition = Boolean(
		(selected && selected.definitionVersion !== object.currentVersion) ||
			(baseline && baseline.definitionVersion !== object.currentVersion),
	);
	const historyDefinitions = useQuery({
		queryKey: [...queryKey, "object-definition", scope.domainId, scope.objectCode],
		queryFn: ({ signal }) => getBusinessObjectDefinitions(scope, signal),
		enabled: needsHistoryDefinition,
		gcTime: 0,
		retry: false,
	});
	const hasActiveChange = record?.versions.some(activeWorkflow);
	const ownsSelected = selected?.authorId != null && selected.authorId === domain.actorId;
	const editable = canEdit && ownsSelected && selected?.status === "DRAFT";
	const reviewable =
		domain.recordPermissions.review && Boolean(domain.actorId) && !ownsSelected && selected?.status === "IN_REVIEW";
	const publishable = domain.recordPermissions.publish && selected?.status === "APPROVED";
	const restorable = (record?.versions ?? [])
		.filter(
			({ status, operation: versionOperation }) =>
				(status === "PUBLISHED" || status === "SUPERSEDED") && versionOperation !== "RETIRE",
		)
		.map(({ version }) => version);
	const openRecord = (row: BusinessRecordSummary) => {
		setNotice(undefined);
		setSelectedVersion(row.workflowVersion ?? row.currentVersion ?? undefined);
		setRecordId(row.id);
	};
	const startEditor = (mode: Editor) => {
		setNotice(undefined);
		save.reset();
		setEditor(mode);
	};
	const startOperation = (command: Operation) => {
		setNotice(undefined);
		workflow.reset();
		setOperation(command);
	};
	const transition = (action: DefinitionAction) => {
		if (record && selected) startOperation({ kind: "transition", action, id: record.id, version: selected });
	};
	const lifecycle = (action: "retire" | "restore") => {
		if (record?.currentVersion != null)
			startOperation({
				kind: "lifecycle",
				action,
				id: record.id,
				baseVersion: record.currentVersion,
				requestId: crypto.randomUUID(),
				targets: restorable,
			});
	};
	const revise = (source: BusinessRecordVersion) => {
		if (record) startEditor({ kind: "revise", record, source, requestId: crypto.randomUUID() });
	};
	const close = () => {
		setRecordId(undefined);
		setSelectedVersion(undefined);
		setEditor(undefined);
	};
	const refresh = () => {
		setEditor(undefined);
		setOperation(undefined);
		void client.invalidateQueries({ queryKey: listKey });
		void client.invalidateQueries({ queryKey: [...queryKey, "business-objects", scope.domainId] });
	};
	const columns: CompactColumns<BusinessRecordSummary> = [
		{ title: businessKeyField?.label ?? "业务主键", dataIndex: "businessKey", width: 170 },
		...(departmentField
			? [
					{
						title: departmentField.label,
						dataIndex: "ownerDepartmentCode",
						width: 145,
						render: (value: string | null) => formatBusinessValue(value),
					},
				]
			: []),
		{
			title: classificationField?.label ?? "数据密级",
			dataIndex: "classification",
			width: 105,
			render: (value: string) => formatBusinessValue(value, true),
		},
		{
			title: "记录状态",
			dataIndex: "recordStatus",
			width: 105,
			render: (status: BusinessRecordStatus | null) =>
				status === "ACTIVE" ? <Tag color="green">生效</Tag> : <Tag>{status === "RETIRED" ? "退役" : "尚未生效"}</Tag>,
		},
		{
			title: "生效版本",
			dataIndex: "currentVersion",
			width: 100,
			render: (version: number | null) => (version == null ? "—" : `V${version}`),
		},
		{
			title: "最新变更",
			dataIndex: "workflowStatus",
			width: 120,
			render: (status: BusinessRecordSummary["workflowStatus"]) => <RecordWorkflowStatus status={status} />,
		},
		{
			title: "操作",
			key: "open",
			width: 115,
			render: (_, row) => (
				<Button type="link" size="small" aria-label={`查看记录 ${row.businessKey}`} onClick={() => openRecord(row)}>
					查看记录
				</Button>
			),
		},
	];
	const editorVersion =
		editor?.kind === "edit" ? editor.version : editor?.kind === "revise" ? editor.source : undefined;
	const editorDepartment = editor && editor.kind !== "create" ? editor.record.ownerDepartmentCode : undefined;
	const editorValues = editorVersion && {
		...editorVersion.values,
		...(departmentField && editorDepartment && !(departmentField.code in editorVersion.values)
			? { [departmentField.code]: editorDepartment }
			: {}),
	};
	return (
		<div className="space-y-4">
			<div className="flex flex-wrap items-center justify-between gap-3">
				<h2 className="m-0 text-base font-semibold">{object.name}记录</h2>
				<div className="flex w-full flex-wrap items-center gap-2 sm:w-auto">
					<div className="w-full sm:w-56">
						<Input.Search
							aria-label="搜索业务主键"
							placeholder="搜索业务主键"
							onSearch={(value) => {
								setKeyword(value.trim());
								setPage(1);
							}}
							allowClear
						/>
					</div>
					{canEdit && (
						<Button type="primary" onClick={() => startEditor({ kind: "create", requestId: crypto.randomUUID() })}>
							新增记录
						</Button>
					)}
				</div>
			</div>
			{domain.recordPermissions.edit && !canEdit && (
				<Alert showIcon type="info" message="当前账号的密级权限不足以新增此对象的记录。" />
			)}
			{records.isError ? (
				<BusinessActionError error={records.error} operation="主数据记录加载" onRetry={() => void records.refetch()} />
			) : (
				<CompactTable
					rowKey="id"
					columns={columns}
					dataSource={records.data?.items ?? []}
					autoSort={false}
					loading={records.isFetching}
					scroll={{ x: departmentField ? 860 : 715 }}
					pagination={{
						current: page,
						pageSize: size,
						total: records.data?.total ?? 0,
						showSizeChanger: true,
						onChange: (nextPage, nextSize) => {
							setPage(nextSize === size ? nextPage : 1);
							setSize(nextSize);
						},
					}}
					locale={{ emptyText: records.isPending ? null : "暂无符合条件的主数据记录" }}
				/>
			)}
			<Drawer
				open={Boolean(recordId || editor)}
				title={editor?.kind === "create" ? `新增${object.name}记录` : `${object.name}记录详情`}
				width="min(1120px, 100vw)"
				onClose={close}
				closable={!busy && !editor}
				maskClosable={!busy && !editor}
				keyboard={!busy && !editor}
			>
				<div className="space-y-4">
					{notice && (
						<Alert
							showIcon
							type="success"
							message={
								notice.generatedCode && notice.generatedCode !== record?.businessKey
									? `${notice.message}，业务编码 ${notice.generatedCode}`
									: notice.message
							}
						/>
					)}
					{editor ? (
						<>
							{save.error && <BusinessActionError error={save.error} operation="保存草稿" onRefresh={refresh} />}
							<BusinessRecordEditor
								key={`${editor.kind}-${editorVersion?.version ?? "new"}`}
								definition={definition}
								initialValues={
									editorVersion &&
									editorValues && { values: editorValues, classification: editorVersion.classification }
								}
								classificationOptions={classificationOptions}
								queryKey={queryKey}
								problem={readBusinessProblem(save.error)}
								lockedKey={editor.kind !== "create"}
								busy={save.isPending}
								onSave={(input) => save.mutate({ mode: editor, input })}
								onCancel={() => setEditor(undefined)}
							/>
						</>
					) : detail.isError ? (
						<BusinessActionError error={detail.error} operation="记录详情加载" onRetry={() => void detail.refetch()} />
					) : record ? (
						<>
							<div className="flex flex-wrap gap-2">
								<Button disabled={busy} onClick={() => void detail.refetch()}>
									刷新
								</Button>
								{editable && selected && selected.operation === "UPSERT" && (
									<Button disabled={busy} onClick={() => startEditor({ kind: "edit", record, version: selected })}>
										编辑草稿
									</Button>
								)}
								{editable && (
									<Button disabled={busy} type="primary" onClick={() => transition("submit")}>
										提交审核
									</Button>
								)}
								{reviewable && (
									<Button disabled={busy} type="primary" onClick={() => transition("approve")}>
										审核通过
									</Button>
								)}
								{reviewable && (
									<Button disabled={busy} danger onClick={() => transition("reject")}>
										驳回
									</Button>
								)}
								{publishable && (
									<Button disabled={busy} type="primary" onClick={() => transition("publish")}>
										发布生效
									</Button>
								)}
								{canEdit && !hasActiveChange && current && record.recordStatus === "ACTIVE" && (
									<Button disabled={busy} onClick={() => revise(current)}>
										修订记录
									</Button>
								)}
								{canEdit &&
									!hasActiveChange &&
									ownsSelected &&
									selected?.status === "REJECTED" &&
									selected.operation === "UPSERT" && (
										<Button disabled={busy} onClick={() => revise(selected)}>
											复制驳回草稿
										</Button>
									)}
								{canEdit && !hasActiveChange && record.recordStatus === "ACTIVE" && (
									<Button disabled={busy} onClick={() => lifecycle("retire")}>
										申请退役
									</Button>
								)}
								{canEdit && !hasActiveChange && record.recordStatus === "RETIRED" && restorable.length > 0 && (
									<Button disabled={busy} onClick={() => lifecycle("restore")}>
										申请恢复
									</Button>
								)}
							</div>
							{needsHistoryDefinition && historyDefinitions.isPending ? (
								<Spin />
							) : (
								<>
									{needsHistoryDefinition && historyDefinitions.isError && (
										<BusinessActionError
											error={historyDefinitions.error}
											operation="历史对象定义加载"
											onRetry={() => void historyDefinitions.refetch()}
										/>
									)}
									<BusinessRecordHistory
										record={record}
										definition={definition}
										definitionVersion={object.currentVersion}
										historyDefinitions={historyDefinitions.data?.versions}
										selected={selected}
										onSelect={setSelectedVersion}
									/>
								</>
							)}
						</>
					) : recordId ? (
						<Spin />
					) : null}
				</div>
			</Drawer>
			{operation && (
				<OperationDialog
					operation={operation}
					busy={workflow.isPending}
					error={workflow.error}
					onCancel={() => setOperation(undefined)}
					onRefresh={refresh}
					onApply={(comment, targetVersion) => workflow.mutate({ command: operation, comment, targetVersion })}
				/>
			)}
		</div>
	);
}
