import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Form, Input, Modal, Select, Spin, Tag } from "antd";
import { useState } from "react";
import {
	type BusinessObjectScope,
	getBusinessObjectDefinitions,
	transitionBusinessObjectDefinition,
} from "@/api/services/masterDataBusinessService";
import type {
	DefinitionAction,
	DefinitionStatus,
	DefinitionVersion,
	ObjectDefinitionCatalog,
} from "@/api/services/masterDataDefinitionService";
import { type CompactColumns, CompactTable } from "@/components/table";
import { classificationLabel } from "@/utils/customerDisplayLabels";
import { ObjectDefinitionRequestError } from "./ObjectDefinitionRequestError";
import { ObjectDefinitionVersionDetails, versionTime } from "./ObjectDefinitionVersionDetails";

const statuses: Record<DefinitionStatus, { label: string; color?: string }> = {
	DRAFT: { label: "草稿" },
	IN_REVIEW: { label: "待审核", color: "blue" },
	APPROVED: { label: "审核通过", color: "cyan" },
	REJECTED: { label: "已驳回", color: "red" },
	PUBLISHED: { label: "已发布", color: "green" },
	SUPERSEDED: { label: "历史版本" },
};

export function StatusTag({ status }: { status: DefinitionStatus }) {
	const { label, color } = statuses[status];
	return <Tag color={color}>{label}</Tag>;
}

const actions = {
	submit: { label: "提交审核", question: "未配置审核节点时，提交后自动通过。" },
	approve: { label: "审核通过", question: "确认当前字段和业务主键符合发布要求。" },
	reject: { label: "驳回", question: "请说明本次审核未通过的原因。" },
	publish: { label: "发布", question: "发布后，此版本将成为当前正式定义。" },
} satisfies Record<DefinitionAction, { label: string; question: string }>;

type PendingAction = { action: DefinitionAction; version: DefinitionVersion };
/** Where the edit page starts: an existing draft (`version`), a copy of a version (`from`), or the current version. */
export type DraftTarget = { version?: number; from?: number };

