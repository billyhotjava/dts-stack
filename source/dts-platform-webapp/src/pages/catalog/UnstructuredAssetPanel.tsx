import { InboxOutlined, ReloadOutlined, UploadOutlined } from "@ant-design/icons";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Space, Spin, Tag, Tooltip, Typography, Upload } from "antd";
import type { UploadFile } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useRef, useState } from "react";
import { stripSpringStatusWrapper } from "@/api/apiErrorMessage";
import {
	deleteUnstructuredAsset,
	downloadUnstructuredAssetBlob,
	listUnstructuredAssets,
	triggerBlobDownload,
	type UnstructuredAssetItem,
	updateUnstructuredAsset,
	uploadUnstructuredAsset,
} from "@/api/unstructuredAssetApi";
import { EmptyState } from "@/components/empty-state";
import { CompactTable } from "@/components/table";
import { actionColumn } from "@/components/table/RowActions";
import { useUserInfo } from "@/store/userStore";
import { classificationTagColor, formatTime, LEDGER_PAGE_SIZE } from "./assets/assetPageShared";

const { Text } = Typography;

const CATEGORY_FILTER_OPTIONS = [
	{ label: "全部分类", value: "ALL" },
	{ label: "文档资料", value: "DOCUMENT" },
	{ label: "图纸设计", value: "DRAWING" },
	{ label: "音视频", value: "MEDIA" },
	{ label: "归档压缩", value: "ARCHIVE" },
	{ label: "其他", value: "OTHER" },
];

const CATEGORY_FORM_OPTIONS = CATEGORY_FILTER_OPTIONS.filter((opt) => opt.value !== "ALL");

const CATEGORY_TAG_MAP: Record<string, { label: string; color: string }> = {
	DOCUMENT: { label: "文档资料", color: "blue" },
	DRAWING: { label: "图纸设计", color: "purple" },
	MEDIA: { label: "音视频", color: "cyan" },
	ARCHIVE: { label: "归档压缩", color: "geekblue" },
	OTHER: { label: "其他", color: "default" },
};

const DATA_LEVEL_FILTER_OPTIONS = [
	{ label: "全部密级", value: "ALL" },
	{ label: "公开", value: "DATA_PUBLIC" },
	{ label: "内部", value: "DATA_INTERNAL" },
	{ label: "秘密", value: "DATA_SECRET" },
	{ label: "机密", value: "DATA_CONFIDENTIAL" },
];

const DATA_LEVEL_FORM_OPTIONS = DATA_LEVEL_FILTER_OPTIONS.filter((opt) => opt.value !== "ALL");

const DATA_LEVEL_LABEL_MAP: Record<string, string> = {
	DATA_PUBLIC: "公开",
	PUBLIC: "公开",
	DATA_INTERNAL: "内部",
	INTERNAL: "内部",
	DATA_SECRET: "秘密",
	SECRET: "秘密",
	DATA_CONFIDENTIAL: "机密",
	CONFIDENTIAL: "机密",
};

const ALLOWED_ACCEPT_EXTENSIONS =
	".pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.txt,.md,.csv,.json,.xml,.png,.jpg,.jpeg,.gif,.webp,.svg,.bmp,.tif,.tiff,.mp4,.mp3,.wav,.zip,.dwg,.dxf,.ofd";

