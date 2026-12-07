import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Drawer, Form, Input, Modal, Select, Spin, Tag } from "antd";
import { isAxiosError } from "axios";
import { useState } from "react";
import {
	type BusinessObjectScope,
	createBusinessObjectDefinitionVersion,
	getBusinessObjectDefinitions,
	listBusinessObjectTemplates,
	transitionBusinessObjectDefinition,
	updateBusinessObjectDefinitionVersion,
} from "@/api/services/masterDataBusinessService";
import type {
	DefinitionAction,
	DefinitionStatus,
	DefinitionVersion,
	ObjectDefinition,
} from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { classificationLabel } from "@/utils/customerDisplayLabels";
import { ProjectArchiveDefinitionEditor } from "./ProjectArchiveDefinitionEditor";
import { ProjectArchiveVersionDetails, versionTime } from "./ProjectArchiveVersionDetails";

const statuses: Record<DefinitionStatus, { label: string; color?: string }> = {
	DRAFT: { label: "草稿" },
	IN_REVIEW: { label: "待审核", color: "blue" },
	APPROVED: { label: "审核通过", color: "cyan" },
	REJECTED: { label: "已驳回", color: "red" },
	PUBLISHED: { label: "已发布", color: "green" },
	SUPERSEDED: { label: "历史版本" },
};

function StatusTag({ status }: { status: DefinitionStatus }) {
	const { label, color } = statuses[status];
	return <Tag color={color}>{label}</Tag>;
}

const actions = {
	submit: { label: "提交审核", question: "提交后，此版本将等待审核。" },
	approve: { label: "审核通过", question: "确认当前字段和业务主键符合发布要求。" },
	reject: { label: "驳回", question: "请说明本次审核未通过的原因。" },
	publish: { label: "发布", question: "发布后，此版本将成为当前正式定义。" },
} satisfies Record<DefinitionAction, { label: string; question: string }>;

type PendingAction = { action: DefinitionAction; version: DefinitionVersion };
type Editor = { kind: "template" } | { kind: "copy" | "edit"; version: DefinitionVersion };

function RequestError({ error, operation, onRetry }: { error: Error; operation: string; onRetry?: () => void }) {
	const response = isAxiosError<{ code?: string; detail?: string }>(error) ? error.response : undefined;
	const status = response?.status;
	const code = response?.data?.code;
	let message = `${operation}失败，请重试。`;
	if (status === 403) message = "当前账号无权执行此操作，请联系管理员。";
	if (code === "MDM_OBJECT_SELF_REVIEW") message = "请由其他有审核权限的人员处理此版本。";
	if (status === 404) message = "该版本不存在，请刷新版本列表。";
	if (status === 409)
		message = "版本已发生变化，请退出当前操作并刷新版本。若正式版本已更新，请基于当前正式版本新建草稿。";
	if (code === "MDM_OBJECT_INCOMPATIBLE_DEFINITION") {
		message = "本次变更与正式版本不兼容。已发布字段须保留，且不能更改类型或引用目录、收紧字段约束。新增字段须为可选。";
	}
	if (status === 400) {
		message = response?.data?.detail ?? "定义或审核意见不符合要求，请检查输入后重试。";
	}
	if (status === 503) message = "主数据服务暂不可用，请稍后重试。";
	return (
		<Alert
			showIcon
			type={status === 403 || status === 409 ? "warning" : "error"}
			message={message}
			action={onRetry && status !== 403 ? <Button onClick={onRetry}>重试</Button> : undefined}
		/>
	);
}

function WorkflowDialog({
	pending,
	busy,
	error,
	onConfirm,
	onCancel,
}: {
	pending: PendingAction;
	busy: boolean;
	error: Error | null;
	onConfirm: (comment?: string) => void;
	onCancel: () => void;
}) {
	const [form] = Form.useForm<{ comment?: string }>();
	const { action, version } = pending;
	const { label, question } = actions[action];
	return (
		<Modal
			open
			title={`${label} V${version.version}`}
			okText={label}
			cancelText="取消"
			confirmLoading={busy}
			cancelButtonProps={{ disabled: busy }}
			closable={!busy}
			maskClosable={false}
			keyboard={!busy}
			onOk={() => form.submit()}
			onCancel={onCancel}
		>
			<div className="space-y-3">
				<p>{question}</p>
				{error && <RequestError operation={label} error={error} />}
				<Form
					form={form}
					layout="vertical"
					disabled={busy}
					onFinish={({ comment }) => onConfirm(comment?.trim() || undefined)}
				>
					{(action === "approve" || action === "reject") && (
						<Form.Item
							name="comment"
							label="审核意见"
							rules={action === "reject" ? [{ required: true, whitespace: true, message: "请输入驳回原因" }] : []}
						>
							<Input.TextArea rows={3} maxLength={1000} />
						</Form.Item>
					)}
				</Form>
			</div>
		</Modal>
	);
}

