import { InboxOutlined, UploadOutlined } from "@ant-design/icons";
import { Alert, Button, Drawer, Input, Modal, Space, Typography, Upload } from "antd";
import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import { actionColumn, CompactTable } from "@/components/table";
import {
	type DocumentFile,
	type DocumentGroup,
	type DocumentSettings,
	deleteDocumentFile,
	downloadDocumentFile,
	getDocumentSettings,
	listDocumentFiles,
	uploadDocumentFile,
} from "./standardDocumentsApi";

const { Text } = Typography;

const formatFileSize = (bytes: number) => {
	if (!Number.isFinite(bytes) || bytes <= 0) return "0 KB";
	if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(2)} MB`;
	return `${Math.max(1, Math.ceil(bytes / 1024))} KB`;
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
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [request, setRequest] = useState({ standardId: group.id });
	const [removing, setRemoving] = useState<DocumentFile | null>(null);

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
		try {
			await uploadDocumentFile(group.id, selectedFile, version, settings);
		} catch (cause) {
			setError(cause instanceof Error ? cause.message : "上传失败");
			setBusy(false);
			return;
		}
		toast.success("标准文件已上传");
		setSelectedFile(null);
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
			setError(cause instanceof Error ? cause.message : "下载失败");
		}
	};

	const remove = async () => {
		if (!canManage || !removing) return;
		setBusy(true);
		setError("");
		try {
			await deleteDocumentFile(group.id, removing.id);
		} catch (cause) {
			setError(cause instanceof Error ? cause.message : "删除失败");
			setBusy(false);
			return;
		}
		toast.success("标准文件已删除");
		setRemoving(null);
		setBusy(false);
		setRequest({ standardId: group.id });
	};

	const columns = [
		{ title: "文件名称", dataIndex: "fileName", ellipsis: true },
		{ title: "版本", dataIndex: "version", width: 96, render: (value?: string) => value || "—" },
		{ title: "大小", dataIndex: "fileSize", width: 108, render: (value: number) => formatFileSize(value) },
		{
			title: "上传时间",
			dataIndex: "createdDate",
			width: 176,
			render: (value?: string) => (value ? value.replace("T", " ").slice(0, 19) : "—"),
		},
		actionColumn<DocumentFile>(
			(file) => [
				{ key: "download", label: "下载", onClick: () => void download(file) },
				{
					key: "delete",
					label: "删除",
					hidden: !canManage,
					disabled: busy,
					danger: true,
					onClick: () => setRemoving(file),
				},
			],
			{ maxActions: 2 },
		),
	];

	const accept = settings?.allowedExtensions.map((value) => `.${value}`).join(",");

	return (
		<Drawer title={`${group.name} · 标准文件`} open width={780} onClose={onClose}>
			<div className="space-y-4">
				<Text type="secondary" className="block">
					标准编码：<Text code>{group.code}</Text>，请上传已经确认的标准文件，并填写对应版本。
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
							<Space align="center">
								<label htmlFor="standard-document-version" className="text-sm text-text-secondary">
									文件版本
								</label>
								<Input
									id="standard-document-version"
									aria-label="文件版本"
									placeholder="例如 v1"
									value={version}
									onChange={(event) => setVersion(event.target.value)}
									style={{ width: 140 }}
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
						scroll={{ x: 640 }}
						pagination={{ pageSize: 10 }}
						locale={{ emptyText: "该标准暂无文件" }}
					/>
				)}
			</div>
			<Modal
				title="删除标准文件？"
				okText="删除"
				cancelText="取消"
				open={Boolean(removing)}
				confirmLoading={busy}
				okButtonProps={{ danger: true, disabled: !canManage }}
				onCancel={() => setRemoving(null)}
				onOk={() => void remove()}
			>
				<p>确认删除“{removing?.fileName}”？此操作会删除当前文件，请先确认它不再需要保留。</p>
				{error ? <Alert type="error" message={error} /> : null}
			</Modal>
		</Drawer>
	);
}
