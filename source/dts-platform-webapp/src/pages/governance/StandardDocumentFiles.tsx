import { InboxOutlined, UploadOutlined } from "@ant-design/icons";
import { Alert, Button, Drawer, Input, Modal, Select, Space, Tag, Tooltip, Typography, Upload } from "antd";
import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import { actionColumn, CompactTable } from "@/components/table";
import {
	approveDocumentFile,
	type DocumentFile,
	type DocumentGroup,
	type DocumentSettings,
	deleteDocumentFile,
	downloadDocumentFile,
	getDocumentSettings,
	listDocumentFiles,
	rejectDocumentFile,
	requestDeleteDocumentFile,
	uploadDocumentFile,
} from "./standardDocumentsApi";

const { Text } = Typography;

const formatFileSize = (bytes: number) => {
	if (!Number.isFinite(bytes) || bytes <= 0) return "0 KB";
	if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(2)} MB`;
	return `${Math.max(1, Math.ceil(bytes / 1024))} KB`;
};

export const isPendingApprovalStatus = (status?: string) =>
	String(status || "")
		.trim()
		.toUpperCase()
		.startsWith("PENDING_");

export const renderDocumentApprovalTag = (file: DocumentFile) => {
	const status = String(file.approvalStatus || "ACTIVE")
		.trim()
		.toUpperCase();
	const meta: Record<string, { color: string; label: string }> = {
		ACTIVE: { color: "success", label: "已生效" },
		APPROVED: { color: "success", label: "已生效" },
		PENDING_CREATE: { color: "processing", label: "待新增审批" },
		PENDING_UPLOAD: { color: "processing", label: "待新增审批" },
		PENDING_REPLACE: { color: "processing", label: "待替换审批" },
		PENDING_UPDATE: { color: "processing", label: "待更新审批" },
		PENDING_DELETE: { color: "warning", label: "待删除审批" },
		REJECTED: { color: "error", label: "已驳回" },
		ARCHIVED: { color: "default", label: "已归档" },
	};
	const info = meta[status] || { color: "default", label: status || "已生效" };
	const detailParts = [
		file.submittedBy ? `提交人：${file.submittedBy}` : null,
		file.changeReason ? `原因：${file.changeReason}` : null,
		file.approvedBy ? `审批人：${file.approvedBy}` : null,
		file.approvalComment ? `意见：${file.approvalComment}` : null,
	].filter(Boolean);
	const tag = <Tag color={info.color}>{info.label}</Tag>;
	return detailParts.length ? <Tooltip title={detailParts.join("；")}>{tag}</Tooltip> : tag;
};

export const extractDocumentErrorMessage = (cause: unknown, fallback: string) => {
	const respMsg = (cause as { response?: { data?: { message?: string } } })?.response?.data?.message;
	if (typeof respMsg === "string" && respMsg.trim()) return respMsg.trim();
	if (cause instanceof Error && cause.message.trim()) return cause.message.trim();
	return fallback;
};

export function StandardDocumentFiles({
	group,
	canManage,
	onClose,
}: {
	group: DocumentGroup;
	canManage: boolean;
	onClose: () => void;
}) {
	const [files, setFiles] = useState<DocumentFile[]>([]);
	const [loading, setLoading] = useState(true);
	const [loadError, setLoadError] = useState("");
	const [settings, setSettings] = useState<DocumentSettings | null>(null);
	const [settingsLoading, setSettingsLoading] = useState(false);
	const [settingsError, setSettingsError] = useState("");
	const [version, setVersion] = useState(group.currentVersion?.trim() || "v1");
	const [replaceAttachmentId, setReplaceAttachmentId] = useState<string | undefined>();
	const [changeReason, setChangeReason] = useState("");
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [request, setRequest] = useState({ standardId: group.id });
	const [removing, setRemoving] = useState<DocumentFile | null>(null);
	const [deleteReason, setDeleteReason] = useState("");
	const [reviewTarget, setReviewTarget] = useState<{ file: DocumentFile; action: "approve" | "reject" } | null>(null);
	const [reviewComment, setReviewComment] = useState("");

	useEffect(() => {
		let active = true;
		setLoading(true);
		setLoadError("");
		void listDocumentFiles(request.standardId)
			.then((next) => {
				if (active) setFiles(next);
			})
			.catch((cause) => {
				if (active) setLoadError(cause instanceof Error ? cause.message : "文件读取失败");
			})
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, [request]);

	const loadSettings = useCallback(() => {
		if (!canManage) return () => undefined;
		let active = true;
		setSettingsLoading(true);
		setSettingsError("");
		void getDocumentSettings()
			.then((next) => {
				if (active) {
					setSettings(next);
					setSettingsError("");
				}
			})
			.catch((cause) => {
				if (active) setSettingsError(cause instanceof Error ? cause.message : "上传配置读取失败");
			})
			.finally(() => {
				if (active) setSettingsLoading(false);
			});
		return () => {
			active = false;
		};
	}, [canManage]);

	useEffect(() => loadSettings(), [loadSettings]);

	const handleSelectFile = (candidate: File) => {
		setError("");
		if (!candidate.size) {
			setSelectedFile(null);
			setError("请选择非空文件");
			return Upload.LIST_IGNORE;
		}
		if (settings) {
			const ext = candidate.name.split(".").pop()?.toLowerCase() || "";
			const allowed = settings.allowedExtensions.map((value) => value.toLowerCase());
			if (allowed.length > 0 && !allowed.includes(ext)) {
				setSelectedFile(null);
				setError(`不支持的文件格式（.${ext || "未知"}），支持：${settings.allowedExtensions.join("、")}`);
				return Upload.LIST_IGNORE;
			}
			if (candidate.size > settings.maxFileSize) {
				setSelectedFile(null);
				setError(`文件大小超过上限（最大 ${Math.ceil(settings.maxFileSize / 1024 / 1024)} MB）`);
				return Upload.LIST_IGNORE;
			}
		}
		setSelectedFile(candidate);
		return false;
	};

	const upload = async () => {
		if (!canManage || !settings || !selectedFile) return;
		setBusy(true);
		setError("");
		let uploaded: DocumentFile | undefined;
		try {
			const hasExtras = Boolean(replaceAttachmentId || changeReason.trim());
			uploaded = (
				hasExtras
					? await uploadDocumentFile(group.id, selectedFile, version, settings, {
							replaceAttachmentId,
							changeReason: changeReason.trim() || undefined,
						})
					: await uploadDocumentFile(group.id, selectedFile, version, settings)
			) as DocumentFile | undefined;
		} catch (cause) {
			setError(extractDocumentErrorMessage(cause, "上传失败"));
			setBusy(false);
			return;
		}
		toast.success(
			isPendingApprovalStatus(uploaded?.approvalStatus) ? "标准文件已提交，等待审批生效" : "标准文件已上传",
		);
		setSelectedFile(null);
		setReplaceAttachmentId(undefined);
		setChangeReason("");
		setBusy(false);
		setRequest({ standardId: group.id });
	};

	const download = async (file: DocumentFile) => {
		setError("");
		try {
			const blob = await downloadDocumentFile(group.id, file.id);
			const url = URL.createObjectURL(blob);
			try {
				const link = document.createElement("a");
				link.href = url;
				link.download = file.fileName;
				document.body.appendChild(link);
				link.click();
				link.remove();
			} finally {
				URL.revokeObjectURL(url);
			}
		} catch (cause) {
			setError(extractDocumentErrorMessage(cause, "下载失败"));
		}
	};

	const remove = async () => {
		if (!canManage || !removing) return;
		setBusy(true);
		setError("");
		let result: DocumentFile | undefined;
		try {
			if (typeof requestDeleteDocumentFile === "function") {
				result = await requestDeleteDocumentFile(group.id, removing.id, deleteReason);
			} else {
				await deleteDocumentFile(group.id, removing.id);
			}
		} catch (cause) {
			setError(extractDocumentErrorMessage(cause, "申请删除失败"));
			setBusy(false);
			return;
		}
		toast.success(
			isPendingApprovalStatus(result?.approvalStatus) ? "已提交删除审批申请" : "标准文件已删除",
		);
		setRemoving(null);
		setDeleteReason("");
		setBusy(false);
		setRequest({ standardId: group.id });
	};

	const submitReview = async () => {
		if (!canManage || !reviewTarget) return;
		setBusy(true);
		setError("");
		try {
			if (reviewTarget.action === "approve") {
				await approveDocumentFile(group.id, reviewTarget.file.id, reviewComment);
				toast.success("附件审批已通过");
			} else {
				await rejectDocumentFile(group.id, reviewTarget.file.id, reviewComment);
				toast.success("附件申请已驳回");
			}
			setReviewTarget(null);
			setReviewComment("");
			setRequest({ standardId: group.id });
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, reviewTarget.action === "approve" ? "审批通过失败" : "审批驳回失败");
			setError(msg);
			toast.error(msg);
		} finally {
			setBusy(false);
		}
	};

	const pendingFiles = files.filter((item) => isPendingApprovalStatus(item.approvalStatus));
	const replaceableFiles = files.filter((item) => {
		const st = String(item.approvalStatus || "ACTIVE").toUpperCase();
		return st === "ACTIVE" || st === "APPROVED";
	});

	const columns = [
		{ title: "文件名称", dataIndex: "fileName", ellipsis: true },
		{ title: "版本", dataIndex: "version", width: 88, render: (value?: string) => value || "—" },
		{
			title: "审批状态",
			dataIndex: "approvalStatus",
			width: 118,
			render: (_: unknown, file: DocumentFile) => renderDocumentApprovalTag(file),
		},
		{ title: "大小", dataIndex: "fileSize", width: 96, render: (value: number) => formatFileSize(value) },
		{
			title: "上传时间",
			dataIndex: "createdDate",
			width: 164,
			render: (value?: string) => (value ? value.replace("T", " ").slice(0, 19) : "—"),
		},
		actionColumn<DocumentFile>(
			(file) => {
				const pending = isPendingApprovalStatus(file.approvalStatus);
				const archived = String(file.approvalStatus || "").toUpperCase() === "ARCHIVED";
				return [
					{ key: "download", label: "下载", onClick: () => void download(file) },
					{
						key: "approve",
						label: "通过",
						hidden: !canManage || !pending,
						disabled: busy,
						onClick: () => {
							setError("");
							setReviewComment("");
							setReviewTarget({ file, action: "approve" });
						},
					},
					{
						key: "reject",
						label: "驳回",
						hidden: !canManage || !pending,
						disabled: busy,
						danger: true,
						onClick: () => {
							setError("");
							setReviewComment("");
							setReviewTarget({ file, action: "reject" });
						},
					},
					{
						key: "delete",
						label: "申请删除",
						hidden: !canManage || pending || archived,
						disabled: busy,
						danger: true,
						onClick: () => {
							setError("");
							setDeleteReason("");
							setRemoving(file);
						},
					},
				];
			},
			{ maxActions: 3 },
		),
	];

	const accept = settings?.allowedExtensions.map((value) => `.${value}`).join(",");

	return (
		<Drawer title={`${group.name} · 标准文件`} open width={880} onClose={onClose}>
			<div className="space-y-4">
				<Text type="secondary" className="block">
					标准编码：<Text code>{group.code}</Text>，请上传已经确认的标准文件，并填写对应版本。严格审批模式下，附件新增、替换和删除需由其他维护人审批后生效。
				</Text>
				{canManage ? (
					<div className="space-y-3 rounded-lg border border-border bg-bg-container p-4">
						{settingsError ? (
							<Alert
								type="error"
								showIcon
								message="上传配置读取失败"
								description={settingsError}
								action={
									<Button size="small" loading={settingsLoading} onClick={() => loadSettings()}>
										重试
									</Button>
								}
							/>
						) : null}
						<div className="flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-2 text-center text-sm font-medium text-red-700">
							<span className="text-red-500">★</span>
							<span>非密模块禁止处理涉密数据</span>
						</div>
						<Upload.Dragger
							aria-label="选择标准文件"
							multiple={false}
							maxCount={1}
							disabled={busy || !settings}
							accept={accept}
							beforeUpload={handleSelectFile}
							onRemove={() => {
								setSelectedFile(null);
								setError("");
							}}
							fileList={
								selectedFile
									? [
											{
												uid: `${selectedFile.name}-${selectedFile.size}`,
												name: `${selectedFile.name} (${formatFileSize(selectedFile.size)})`,
											},
										]
									: []
							}
						>
							<p className="ant-upload-drag-icon">
								<InboxOutlined />
							</p>
							<p className="ant-upload-text">点击选择或拖拽标准文件到此处</p>
							<p className="ant-upload-hint">
								{settings
									? `支持 ${settings.allowedExtensions.join("、")}，最大 ${Math.ceil(settings.maxFileSize / 1024 / 1024)} MB`
									: settingsLoading
										? "正在读取上传配置..."
										: "上传配置不可用，请重试"}
							</p>
						</Upload.Dragger>
						<div className="flex flex-wrap items-center justify-between gap-3 pt-1">
							<Space wrap align="center">
								<label htmlFor="standard-document-version" className="text-sm text-text-secondary">
									文件版本
								</label>
								<Input
									id="standard-document-version"
									aria-label="文件版本"
									placeholder="例如 v1"
									value={version}
									onChange={(event) => setVersion(event.target.value)}
									style={{ width: 110 }}
									disabled={busy}
								/>
								{replaceableFiles.length > 0 ? (
									<Select
										allowClear
										placeholder="替换已有附件（可选）"
										value={replaceAttachmentId}
										onChange={setReplaceAttachmentId}
										style={{ width: 200 }}
										disabled={busy}
										options={replaceableFiles.map((item) => ({
											value: item.id,
											label: `${item.fileName}${item.version ? ` (${item.version})` : ""}`,
										}))}
									/>
								) : null}
								<Input
									placeholder="变更说明（可选）"
									value={changeReason}
									onChange={(event) => setChangeReason(event.target.value)}
									style={{ width: 180 }}
									disabled={busy}
								/>
							</Space>
							<Button
								type="primary"
								icon={<UploadOutlined />}
								loading={busy}
								disabled={!selectedFile || !settings || !version.trim()}
								onClick={() => void upload()}
							>
								上传文件
							</Button>
						</div>
					</div>
				) : null}
				{pendingFiles.length > 0 ? (
					<Alert
						type="warning"
						showIcon
						message={`当前标准存在 ${pendingFiles.length} 条待审批附件`}
						description="请在下方列表点击“通过”或“驳回”完成复核；严格模式下提交人不可审批本人申请。"
					/>
				) : null}
				{error ? <Alert type="error" showIcon message={error} /> : null}
				{loadError ? (
					<Alert
						type="error"
						showIcon
						message="标准文件读取失败"
						description={loadError}
						action={<Button onClick={() => setRequest({ standardId: group.id })}>重试</Button>}
					/>
				) : (
					<CompactTable<DocumentFile>
						rowKey="id"
						dataSource={files}
						columns={columns}
						loading={loading}
						scroll={{ x: 760 }}
						pagination={{ pageSize: 10 }}
						locale={{ emptyText: "该标准暂无文件" }}
					/>
				)}
			</div>
			<Modal
				title="申请删除标准文件？"
				okText="确认删除"
				cancelText="取消"
				open={Boolean(removing)}
				confirmLoading={busy}
				okButtonProps={{ danger: true, disabled: !canManage }}
				onCancel={() => {
					setRemoving(null);
					setDeleteReason("");
				}}
				onOk={() => void remove()}
			>
				<div className="space-y-3">
					<p>确认对“{removing?.fileName}”提交删除申请？严格审批模式下将在他人审批通过后生效。</p>
					<Input.TextArea
						rows={2}
						placeholder="请输入删除原因（可选）"
						value={deleteReason}
						onChange={(event) => setDeleteReason(event.target.value)}
					/>
					{error ? <Alert type="error" message={error} /> : null}
				</div>
			</Modal>
			<Modal
				title={reviewTarget?.action === "approve" ? "审批通过附件申请" : "驳回附件申请"}
				okText={reviewTarget?.action === "approve" ? "确认通过" : "确认驳回"}
				cancelText="取消"
				open={Boolean(reviewTarget)}
				confirmLoading={busy}
				okButtonProps={{ danger: reviewTarget?.action === "reject", disabled: !canManage }}
				onCancel={() => {
					setReviewTarget(null);
					setReviewComment("");
				}}
				onOk={() => void submitReview()}
			>
				<div className="space-y-3">
					<p>
						附件：<strong>{reviewTarget?.file.fileName}</strong>
						{reviewTarget?.file.submittedBy ? `（提交人：${reviewTarget.file.submittedBy}）` : ""}
					</p>
					{reviewTarget?.file.changeReason ? (
						<Text type="secondary" className="block">
							变更说明：{reviewTarget.file.changeReason}
						</Text>
					) : null}
					<Input.TextArea
						rows={3}
						placeholder="请输入审批意见（可选）"
						value={reviewComment}
						onChange={(event) => setReviewComment(event.target.value)}
					/>
					{error ? <Alert type="error" showIcon message={error} /> : null}
				</div>
			</Modal>
		</Drawer>
	);
}