export function ProjectArchiveDefinitionsPanel({
	queryKey,
	scope,
	name,
	domainName,
}: {
	queryKey: readonly unknown[];
	scope: BusinessObjectScope;
	name: string;
	domainName: string;
}) {
	const queryClient = useQueryClient();
	const definitionKey = [...queryKey, "object-definition", scope.domainId, scope.objectCode];
	const isProject = scope.objectCode === "PROJECT_ARCHIVE";
	const [open, setOpen] = useState(false);
	const [selectedVersion, setSelectedVersion] = useState<number>();
	const [compareVersion, setCompareVersion] = useState<number | null>();
	const [editor, setEditor] = useState<Editor | null>(null);
	const [pending, setPending] = useState<PendingAction | null>(null);
	const [notice, setNotice] = useState<string>();
	const catalog = useQuery({
		queryKey: definitionKey,
		queryFn: ({ signal }) => getBusinessObjectDefinitions(scope, signal),
		gcTime: 0,
		retry: false,
		refetchOnWindowFocus: false,
	});
	const template = useQuery({
		queryKey: [...queryKey, "business-object-template", scope.domainId, scope.objectCode],
		queryFn: async ({ signal }) => {
			const presets = await listBusinessObjectTemplates(scope.domainId, signal);
			const preset = presets.find(({ objectCode }) => objectCode === scope.objectCode);
			if (!preset) throw new Error("项目档案模板不可用");
			return preset.definition;
		},
		enabled: open && editor?.kind === "template" && Boolean(catalog.data?.permissions.edit),
		gcTime: 0,
		retry: false,
	});
	const selectVersion = (version: number) => {
		setSelectedVersion(version);
		setCompareVersion(undefined);
	};
	const save = useMutation({
		mutationFn: (definition: ObjectDefinition) =>
			editor?.kind === "edit"
				? updateBusinessObjectDefinitionVersion(scope, editor.version, definition)
				: createBusinessObjectDefinitionVersion(scope, definition),
		onSuccess: async ({ version }) => {
			setEditor(null);
			selectVersion(version);
			setNotice(`V${version} 草稿已保存`);
			await queryClient.invalidateQueries({ queryKey: definitionKey });
		},
	});
	const workflow = useMutation({
		mutationFn: ({ action, version, comment }: PendingAction & { comment?: string }) =>
			transitionBusinessObjectDefinition(scope, version, action, comment),
		onSuccess: async (version) => {
			setPending(null);
			selectVersion(version.version);
			setNotice(`V${version.version} ${statuses[version.status].label}`);
			await Promise.all([
				queryClient.invalidateQueries({ queryKey: definitionKey }),
				queryClient.invalidateQueries({ queryKey: [...queryKey, "business-objects", scope.domainId] }),
			]);
		},
	});
	if (catalog.isError && !catalog.isFetching) {
		return <RequestError operation="加载对象定义" error={catalog.error} onRetry={() => void catalog.refetch()} />;
	}
	const data = catalog.data;
	const versions = [...(data?.versions ?? [])].sort((left, right) => right.version - left.version);
	const current = versions.find(({ version }) => version === data?.currentVersion);
	const selected = versions.find(({ version }) => version === selectedVersion) ?? current ?? versions[0];
	const defaultComparison =
		current && selected && current.version < selected.version
			? current.version
			: selected && versions.find(({ version }) => version < selected.version)?.version;
	const comparison = compareVersion === undefined ? defaultComparison : compareVersion;
	const baseline = versions.find(({ version }) => version === comparison);
	const defaultMinimum = isProject ? "SECRET" : "INTERNAL";
	const minimum = selected?.definition.minimumClassification ?? defaultMinimum;
	const previousMinimum = baseline?.definition.minimumClassification ?? defaultMinimum;
	const editorDefinition = editor?.kind === "template" ? template.data : editor?.version.definition;
	const busy = save.isPending || workflow.isPending || catalog.isFetching;
	const permissions = data?.permissions;
	const editable = permissions?.edit
		? versions.filter((version) => version.status === "DRAFT" && version.authorId === data?.actorId)
		: [];
	const reviewable = permissions?.review
		? versions.filter((version) => version.status === "IN_REVIEW" && version.authorId !== data?.actorId)
		: [];
	const publishable = permissions?.publish ? versions.filter((version) => version.status === "APPROVED") : [];
	const [draft] = editable;
	const [reviewVersion] = reviewable;
	const [publishVersion] = publishable;
	const canEdit = selected && editable.includes(selected);
	const canReview = selected && reviewable.includes(selected);
	const canPublish = selected && publishable.includes(selected);
	const openVersion = (version: number) => {
		selectVersion(version);
		setOpen(true);
	};
	const startEditor = (next: Editor) => {
		setNotice(undefined);
		save.reset();
		if (next.kind === "edit") selectVersion(next.version.version);
		setOpen(true);
		setEditor(next);
	};
	const draftSource = current ?? (!isProject ? versions[0] : undefined);
	const startNewDraft = () => {
		if (draftSource) startEditor({ kind: "copy", version: draftSource });
		else if (isProject) startEditor({ kind: "template" });
	};
	const startWorkflow = (action: DefinitionAction, version: DefinitionVersion) => {
		setNotice(undefined);
		workflow.reset();
		setPending({ action, version });
	};
	const versionColumns: CompactColumns<DefinitionVersion> = [
		{ title: "版本", dataIndex: "version", width: 90, render: (version: number) => `V${version}` },
		{
			title: "状态",
			dataIndex: "status",
			width: 105,
			render: (status: DefinitionStatus) => <StatusTag status={status} />,
		},
		{ title: "最近更新", dataIndex: "updatedAt", width: 160, render: versionTime },
		{ title: "发布时间", dataIndex: "publishedAt", width: 160, render: versionTime },
		{
			title: "操作",
			key: "open",
			width: 100,
			render: (_, { version }) => (
				<Button
					type="link"
					size="small"
					disabled={busy}
					aria-label={`查看版本 V${version}`}
					onClick={() => selectVersion(version)}
				>
					查看
				</Button>
			),
		},
	];
	return (
		<>
			{data && (
				<div className="mb-4 flex flex-wrap items-center justify-between gap-2">
					<h2 className="m-0 text-base font-semibold">{name}定义</h2>
					<div className="flex flex-wrap items-center gap-2">
						{permissions?.edit && (
							<Button type="primary" disabled={busy || (!draftSource && !isProject)} onClick={startNewDraft}>
								新建草稿
							</Button>
						)}
						{draft && (
							<Button disabled={busy} onClick={() => startEditor({ kind: "edit", version: draft })}>
								编辑草稿
							</Button>
						)}
						{permissions?.review && (
							<Button
								type={permissions.edit ? "default" : "primary"}
								disabled={busy || !reviewVersion}
								onClick={() => reviewVersion && openVersion(reviewVersion.version)}
							>
								待审核（{reviewable.length}）
							</Button>
						)}
						{permissions?.publish && (
							<Button
								disabled={busy || !publishVersion}
								onClick={() => publishVersion && openVersion(publishVersion.version)}
							>
								待发布（{publishable.length}）
							</Button>
						)}
						{!permissions?.edit && !permissions?.review && !permissions?.publish && (
							<span className="text-sm text-gray-500">当前账号可查看已发布版本。</span>
						)}
					</div>
				</div>
			)}
			<CompactTable
				rowKey="objectCode"
				columns={[
					{ title: "对象名称", key: "name", width: 180, render: () => current?.definition.name ?? name },
					{ title: "对象编码", dataIndex: "objectCode", width: 155 },
					{ title: "数据域", key: "domain", width: 145, render: () => domainName },
					{
						title: "正式版本",
						dataIndex: "currentVersion",
						width: 110,
						render: (value: number | null) => (value == null ? "尚未发布" : <Tag color="green">V{value}</Tag>),
					},
					{
						title: "操作",
						key: "open",
						width: 120,
						render: () => (
							<Button type="link" onClick={() => setOpen(true)}>
								查看定义
							</Button>
						),
					},
				]}
				dataSource={data ? [data] : []}
				autoSort={false}
				loading={catalog.isFetching}
				pagination={false}
				scroll={{ x: 710 }}
				locale={{ emptyText: catalog.isPending ? null : "暂无可查看的业务对象" }}
			/>
			<Drawer
				open={open}
				title={`${name}定义`}
				width="min(1120px, 100vw)"
				closable={!editor && !busy}
				maskClosable={!editor && !busy}
				keyboard={!editor && !busy}
				onClose={() => setOpen(false)}
			>
				<div className="space-y-4">
					{notice && <Alert type="success" showIcon message={notice} />}
					{editor ? (
						<>
							<h3 className="m-0 text-base font-semibold">
								{editor.kind === "edit" ? `编辑 V${editor.version.version} 草稿` : `新建${name}草稿`}
							</h3>
							{save.error && <RequestError operation="保存草稿" error={save.error} />}
							{editorDefinition ? (
								<ProjectArchiveDefinitionEditor
									definition={editorDefinition}
									project={isProject}
									saving={save.isPending}
									onSave={(definition) => save.mutate(definition)}
									onCancel={() => setEditor(null)}
								/>
							) : (
								<>
									{template.isError ? (
										<RequestError
											operation="加载项目档案模板"
											error={template.error}
											onRetry={() => void template.refetch()}
										/>
									) : (
										<Spin />
									)}
									<Button onClick={() => setEditor(null)}>取消编辑</Button>
								</>
							)}
						</>
					) : (
						<>
							<div className="flex flex-wrap items-center justify-between gap-2">
								<h3 className="m-0 text-base font-semibold">版本历史</h3>
								<div className="flex flex-wrap gap-2">
									<Button disabled={busy} loading={catalog.isFetching} onClick={() => void catalog.refetch()}>
										刷新版本
									</Button>
									{permissions?.edit && (
										<Button type="primary" disabled={busy || (!draftSource && !isProject)} onClick={startNewDraft}>
											新建草稿
										</Button>
									)}
								</div>
							</div>
							<CompactTable
								rowKey="version"
								columns={versionColumns}
								dataSource={versions}
								autoSort={false}
								loading={catalog.isFetching}
								pagination={versions.length > 6 ? { defaultPageSize: 6 } : false}
								scroll={{ x: 620 }}
								locale={{ emptyText: "暂无可查看的版本" }}
							/>
							{selected && (
								<>
									<div className="flex flex-wrap items-center justify-between gap-2">
										<div className="flex flex-wrap items-center gap-2">
											<h3 className="m-0 text-base font-semibold">V{selected.version} 字段定义</h3>
											<StatusTag status={selected.status} />
											{versions.length > 1 && (
												<Select
													aria-label="对比版本"
													className="min-w-36"
													value={baseline?.version ?? null}
													options={[
														{ value: null, label: "不对比" },
														...versions
															.filter(({ version }) => version !== selected.version)
															.map(({ version }) => ({ value: version, label: `对比 V${version}` })),
													]}
													onChange={setCompareVersion}
												/>
											)}
										</div>
										<div className="flex flex-wrap items-center gap-2">
											{canEdit && (
												<>
													<Button disabled={busy} onClick={() => startEditor({ kind: "edit", version: selected })}>
														编辑草稿
													</Button>
													<Button disabled={busy} onClick={() => startWorkflow("submit", selected)}>
														提交审核
													</Button>
												</>
											)}
											{canReview && (
												<>
													<Button disabled={busy} onClick={() => startWorkflow("approve", selected)}>
														审核通过
													</Button>
													<Button danger disabled={busy} onClick={() => startWorkflow("reject", selected)}>
														驳回
													</Button>
												</>
											)}
											{canPublish && (
												<Button type="primary" disabled={busy} onClick={() => startWorkflow("publish", selected)}>
													发布
												</Button>
											)}
											{selected.status === "REJECTED" && permissions?.edit && (
												<Button disabled={busy} onClick={() => startEditor({ kind: "copy", version: selected })}>
													复制为草稿
												</Button>
											)}
										</div>
									</div>
									<p className="m-0 text-sm">
										最低数据密级：{classificationLabel(minimum)}
										{baseline && previousMinimum !== minimum && `（原值 ${classificationLabel(previousMinimum)}）`}
									</p>
									<ProjectArchiveVersionDetails version={selected} baseline={baseline} />
								</>
							)}
						</>
					)}
				</div>
			</Drawer>
			{pending && (
				<WorkflowDialog
					pending={pending}
					busy={workflow.isPending}
					error={workflow.error}
					onConfirm={(comment) => workflow.mutate({ ...pending, comment })}
					onCancel={() => {
						setPending(null);
						if (workflow.isError) void catalog.refetch();
					}}
				/>
			)}
		</>
	);
}
