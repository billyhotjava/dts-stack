import { DownloadOutlined, InboxOutlined } from "@ant-design/icons";
import { Alert, Button, Descriptions, List, Modal, Space, Typography, Upload } from "antd";
import type { UploadFile } from "antd/es/upload/interface";
import { useState } from "react";
import { toast } from "sonner";
import { downloadDataStandardPackageTemplate, importMetadataStandards } from "@/api/platformApi";

const { Text } = Typography;

export type MetadataStandardImportResult = {
	totalRows?: number;
	created?: number;
	updated?: number;
	skipped?: number;
	errors?: string[];
};

type MetadataStandardImportModalProps = {
	open: boolean;
	canManage: boolean;
	onClose: () => void;
	onImported: () => void;
};

export function MetadataStandardImportModal({
	open,
	canManage,
	onClose,
	onImported,
}: MetadataStandardImportModalProps) {
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [downloading, setDownloading] = useState(false);
	const [importing, setImporting] = useState(false);
	const [importError, setImportError] = useState("");
	const [result, setResult] = useState<MetadataStandardImportResult | null>(null);

	const handleClose = () => {
		if (importing) return;
		setSelectedFile(null);
		setImportError("");
		setResult(null);
		onClose();
	};

	const handleDownloadTemplate = async () => {
		if (!canManage) {
			toast.error("当前账号无治理维护权限");
			return;
		}
		setDownloading(true);
		try {
			const blob = await downloadDataStandardPackageTemplate();
			const url = URL.createObjectURL(blob);
			const link = document.createElement("a");
			link.href = url;
			link.download = "data-standard-package-template.zip";
			document.body.appendChild(link);
			link.click();
			link.remove();
			URL.revokeObjectURL(url);
			toast.success("模板已下载（压缩包内 02-data-elements.csv 为数据元模板）");
		} catch (error: unknown) {
			const message = error instanceof Error ? error.message : "下载模板失败";
			toast.error(message);
		} finally {
			setDownloading(false);
		}
	};

	const handleImport = async () => {
		if (!canManage) {
			toast.error("当前账号无治理维护权限");
			return;
		}
		if (!selectedFile) {
			toast.error("请先选择要导入的 Excel 或 CSV 文件");
			return;
		}
		setImporting(true);
		setImportError("");
		try {
			const formData = new FormData();
			formData.append("file", selectedFile);
			const payload = (await importMetadataStandards(formData)) as MetadataStandardImportResult;
			const normalized: MetadataStandardImportResult = {
				totalRows: Number(payload?.totalRows ?? 0),
				created: Number(payload?.created ?? 0),
				updated: Number(payload?.updated ?? 0),
				skipped: Number(payload?.skipped ?? 0),
				errors: Array.isArray(payload?.errors) ? payload.errors.map(String) : [],
			};
			setResult(normalized);
			const importedCount = (normalized.created ?? 0) + (normalized.updated ?? 0);
			if (importedCount > 0) {
				onImported();
				toast.success(
					`导入完成：新增 ${normalized.created ?? 0} 条、更新 ${normalized.updated ?? 0} 条${
						(normalized.skipped ?? 0) > 0 ? `、跳过 ${normalized.skipped} 条` : ""
					}`,
				);
			} else if ((normalized.errors?.length ?? 0) > 0) {
				toast.error(`导入未写入记录，共发现 ${normalized.errors?.length} 条错误`);
			} else {
				toast.info("文件解析完成，未发现可导入的数据元记录");
			}
		} catch (error: unknown) {
			const message = error instanceof Error ? error.message : "数据元导入失败";
			setImportError(message);
			toast.error(message);
		} finally {
			setImporting(false);
		}
	};

	const fileList: UploadFile[] = selectedFile
		? [
				{
					uid: `${selectedFile.name}-${selectedFile.size}`,
					name: selectedFile.name,
					size: selectedFile.size,
					status: "done",
				},
			]
		: [];
	const errors = result?.errors ?? [];
	const importedCount = (result?.created ?? 0) + (result?.updated ?? 0);

	return (
		<Modal
			open={open}
			title="导入数据元（Excel / CSV）"
			onCancel={handleClose}
			onOk={() => void handleImport()}
			okText="开始导入"
			cancelText="关闭"
			confirmLoading={importing}
			okButtonProps={{
				disabled: !canManage || !selectedFile || importing,
				"data-testid": "metadata-standard-import-submit",
			}}
			width={680}
			destroyOnClose
		>
			<Space direction="vertical" size={16} className="w-full">
				<Alert
					type="info"
					showIcon
					message="支持导入 .xlsx、.xls 和 UTF-8 编码 .csv 文件"
					description="首行需包含英文表头（field_name_cn、field_name_en 等）或中文表头（字段中文名、字段英文名等）；按标准字段名 + 主题域幂等新增或更新。"
					action={
						<Button
							size="small"
							icon={<DownloadOutlined />}
							loading={downloading}
							disabled={!canManage}
							onClick={() => void handleDownloadTemplate()}
							data-testid="metadata-standard-import-download-template"
						>
							下载模板
						</Button>
					}
				/>

				<Upload.Dragger
					accept=".xlsx,.xls,.csv"
					maxCount={1}
					fileList={fileList}
					disabled={!canManage || importing}
					beforeUpload={(file) => {
						setSelectedFile(file);
						setImportError("");
						setResult(null);
						return false;
					}}
					onRemove={() => {
						setSelectedFile(null);
						setImportError("");
						setResult(null);
					}}
				>
					<p className="ant-upload-drag-icon">
						<InboxOutlined />
					</p>
					<p className="ant-upload-text">点击或拖拽 Excel / CSV 文件到此处上传</p>
					<p className="ant-upload-hint">支持 .xlsx、.xls、.csv 格式，单次上传 1 个文件</p>
				</Upload.Dragger>

				{importError ? <Alert type="error" showIcon message="导入失败" description={importError} /> : null}

				{result ? (
					<Space direction="vertical" size={12} className="w-full" data-testid="metadata-standard-import-summary">
						<Alert
							type={errors.length === 0 ? "success" : importedCount > 0 ? "warning" : "error"}
							showIcon
							message={
								errors.length === 0
									? "数据元导入成功"
									: importedCount > 0
										? `部分数据元导入成功，另有 ${errors.length} 条校验错误`
										: `数据元导入未通过校验（共 ${errors.length} 条错误）`
							}
						/>
						<Descriptions size="small" bordered column={4}>
							<Descriptions.Item label="总行数">{result.totalRows ?? 0}</Descriptions.Item>
							<Descriptions.Item label="新增">{result.created ?? 0}</Descriptions.Item>
							<Descriptions.Item label="更新">{result.updated ?? 0}</Descriptions.Item>
							<Descriptions.Item label="跳过">{result.skipped ?? 0}</Descriptions.Item>
						</Descriptions>
						{errors.length > 0 ? (
							<div className="max-h-48 overflow-y-auto rounded border border-red-200 bg-red-50/40 p-2">
								<Text strong type="danger">
									错误明细（共 {errors.length} 条）
								</Text>
								<List
									size="small"
									dataSource={errors.slice(0, 50)}
									renderItem={(item, index) => (
										<List.Item key={`${index}-${item}`}>
											<Text type="danger">{item}</Text>
										</List.Item>
									)}
								/>
								{errors.length > 50 ? (
									<Text type="secondary">仅展示前 50 条错误，请修正文件后重新导入。</Text>
								) : null}
							</div>
						) : null}
					</Space>
				) : null}
			</Space>
		</Modal>
	);
}
