import { Alert, Button, Card, Form, Input, Modal, Space, Tag } from "antd";
import { useCallback, useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { actionColumn, CompactTable } from "@/components/table";
import { useUserInfo, useUserRoles } from "@/store/userStore";
import {
	canReviewDocumentFile,
	canWithdrawDocumentFile,
	extractDocumentErrorMessage,
	renderDocumentApprovalTag,
	resolveDocumentActor,
	StandardDocumentFiles,
} from "./StandardDocumentFiles";
import {
	approveDocumentFile,
	createDocumentGroup,
	type DocumentFile,
	type DocumentGroup,
	type DocumentGroups,
	listDocumentGroups,
	listPendingDocumentFiles,
	rejectDocumentFile,
	withdrawDocumentFile,
} from "./standardDocumentsApi";

export function StandardDocumentsPanel({
	canManage,
	hideHeader = false,
	createSignal = 0,
}: {
	canManage: boolean;
	hideHeader?: boolean;
	createSignal?: number;
}) {
	const userInfo = useUserInfo();
	const rawRoles = useUserRoles();
	const actor = useMemo(() => resolveDocumentActor(userInfo, rawRoles), [userInfo, rawRoles]);
	const [request, setRequest] = useState({ keyword: "", domain: "", page: 0, size: 10 });
	const { page, size } = request;
	const [data, setData] = useState<DocumentGroups>({ content: [], total: 0 });
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	const [creating, setCreating] = useState(false);
	const [saving, setSaving] = useState(false);
	const [saveError, setSaveError] = useState("");
	const [selected, setSelected] = useState<DocumentGroup | null>(null);
	const [pendingOpen, setPendingOpen] = useState(false);
	const [pendingFiles, setPendingFiles] = useState<DocumentFile[]>([]);
	const [pendingLoading, setPendingLoading] = useState(false);
	const [pendingError, setPendingError] = useState("");
	const [reviewTarget, setReviewTarget] = useState<{ file: DocumentFile; action: "approve" | "reject" } | null>(null);
	const [reviewComment, setReviewComment] = useState("");
	const [withdrawTarget, setWithdrawTarget] = useState<DocumentFile | null>(null);
	const [reviewBusy, setReviewBusy] = useState(false);
	const [form] = Form.useForm<{ code: string; name: string; domain?: string; version: string }>();

	const loadPending = useCallback(async () => {
		if (!canManage || typeof listPendingDocumentFiles !== "function") return;
		setPendingLoading(true);
		setPendingError("");
		try {
			const items = await listPendingDocumentFiles();
			setPendingFiles(Array.isArray(items) ? items : []);
		} catch (cause) {
			setPendingError(extractDocumentErrorMessage(cause, "待审批附件读取失败"));
		} finally {
			setPendingLoading(false);
		}
	}, [canManage]);

	useEffect(() => {
		if (canManage) {
			void loadPending();
		} else {
			setPendingFiles([]);
		}
	}, [canManage, loadPending]);

	const pendingCountByStandardId = useMemo(() => {
		const counts: Record<string, number> = {};
		for (const item of pendingFiles) {
			if (item.standardId) {
				counts[item.standardId] = (counts[item.standardId] || 0) + 1;
			}
		}
		return counts;
	}, [pendingFiles]);

	const submitPendingReview = async () => {
		if (!canManage || !reviewTarget || !reviewTarget.file.standardId) return;
		setReviewBusy(true);
		setPendingError("");
		try {
			if (reviewTarget.action === "approve") {
				await approveDocumentFile(reviewTarget.file.standardId, reviewTarget.file.id, reviewComment);
				toast.success("附件审批已通过");
			} else {
				await rejectDocumentFile(reviewTarget.file.standardId, reviewTarget.file.id, reviewComment);
				toast.success("附件申请已驳回");
			}
			setReviewTarget(null);
			setReviewComment("");
			await loadPending();
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, reviewTarget.action === "approve" ? "审批通过失败" : "审批驳回失败");
			setPendingError(msg);
			toast.error(msg);
		} finally {
			setReviewBusy(false);
		}
	};

	const submitPendingWithdraw = async () => {
		if (!canManage || !withdrawTarget || !withdrawTarget.standardId || typeof withdrawDocumentFile !== "function") return;
		setReviewBusy(true);
		setPendingError("");
		try {
			await withdrawDocumentFile(withdrawTarget.standardId, withdrawTarget.id);
			toast.success("已撤回附件申请");
			setWithdrawTarget(null);
			await loadPending();
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, "撤回申请失败");
			setPendingError(msg);
			toast.error(msg);
		} finally {
			setReviewBusy(false);
		}
	};

	useEffect(() => {
		if (createSignal > 0 && canManage) {
			form.resetFields();
			setSaveError("");
			setCreating(true);
		}
	}, [canManage, createSignal, form]);
	useEffect(() => {
		let active = true;
		setLoading(true);
		setError("");
		const fetchGroups = request.domain.trim()
			? listDocumentGroups(request.keyword, request.page, request.size, request.domain)
			: listDocumentGroups(request.keyword, request.page, request.size);
		void fetchGroups
			.then((next) => {
				if (active) setData(next);
			})
			.catch((cause) => {
				if (active) setError(cause instanceof Error ? cause.message : "标准文件分组读取失败");
			})
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, [request]);
	const save = async (values: { code: string; name: string; domain?: string; version: string }) => {
		setSaving(true);
		setSaveError("");
		try {
			await createDocumentGroup(values);
		} catch (cause) {
			setSaveError(cause instanceof Error ? cause.message : "标准分组保存失败");
			setSaving(false);
			return;
		}
		setSaving(false);
		setCreating(false);
		form.resetFields();
		setRequest((current) => ({ ...current }));
	};
	const columns = [
		{ title: "标准编码", dataIndex: "code" },
		{
			title: "标准名称",
			dataIndex: "name",
			render: (value: string, row: DocumentGroup) => {
				const pendingCount = canManage ? pendingCountByStandardId[row.id] || 0 : 0;
				return (
					<Space size={6} wrap>
						<span>{value}</span>
						{pendingCount > 0 ? (
							<Tag
								color="warning"
								style={{ cursor: "pointer", marginRight: 0 }}
								onClick={() => setSelected(row)}
							>
								待审 {pendingCount}
							</Tag>
						) : null}
					</Space>
				);
			},
		},
		{ title: "分类", dataIndex: "domain", render: (value?: string) => value || "—" },
		{ title: "当前版本", dataIndex: "currentVersion", render: (value?: string) => value || "—" },
		actionColumn<DocumentGroup>((row) => [{ key: "files", label: "文件管理", onClick: () => setSelected(row) }]),
	];
	return (
		<Card
			title={hideHeader ? undefined : "标准文件"}
			extra={
				hideHeader ? undefined : (
					<Button
						type="primary"
						disabled={!canManage}
						onClick={() => {
							form.resetFields();
							setSaveError("");
							setCreating(true);
						}}
					>
						新建分组
					</Button>
				)
			}
		>
			<p className="mb-4 text-sm text-text-secondary">按对应标准管理制度、规范和说明文件，保留上传版本与历史文件。</p>
			<Space wrap style={{ marginBottom: 16 }}>
				<Input.Search
					aria-label="搜索标准文件分组"
					placeholder="搜索标准编码或名称"
					allowClear
					style={{ width: 240, maxWidth: "100%" }}
					onSearch={(value) => {
						setRequest((current) => ({ ...current, keyword: value, page: 0 }));
					}}
				/>
				<Input.Search
					aria-label="按分类筛选标准文件分组"
					placeholder="按分类/域筛选"
					allowClear
					style={{ width: 180, maxWidth: "100%" }}
					onSearch={(value) => {
						setRequest((current) => ({ ...current, domain: value, page: 0 }));
					}}
				/>
				<Button
					onClick={() => {
						setRequest((current) => ({ ...current }));
						if (canManage) void loadPending();
					}}
					disabled={loading}
				>
					刷新
				</Button>
				{canManage ? (
					<Button
						onClick={() => {
							setPendingOpen(true);
							void loadPending();
						}}
					>
						<span>待审批附件</span>
						{pendingFiles.length > 0 ? (
							<Tag color="warning" style={{ marginLeft: 6, marginRight: 0 }}>
								{pendingFiles.length}
							</Tag>
						) : null}
					</Button>
				) : null}
			</Space>
			{error ? (
				<Alert
					type="error"
					showIcon
					message="标准文件分组读取失败"
					description={error}
					action={<Button onClick={() => setRequest((current) => ({ ...current }))}>重试</Button>}
				/>
			) : (
				<CompactTable<DocumentGroup>
					rowKey="id"
					columns={columns}
					dataSource={data.content}
					loading={loading}
					scroll={{ x: 640 }}
					locale={{ emptyText: "暂无标准文件分组" }}
					pagination={{
						current: page + 1,
						pageSize: size,
						total: data.total,
						showSizeChanger: true,
						pageSizeOptions: [10, 20, 50],
						onChange: (next, nextSize) => {
							setRequest((current) => ({ ...current, page: nextSize !== size ? 0 : next - 1, size: nextSize }));
						},
					}}
				/>
			)}
			<Modal
				title="新建标准文件分组"
				okText="保存"
				cancelText="取消"
				open={creating}
				confirmLoading={saving}
				okButtonProps={{ disabled: !canManage }}
				onCancel={() => setCreating(false)}
				onOk={() => form.submit()}
			>
				<Form form={form} layout="vertical" initialValues={{ version: "v1" }} onFinish={(values) => void save(values)}>
					<Form.Item
						name="code"
						label="标准编码"
						rules={[
							{ required: true, message: "请填写标准编码" },
							{ pattern: /^[A-Za-z][A-Za-z0-9_-]{0,63}$/, message: "使用字母开头的字母、数字、下划线或短横线" },
						]}
					>
						<Input />
					</Form.Item>
					<Form.Item name="name" label="标准名称" rules={[{ required: true, message: "请填写标准名称" }]}>
						<Input />
					</Form.Item>
					<Form.Item name="domain" label="分类">
						<Input />
					</Form.Item>
					<Form.Item name="version" label="标准版本" rules={[{ required: true, message: "请填写标准版本" }]}>
						<Input />
					</Form.Item>
				</Form>
				{saveError ? <Alert type="error" message={saveError} /> : null}
			</Modal>
			{selected ? (
				<StandardDocumentFiles
					key={selected.id}
					group={selected}
					canManage={canManage}
					onClose={() => {
						setSelected(null);
						if (canManage) void loadPending();
					}}
					onChanged={() => {
						if (canManage) void loadPending();
					}}
				/>
			) : null}
			{pendingOpen ? (
				<Card
					className="mt-4"
					size="small"
					title="待审批附件列表"
					data-testid="standard-documents-pending-panel"
					extra={
						<Space>
							<Button onClick={() => void loadPending()} loading={pendingLoading}>
								刷新
							</Button>
							<Button onClick={() => setPendingOpen(false)}>收起</Button>
						</Space>
					}
				>
					<div className="space-y-3">
						{pendingError ? <Alert type="error" showIcon message={pendingError} /> : null}
						<CompactTable<DocumentFile>
							rowKey="id"
							loading={pendingLoading}
							dataSource={pendingFiles}
							pagination={{ pageSize: 10 }}
							locale={{ emptyText: "当前无待审批附件" }}
							scroll={{ x: 740 }}
							columns={[
								{ title: "文件名称", dataIndex: "fileName", ellipsis: true },
								{ title: "版本", dataIndex: "version", width: 88, render: (v?: string) => v || "—" },
								{
									title: "状态",
									dataIndex: "approvalStatus",
									width: 120,
									render: (_: unknown, row: DocumentFile) => renderDocumentApprovalTag(row),
								},
								{ title: "提交人", dataIndex: "submittedBy", width: 110, render: (v?: string) => v || "—" },
								{ title: "变更说明", dataIndex: "changeReason", ellipsis: true, render: (v?: string) => v || "—" },
								actionColumn<DocumentFile>(
									(row) => {
										const allowWithdraw = canWithdrawDocumentFile(row, canManage, actor.login, actor.isAdmin);
										const allowReview = canReviewDocumentFile(row, canManage, actor.login);
										return [
											{
												key: "withdraw",
												label: "撤回申请",
												hidden: !allowWithdraw,
												disabled: reviewBusy || !row.standardId,
												onClick: () => {
													setPendingError("");
													setWithdrawTarget(row);
												},
											},
											{
												key: "approve",
												label: "通过",
												hidden: !allowReview,
												disabled: reviewBusy || !row.standardId,
												onClick: () => {
													setPendingError("");
													setReviewComment("");
													setReviewTarget({ file: row, action: "approve" });
												},
											},
											{
												key: "reject",
												label: "驳回",
												hidden: !allowReview,
												danger: true,
												disabled: reviewBusy || !row.standardId,
												onClick: () => {
													setPendingError("");
													setReviewComment("");
													setReviewTarget({ file: row, action: "reject" });
												},
											},
										];
									},
									{ maxActions: 3 },
								),
							]}
						/>
					</div>
				</Card>
			) : null}
			<Modal
				title="撤回附件申请？"
				okText="确认撤回"
				cancelText="取消"
				open={Boolean(withdrawTarget)}
				confirmLoading={reviewBusy}
				okButtonProps={{ disabled: !canManage }}
				onCancel={() => setWithdrawTarget(null)}
				onOk={() => void submitPendingWithdraw()}
			>
				<div className="space-y-3">
					<p>
						确认撤回“<strong>{withdrawTarget?.fileName}</strong>”的待审批申请？
					</p>
					{pendingError ? <Alert type="error" showIcon message={pendingError} /> : null}
				</div>
			</Modal>
			<Modal
				title={reviewTarget?.action === "approve" ? "审批通过附件申请" : "驳回附件申请"}
				okText={reviewTarget?.action === "approve" ? "确认通过" : "确认驳回"}
				cancelText="取消"
				open={Boolean(reviewTarget)}
				confirmLoading={reviewBusy}
				okButtonProps={{ danger: reviewTarget?.action === "reject", disabled: !canManage }}
				onCancel={() => {
					setReviewTarget(null);
					setReviewComment("");
				}}
				onOk={() => void submitPendingReview()}
			>
				<div className="space-y-3">
					<p>
						附件：<strong>{reviewTarget?.file.fileName}</strong>
						{reviewTarget?.file.submittedBy ? `（提交人：${reviewTarget.file.submittedBy}）` : ""}
					</p>
					<Input.TextArea
						rows={3}
						placeholder="请输入审批意见（可选）"
						value={reviewComment}
						onChange={(event) => setReviewComment(event.target.value)}
					/>
					{pendingError ? <Alert type="error" showIcon message={pendingError} /> : null}
				</div>
			</Modal>
		</Card>
	);
}
