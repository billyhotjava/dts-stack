import { Alert, Button, Drawer, Input, Modal } from "antd";
import { useEffect, useState } from "react";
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
	const [settingsError, setSettingsError] = useState("");
	const [version, setVersion] = useState(group.currentVersion || "");
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [fileInputKey, setFileInputKey] = useState(0);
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
	useEffect(() => {
		if (!canManage) return;
		let active = true;
		void getDocumentSettings()
			.then((next) => {
				if (active) {
					setSettings(next);
					setSettingsError("");
				}
			})
			.catch((cause) => {
				if (active) setSettingsError(cause instanceof Error ? cause.message : "上传配置读取失败");
			});
		return () => {
			active = false;
		};
	}, [canManage]);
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
		setSelectedFile(null);
		setFileInputKey((value) => value + 1);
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
		setRemoving(null);
		setBusy(false);
		setRequest({ standardId: group.id });
	};
	const columns = [
		{ title: "文件名称", dataIndex: "fileName" },
		{ title: "版本", dataIndex: "version", render: (value?: string) => value || "—" },
		{ title: "大小", dataIndex: "fileSize", render: (value: number) => `${Math.ceil(value / 1024)} KB` },
		{
			title: "上传时间",
			dataIndex: "createdDate",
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
	return (
		<Drawer title={`${group.name} · 标准文件`} open width={760} onClose={onClose}>
			<p>标准编码：{group.code}。请上传已经确认的标准文件，并填写对应版本。</p>
			{canManage ? (
				<div style={{ marginBottom: 16 }}>
					{settingsError ? <Alert type="error" message="上传配置读取失败" description={settingsError} /> : null}
					<div className="mb-3 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-2 text-center text-sm font-medium text-red-700">
						<span className="text-red-500">★</span>
						<span className="text-center">非密模块禁止处理涉密数据</span>
					</div>
					<div style={{ display: "flex", flexWrap: "wrap", gap: 12 }}>
						<label htmlFor="standard-document-version">
							文件版本{" "}
							<Input
								id="standard-document-version"
								aria-label="文件版本"
								value={version}
								onChange={(event) => setVersion(event.target.value)}
								style={{ width: 120 }}
								disabled={busy}
							/>
						</label>
						<label>
							选择标准文件{" "}
							<input
								key={fileInputKey}
								aria-label="选择标准文件"
								type="file"
								disabled={busy || !settings}
								accept={settings?.allowedExtensions.map((value) => `.${value}`).join(",")}
								onChange={(event) => setSelectedFile(event.target.files?.[0] || null)}
								style={{ display: "block", width: "100%", maxWidth: "100%" }}
							/>
						</label>
						<Button
							type="primary"
							loading={busy}
							disabled={!selectedFile || !settings || !version.trim()}
							onClick={() => void upload()}
						>
							上传文件
						</Button>
					</div>
					{settings ? (
						<p>
							支持 {settings.allowedExtensions.join("、")}，最大 {Math.ceil(settings.maxFileSize / 1024 / 1024)} MB。
						</p>
					) : null}
					{selectedFile ? <p>已选择：{selectedFile.name}</p> : null}
				</div>
			) : null}
			{error ? <Alert type="error" showIcon message={error} style={{ marginBottom: 12 }} /> : null}
			{loadError ? (
				<Alert
					type="error"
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