function WorkflowDialog({
	pending,
	busy,
	error,
	onConfirm,
	onCancel,
	onRefresh,
}: {
	pending: PendingAction;
	busy: boolean;
	error: Error | null;
	onConfirm: (comment?: string) => void;
	onCancel: () => void;
	onRefresh: () => void;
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
				{error && <ObjectDefinitionRequestError operation={label} error={error} onRefresh={onRefresh} />}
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

export const objectDefinitionKey = (queryKey: readonly unknown[], scope: BusinessObjectScope) => [
	...queryKey,
	"object-definition",
	scope.domainId,
	scope.objectCode,
];

export const useObjectDefinitionCatalog = (queryKey: readonly unknown[], scope: BusinessObjectScope) =>
	useQuery({
		queryKey: objectDefinitionKey(queryKey, scope),
		queryFn: ({ signal }) => getBusinessObjectDefinitions(scope, signal),
		gcTime: 0,
		retry: false,
		refetchOnWindowFocus: false,
	});

export const sortedVersions = (catalog?: ObjectDefinitionCatalog) =>
	[...(catalog?.versions ?? [])].sort((left, right) => right.version - left.version);

/** The newest draft the signed-in maintainer may continue editing. */
export const ownDraft = (catalog?: ObjectDefinitionCatalog) =>
	catalog?.permissions.edit
		? sortedVersions(catalog).find((version) => version.status === "DRAFT" && version.authorId === catalog.actorId)
		: undefined;

export function ObjectDefinitionsPanel({
	queryKey,
	scope,
	name,
	selectedVersion,
	onSelectVersion,
	onEdit,
}: {
	queryKey: readonly unknown[];
	scope: BusinessObjectScope;
	name: string;
	selectedVersion?: number;
	onSelectVersion: (version: number) => void;
	onEdit: (target: DraftTarget) => void;
}) {
	const queryClient = useQueryClient();
	const definitionKey = objectDefinitionKey(queryKey, scope);
	const [compareVersion, setCompareVersion] = useState<number | null>();
	const [pending, setPending] = useState<PendingAction | null>(null);
	const [notice, setNotice] = useState<string>();
	const catalog = useObjectDefinitionCatalog(queryKey, scope);
	const selectVersion = (version: number) => {
		onSelectVersion(version);
		setCompareVersion(undefined);
	};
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
		return (
			<ObjectDefinitionRequestError
				operation="加载对象定义"
				error={catalog.error}
				onRetry={() => void catalog.refetch()}
			/>
		);
	}
	if (!catalog.data) return <Spin />;
	const data = catalog.data;
	const versions = sortedVersions(data);
	const current = versions.find(({ version }) => version === data.currentVersion);
	const selected = versions.find(({ version }) => version === selectedVersion) ?? current ?? versions[0];
	const defaultComparison =
		current && selected && current.version < selected.version
			? current.version
			: selected && versions.find(({ version }) => version < selected.version)?.version;
	const comparison = compareVersion === undefined ? defaultComparison : compareVersion;
	const baseline = versions.find(({ version }) => version === comparison);
	const minimum = selected?.definition.minimumClassification ?? "INTERNAL";
	const previousMinimum = baseline?.definition.minimumClassification ?? "INTERNAL";
	const busy = workflow.isPending || catalog.isFetching;
	const permissions = data.permissions;
	const draft = ownDraft(data);
	const reviewable = permissions.review
		? versions.filter((version) => version.status === "IN_REVIEW" && version.authorId !== data.actorId)
		: [];
	const publishable = permissions.publish ? versions.filter((version) => version.status === "APPROVED") : [];
	const [reviewVersion] = reviewable;
	const [publishVersion] = publishable;
	const canEdit = selected && selected === draft;
	const canReview = selected && reviewable.includes(selected);
	const canPublish = selected && publishable.includes(selected);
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
		<div className="space-y-4">
			{notice && <Alert type="success" showIcon message={notice} />}
			<div className="flex flex-wrap items-center justify-between gap-2">
				<h2 className="m-0 text-base font-semibold">版本历史</h2>
				<div className="flex flex-wrap items-center gap-2">
					<Button disabled={busy} loading={catalog.isFetching} onClick={() => void catalog.refetch()}>
						刷新版本
					</Button>
					{permissions.edit &&
						(draft ? (
							<Button type="primary" disabled={busy} onClick={() => onEdit({ version: draft.version })}>
								编辑草稿
							</Button>
						) : (
							<Button type="primary" disabled={busy} onClick={() => onEdit({})}>
								新建草稿
							</Button>
						))}
					{permissions.review && (
						<Button
							disabled={busy || !reviewVersion}
							onClick={() => reviewVersion && selectVersion(reviewVersion.version)}
						>
							待审核（{reviewable.length}）
						</Button>
					)}
					{permissions.publish && (
						<Button
							disabled={busy || !publishVersion}
							onClick={() => publishVersion && selectVersion(publishVersion.version)}
						>
							待发布（{publishable.length}）
						</Button>
					)}
					{!permissions.edit && !permissions.review && !permissions.publish && (
						<span className="text-sm text-gray-500">当前账号可查看已发布版本。</span>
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
				<section className="space-y-4" aria-label={`${name} V${selected.version} 字段定义`}>
					<div className="flex flex-wrap items-center justify-between gap-2">
						<div className="flex flex-wrap items-center gap-2">
							<h2 className="m-0 text-base font-semibold">V{selected.version} 字段定义</h2>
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
								<Button disabled={busy} onClick={() => startWorkflow("submit", selected)}>
									提交审核
								</Button>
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
							{selected.status === "REJECTED" && permissions.edit && (
								<Button disabled={busy} onClick={() => onEdit({ from: selected.version })}>
									复制为草稿
								</Button>
							)}
						</div>
					</div>
					<p className="m-0 text-sm">
						最低数据密级：{classificationLabel(minimum)}
						{baseline && previousMinimum !== minimum && `（原值 ${classificationLabel(previousMinimum)}）`}
					</p>
					<ObjectDefinitionVersionDetails version={selected} baseline={baseline} />
				</section>
			)}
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
					onRefresh={() => {
						setPending(null);
						void catalog.refetch();
					}}
				/>
			)}
		</div>
	);
}