function formatFileSize(bytes?: number | null): string {
	if (bytes === undefined || bytes === null || !Number.isFinite(bytes) || bytes < 0) return "-";
	if (bytes < 1024) return `${bytes} B`;
	if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
	if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
	return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function dataLevelText(value?: string | null): string {
	const key = String(value || "")
		.trim()
		.toUpperCase();
	return DATA_LEVEL_LABEL_MAP[key] || key || "内部";
}

function isBlobInstance(value: unknown): value is Blob {
	return typeof Blob !== "undefined" && value instanceof Blob;
}

function extractMessageFromPayload(payload: unknown): string | null {
	if (!payload || typeof payload !== "object" || isBlobInstance(payload)) {
		return null;
	}
	const record = payload as Record<string, unknown>;
	const keys = ["detail", "message", "title", "error_description", "error"];
	for (let i = 0; i < keys.length; i += 1) {
		const raw = record[keys[i]];
		if (typeof raw !== "string") continue;
		const cleaned = stripSpringStatusWrapper(raw).trim();
		if (!cleaned || /^error\.http\.\d{3}$/i.test(cleaned)) continue;
		return cleaned;
	}
	return null;
}

function readBlobAsText(blob: Blob): Promise<string> {
	if (typeof blob.text === "function") {
		return blob.text();
	}
	return new Promise((resolve, reject) => {
		if (typeof FileReader === "undefined") {
			resolve("");
			return;
		}
		const reader = new FileReader();
		reader.onload = () => resolve(typeof reader.result === "string" ? reader.result : "");
		reader.onerror = () => reject(reader.error ?? new Error("Failed to read error blob"));
		reader.readAsText(blob);
	});
}

function extractErrorMessage(err: unknown, fallback: string): string {
	const candidate = err as
		| { response?: { data?: unknown }; data?: unknown; message?: string }
		| null
		| undefined;
	const fromResponse = extractMessageFromPayload(candidate?.response?.data);
	if (fromResponse) return fromResponse;
	const fromDirect = extractMessageFromPayload(candidate?.data);
	if (fromDirect) return fromDirect;
	const cleanedMsg = stripSpringStatusWrapper(candidate?.message).trim();
	return cleanedMsg || fallback;
}

export async function extractDownloadErrorMessage(err: unknown, fallback: string): Promise<string> {
	const candidate = err as
		| { response?: { data?: unknown }; data?: unknown; message?: string }
		| null
		| undefined;
	const blobCandidate = isBlobInstance(candidate?.response?.data)
		? candidate.response.data
		: isBlobInstance(candidate?.data)
			? candidate.data
			: null;
	if (blobCandidate) {
		try {
			const text = (await readBlobAsText(blobCandidate)).trim();
			if (text) {
				const parsed = JSON.parse(text) as unknown;
				const extracted = extractMessageFromPayload(parsed);
				if (extracted) {
					return extracted;
				}
			}
		} catch {
			// Non-JSON or unreadable blob — fall back to standard error extraction
		}
	}
	return extractErrorMessage(err, fallback);
}

export interface UnstructuredAssetPanelProps {
	canManage: boolean;
}

export function UnstructuredAssetPanel({ canManage }: UnstructuredAssetPanelProps) {
	const { message: toast } = App.useApp();
	const userInfo = useUserInfo();
	const currentLogin = String(userInfo?.username || "").trim().toLowerCase();

	const requestSeqRef = useRef(0);
	const [keyword, setKeyword] = useState("");
	const [category, setCategory] = useState("ALL");
	const [dataLevel, setDataLevel] = useState("ALL");
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState<string | null>(null);
	const [records, setRecords] = useState<UnstructuredAssetItem[]>([]);
	const [pageState, setPageState] = useState({ page: 1, size: LEDGER_PAGE_SIZE, total: 0 });
	const [downloadingId, setDownloadingId] = useState<string | null>(null);

	// Upload modal state
	const [uploadOpen, setUploadOpen] = useState(false);
	const [uploading, setUploading] = useState(false);
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [fileList, setFileList] = useState<UploadFile[]>([]);
	const [uploadForm] = Form.useForm();

	// Edit modal state
	const [editingAsset, setEditingAsset] = useState<UnstructuredAssetItem | null>(null);
	const [editSaving, setEditSaving] = useState(false);
	const [editForm] = Form.useForm();

	const loadAssets = useCallback(
		async (page = 1, size = LEDGER_PAGE_SIZE) => {
			const reqId = ++requestSeqRef.current;
			setLoading(true);
			try {
				const resp = await listUnstructuredAssets({
					page: page - 1,
					size,
					keyword: keyword.trim() || undefined,
					category: category === "ALL" ? undefined : category,
					dataLevel: dataLevel === "ALL" ? undefined : dataLevel,
				});
				if (reqId !== requestSeqRef.current) return;
				const content = Array.isArray(resp?.content) ? resp.content : [];
				setRecords(content);
				setLoadError(null);
				setPageState({
					page: Number(resp?.page ?? page - 1) + 1,
					size: Number(resp?.size ?? size),
					total: Number(resp?.total ?? content.length),
				});
			} catch (err) {
				if (reqId === requestSeqRef.current) {
					setRecords([]);
					setPageState({ page: 1, size, total: 0 });
					setLoadError(extractErrorMessage(err, "非结构化文件资产加载失败，请稍后重试。"));
				}
			} finally {
				if (reqId === requestSeqRef.current) {
					setLoading(false);
				}
			}
		},
		[keyword, category, dataLevel],
	);

	useEffect(() => {
		const timer = window.setTimeout(() => {
			void loadAssets(1, pageState.size);
		}, 200);
		return () => window.clearTimeout(timer);
	}, [loadAssets, pageState.size]);

	const openUploadModal = () => {
		uploadForm.resetFields();
		uploadForm.setFieldsValue({
			category: "DOCUMENT",
			dataLevel: "DATA_INTERNAL",
		});
		setSelectedFile(null);
		setFileList([]);
		setUploadOpen(true);
	};

	const handleUploadSubmit = async () => {
		if (!selectedFile) {
			toast.warning("请先选择要上传的业务文件");
			return;
		}
		try {
			const values = await uploadForm.validateFields();
			setUploading(true);
			await uploadUnstructuredAsset({
				file: selectedFile,
				name: values.name,
				category: values.category,
				dataLevel: values.dataLevel,
				tags: values.tags,
				description: values.description,
			});
			toast.success("非结构化文件资产已上传");
			setUploadOpen(false);
			setSelectedFile(null);
			setFileList([]);
			void loadAssets(1, pageState.size);
		} catch (err: any) {
			if (err?.errorFields) return;
			toast.error(extractErrorMessage(err, "文件上传失败"));
		} finally {
			setUploading(false);
		}
	};

	const openEditModal = (record: UnstructuredAssetItem) => {
		setEditingAsset(record);
		editForm.setFieldsValue({
			name: record.name,
			category: record.category || "OTHER",
			dataLevel: record.dataLevel || "DATA_INTERNAL",
			tags: record.tags || "",
			description: record.description || "",
		});
	};

	const handleEditSubmit = async () => {
		if (!editingAsset) return;
		try {
			const values = await editForm.validateFields();
			setEditSaving(true);
			await updateUnstructuredAsset(editingAsset.id, {
				name: values.name,
				category: values.category,
				dataLevel: values.dataLevel,
				tags: values.tags,
				description: values.description,
			});
			toast.success("文件资产元数据已更新");
			setEditingAsset(null);
			void loadAssets(pageState.page, pageState.size);
		} catch (err: any) {
			if (err?.errorFields) return;
			toast.error(extractErrorMessage(err, "元数据更新失败"));
		} finally {
			setEditSaving(false);
		}
	};

	const handleDownload = async (record: UnstructuredAssetItem) => {
		setDownloadingId(record.id);
		try {
			const blob = await downloadUnstructuredAssetBlob(record.id);
			const filename = record.originalFilename || `${record.name}.${record.fileExt || "bin"}`;
			triggerBlobDownload(blob, filename);
		} catch (err) {
			toast.error(await extractDownloadErrorMessage(err, "文件下载失败，请确认密级与部门权限"));
		} finally {
			setDownloadingId((curr) => (curr === record.id ? null : curr));
		}
	};

	const handleDelete = async (record: UnstructuredAssetItem) => {
		try {
			await deleteUnstructuredAsset(record.id);
			toast.success("非结构化文件资产已删除");
			const nextPage = records.length === 1 && pageState.page > 1 ? pageState.page - 1 : pageState.page;
			void loadAssets(nextPage, pageState.size);
		} catch (err) {
			toast.error(extractErrorMessage(err, "删除失败"));
		}
	};

	const canManageRow = (record: UnstructuredAssetItem): boolean => {
		if (typeof record.canManage === "boolean") {
			return record.canManage;
		}
		if (canManage) return true;
		const uploader = String(record.uploadedBy || "")
			.trim()
			.toLowerCase();
		return Boolean(currentLogin && uploader && uploader === currentLogin);
	};

	const columns: ColumnsType<UnstructuredAssetItem> = [
		{
			title: "文件资产",
			dataIndex: "name",
			width: 260,
			render: (_: unknown, row) => (
				<Space direction="vertical" size={2}>
					<Text strong>{row.name}</Text>
					<Space size={4} wrap>
						<Tag>{String(row.fileExt || "").toUpperCase() || "FILE"}</Tag>
						<Text type="secondary" className="text-xs">
							{row.originalFilename}
						</Text>
					</Space>
				</Space>
			),
		},
		{
			title: "分类",
			dataIndex: "category",
			width: 110,
			render: (value?: string) => {
				const meta = CATEGORY_TAG_MAP[String(value || "").toUpperCase()];
				return meta ? <Tag color={meta.color}>{meta.label}</Tag> : <Tag>{value || "其他"}</Tag>;
			},
		},
		{
			title: "密级",
			dataIndex: "dataLevel",
			width: 100,
			render: (value?: string) => (
				<Tag color={classificationTagColor(value)}>{dataLevelText(value)}</Tag>
			),
		},
		{
			title: "大小",
			dataIndex: "fileSize",
			width: 100,
			render: (value?: number) => formatFileSize(value),
		},
		{
			title: "归属部门 / 上传人",
			key: "owner",
			width: 160,
			render: (_: unknown, row) => (
				<Space direction="vertical" size={0}>
					<span>{row.ownerDept || "-"}</span>
					<Text type="secondary" className="text-xs">
						{row.uploadedBy || "-"}
					</Text>
				</Space>
			),
		},
		{
			title: "标签",
			dataIndex: "tags",
			width: 160,
			render: (value?: string | null) => {
				const tags = String(value || "")
					.split(/[,，;；]+/)
					.map((item) => item.trim())
					.filter(Boolean);
				if (!tags.length) return <Text type="secondary">-</Text>;
				return (
					<Space size={[4, 4]} wrap>
						{tags.slice(0, 4).map((tag) => (
							<Tag key={tag}>{tag}</Tag>
						))}
					</Space>
				);
			},
		},
		{
			title: "SHA-256",
			dataIndex: "sha256",
			width: 130,
			render: (value?: string) =>
				value ? (
					<Tooltip title={value}>
						<Text code className="text-xs">
							{value.slice(0, 12)}
						</Text>
					</Tooltip>
				) : (
					"-"
				),
		},
		{
			title: "上传时间",
			dataIndex: "createdDate",
			width: 170,
			render: formatTime,
		},
		actionColumn<UnstructuredAssetItem>(
			(row) => {
				const manageable = canManageRow(row);
				return [
					{
						key: "download",
						label: "下载",
						loading: downloadingId === row.id,
						onClick: () => void handleDownload(row),
					},
					{
						key: "edit",
						label: "编辑",
						hidden: !manageable,
						onClick: () => openEditModal(row),
					},
					{
						key: "delete",
						label: "删除",
						danger: true,
						hidden: !manageable,
						confirm: `确认删除非结构化文件资产“${row.name}”吗？物理文件将同步移除。`,
						confirmOkText: "确认删除",
						onClick: () => void handleDelete(row),
					},
				];
			},
			{ maxActions: 3 },
		),
	];

	return (
		<Card>
			<Space direction="vertical" size={12} className="w-full">
				<div className="flex flex-wrap items-center justify-between gap-2">
					<Space wrap>
						<Input.Search
							allowClear
							value={keyword}
							onChange={(event) => setKeyword(event.target.value)}
							onSearch={() => void loadAssets(1, pageState.size)}
							placeholder="搜索文件名称、原始文件名、标签或 SHA-256"
							style={{ width: 300 }}
						/>
						<Select
							value={category}
							onChange={setCategory}
							options={CATEGORY_FILTER_OPTIONS}
							style={{ width: 130 }}
						/>
						<Select
							value={dataLevel}
							onChange={setDataLevel}
							options={DATA_LEVEL_FILTER_OPTIONS}
							style={{ width: 120 }}
						/>
						<Button icon={<ReloadOutlined />} onClick={() => void loadAssets(pageState.page, pageState.size)}>
							刷新
						</Button>
					</Space>
					<Button type="primary" icon={<UploadOutlined />} onClick={openUploadModal}>
						上传文件资产
					</Button>
				</div>

				{loadError ? <Alert type="error" showIcon message={loadError} /> : null}

				<Spin spinning={loading}>
					{records.length ? (
						<CompactTable
							rowKey={(row: UnstructuredAssetItem) => row.id}
							columns={columns}
							dataSource={records}
							scroll={{ x: 1300 }}
							expandable={{
								rowExpandable: (row: UnstructuredAssetItem) => Boolean(row.description),
								expandedRowRender: (row: UnstructuredAssetItem) => (
									<div className="px-4 py-2 text-xs text-slate-600">
										<span className="font-medium text-slate-700">业务说明：</span>
										{row.description}
									</div>
								),
							}}
							pagination={{
								current: pageState.page,
								pageSize: pageState.size,
								total: pageState.total,
								showSizeChanger: true,
								onChange: (page, size) => void loadAssets(size !== pageState.size ? 1 : page, size),
							}}
						/>
					) : loadError ? null : (
						<EmptyState
							title="暂无非结构化文件资产"
							description="可点击右上角「上传文件资产」归档业务文档、工程图纸、音视频或压缩包，并按密级与部门进行访问控制。"
						/>
					)}
				</Spin>
			</Space>

			<Modal
				title="上传非结构化文件资产"
				open={uploadOpen}
				okText="开始上传"
				cancelText="取消"
				confirmLoading={uploading}
				onOk={() => void handleUploadSubmit()}
				onCancel={() => {
					if (!uploading) {
						setUploadOpen(false);
					}
				}}
				width={560}
			>
				<Form form={uploadForm} layout="vertical">
					<Form.Item label="选择文件" required>
						<Upload.Dragger
							maxCount={1}
							accept={ALLOWED_ACCEPT_EXTENSIONS}
							fileList={fileList}
							beforeUpload={(file) => {
								setSelectedFile(file);
								setFileList([file]);
								const currentName = uploadForm.getFieldValue("name");
								if (!currentName || !String(currentName).trim()) {
									const dot = file.name.lastIndexOf(".");
									const base = dot > 0 ? file.name.slice(0, dot) : file.name;
									uploadForm.setFieldValue("name", base);
								}
								return false;
							}}
							onRemove={() => {
								setSelectedFile(null);
								setFileList([]);
							}}
						>
							<p className="ant-upload-drag-icon">
								<InboxOutlined />
							</p>
							<p className="ant-upload-text">点击或拖拽业务文件到此区域</p>
							<p className="ant-upload-hint">
								支持 PDF / Office / OFD / 图片 / CAD (DWG/DXF) / 音视频 / ZIP 等常见格式，单文件最大 50MB；禁止上传可执行脚本。
							</p>
						</Upload.Dragger>
					</Form.Item>
					<Form.Item
						label="资产名称"
						name="name"
						rules={[{ required: true, message: "请输入文件资产名称" }]}
					>
						<Input maxLength={255} placeholder="例如：某型号装备总体设计说明书" />
					</Form.Item>
					<Space className="w-full" size={12}>
						<Form.Item
							label="业务分类"
							name="category"
							rules={[{ required: true, message: "请选择业务分类" }]}
							className="mb-4 flex-1"
						>
							<Select options={CATEGORY_FORM_OPTIONS} />
						</Form.Item>
						<Form.Item
							label="数据密级"
							name="dataLevel"
							rules={[{ required: true, message: "请选择数据密级" }]}
							className="mb-4 flex-1"
						>
							<Select options={DATA_LEVEL_FORM_OPTIONS} />
						</Form.Item>
					</Space>
					<Form.Item label="标签" name="tags">
						<Input maxLength={512} placeholder="多个标签请用逗号分隔，例如：设计规范,工艺" />
					</Form.Item>
					<Form.Item label="业务描述" name="description">
						<Input.TextArea rows={3} maxLength={2000} placeholder="说明文件来源、适用范围或版本信息" />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				title={editingAsset ? `编辑文件资产：${editingAsset.name}` : "编辑文件资产"}
				open={Boolean(editingAsset)}
				okText="保存"
				cancelText="取消"
				confirmLoading={editSaving}
				onOk={() => void handleEditSubmit()}
				onCancel={() => {
					if (!editSaving) {
						setEditingAsset(null);
					}
				}}
				width={520}
			>
				<Form form={editForm} layout="vertical">
					<Form.Item
						label="资产名称"
						name="name"
						rules={[{ required: true, message: "请输入文件资产名称" }]}
					>
						<Input maxLength={255} />
					</Form.Item>
					<Space className="w-full" size={12}>
						<Form.Item
							label="业务分类"
							name="category"
							rules={[{ required: true, message: "请选择业务分类" }]}
							className="mb-4 flex-1"
						>
							<Select options={CATEGORY_FORM_OPTIONS} />
						</Form.Item>
						<Form.Item
							label="数据密级"
							name="dataLevel"
							rules={[{ required: true, message: "请选择数据密级" }]}
							className="mb-4 flex-1"
						>
							<Select options={DATA_LEVEL_FORM_OPTIONS} />
						</Form.Item>
					</Space>
					<Form.Item label="标签" name="tags">
						<Input maxLength={512} placeholder="多个标签请用逗号分隔" />
					</Form.Item>
					<Form.Item label="业务描述" name="description">
						<Input.TextArea rows={3} maxLength={2000} />
					</Form.Item>
				</Form>
			</Modal>
		</Card>
	);
}
