import type { ChangeEvent } from "react";
import { useCallback, useEffect, useRef, useState } from "react";
import {
	Button,
	Empty,
	Input,
	Modal,
	Pagination,
	Popconfirm,
	Select,
	Space,
	Spin,
	Tag,
	message,
} from "antd";
import { CheckOutlined, CopyOutlined, DeleteOutlined, EditOutlined, UploadOutlined } from "@ant-design/icons";
import { writeTextToClipboard } from "../../../hooks/clipboard";
import {
	deleteScreenImageAsset,
	listScreenImageAssets,
	SCREEN_IMAGE_CATEGORY_OPTIONS,
	SCREEN_IMAGE_FILTER_OPTIONS,
	screenImageCategoryLabel,
	updateScreenImageAsset,
	uploadScreenImageAsset,
	type ScreenImageAsset,
	type ScreenImageCategory,
} from "../../../api/screenImageAssetApi";
import {
	getScreenImageUploadErrorMessage,
	SCREEN_IMAGE_UPLOAD_LIMIT_BYTES,
	SCREEN_IMAGE_UPLOAD_LIMIT_LABEL,
} from "../utils/screenImageUpload";

export interface ScreenImageAssetLibraryPanelProps {
	active?: boolean;
	mode?: "select" | "manage";
	defaultCategory?: ScreenImageCategory;
	selectedUrl?: string;
	onSelect?: (url: string) => void;
}

export interface ScreenImageLibraryModalProps {
	open: boolean;
	defaultCategory?: ScreenImageCategory;
	selectedUrl?: string;
	onSelect: (url: string) => void;
	onClose: () => void;
}

const PAGE_SIZE = 12;

function formatFileSize(bytes?: number | null): string {
	if (typeof bytes !== "number" || !Number.isFinite(bytes) || bytes < 0) return "";
	if (bytes < 1024) return `${bytes} B`;
	if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
	return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export function ScreenImageAssetLibraryPanel({
	active = true,
	mode = "manage",
	defaultCategory = "GENERAL",
	selectedUrl,
	onSelect,
}: ScreenImageAssetLibraryPanelProps) {
	const fileInputRef = useRef<HTMLInputElement>(null);
	const [category, setCategory] = useState<"ALL" | ScreenImageCategory>("ALL");
	const [uploadCategory, setUploadCategory] = useState<ScreenImageCategory>(defaultCategory);
	const [keywordInput, setKeywordInput] = useState("");
	const [appliedKeyword, setAppliedKeyword] = useState("");
	const [page, setPage] = useState(0);
	const [items, setItems] = useState<ScreenImageAsset[]>([]);
	const [total, setTotal] = useState(0);
	const [loading, setLoading] = useState(false);
	const [uploading, setUploading] = useState(false);

	const [editingId, setEditingId] = useState<string | null>(null);
	const [editName, setEditName] = useState("");
	const [editCategory, setEditCategory] = useState<ScreenImageCategory>("GENERAL");
	const [savingId, setSavingId] = useState<string | null>(null);
	const [deletingId, setDeletingId] = useState<string | null>(null);

	useEffect(() => {
		if (active) {
			setUploadCategory(defaultCategory);
		}
	}, [active, defaultCategory]);

	const fetchAssets = useCallback(async () => {
		if (!active) return;
		setLoading(true);
		try {
			const res = await listScreenImageAssets({
				category,
				keyword: appliedKeyword,
				page,
				size: PAGE_SIZE,
			});
			setItems(res.items);
			setTotal(res.total);
		} catch (err: unknown) {
			message.error(getScreenImageUploadErrorMessage(err) || "加载素材库失败");
		} finally {
			setLoading(false);
		}
	}, [active, category, appliedKeyword, page]);

	useEffect(() => {
		void fetchAssets();
	}, [fetchAssets]);

	const handleUploadFile = async (e: ChangeEvent<HTMLInputElement>) => {
		const file = e.target.files?.[0];
		if (!file) return;
		if (file.size > SCREEN_IMAGE_UPLOAD_LIMIT_BYTES) {
			message.error(`文件大小不能超过 ${SCREEN_IMAGE_UPLOAD_LIMIT_LABEL}`);
			if (fileInputRef.current) fileInputRef.current.value = "";
			return;
		}
		setUploading(true);
		try {
			await uploadScreenImageAsset(file, { category: uploadCategory });
			message.success("素材上传成功");
			setPage(0);
			await fetchAssets();
		} catch (err: unknown) {
			message.error(getScreenImageUploadErrorMessage(err));
		} finally {
			setUploading(false);
			if (fileInputRef.current) fileInputRef.current.value = "";
		}
	};

	const startEditing = (asset: ScreenImageAsset) => {
		if (asset.canManage === false) return;
		setEditingId(asset.id);
		setEditName(asset.displayName || asset.originalName || asset.filename);
		const upper = String(asset.category || "GENERAL").toUpperCase();
		const valid =
			upper === "BACKGROUND" || upper === "ICON" || upper === "DECORATION" || upper === "GENERAL"
				? upper
				: "GENERAL";
		setEditCategory(valid);
	};

	const cancelEditing = () => {
		setEditingId(null);
		setEditName("");
	};

	const saveEdit = async (assetId: string) => {
		const trimmed = editName.trim();
		if (!trimmed) {
			message.warning("请输入素材名称");
			return;
		}
		setSavingId(assetId);
		try {
			const updated = await updateScreenImageAsset(assetId, {
				displayName: trimmed,
				category: editCategory,
			});
			setItems((prev) => prev.map((item) => (item.id === assetId ? { ...item, ...updated } : item)));
			setEditingId(null);
			message.success("素材信息已更新");
		} catch (err: unknown) {
			message.error(getScreenImageUploadErrorMessage(err) || "更新失败");
		} finally {
			setSavingId(null);
		}
	};

	const handleDelete = async (assetId: string) => {
		setDeletingId(assetId);
		try {
			await deleteScreenImageAsset(assetId);
			message.success("素材已删除");
			if (items.length <= 1 && page > 0) {
				setPage(page - 1);
			} else {
				await fetchAssets();
			}
		} catch (err: unknown) {
			message.error(getScreenImageUploadErrorMessage(err) || "删除失败");
		} finally {
			setDeletingId(null);
		}
	};

	const handleSelectAsset = (asset: ScreenImageAsset) => {
		if (mode === "select" && onSelect) {
			onSelect(asset.url);
			return;
		}
		void writeTextToClipboard(asset.url).then((copied) => {
			if (copied) {
				message.success("素材链接已复制到剪贴板");
			} else {
				message.info(`素材地址：${asset.url}`);
			}
		});
	};

	return (
		<div style={{ display: "flex", flexDirection: "column", gap: 12 }} data-testid="screen-image-asset-library">
				<div
					style={{
						display: "flex",
						flexWrap: "wrap",
						gap: 8,
						alignItems: "center",
						justifyContent: "space-between",
					}}
				>
					<Space wrap size={6}>
						{SCREEN_IMAGE_FILTER_OPTIONS.map((opt) => (
							<Button
								key={opt.value}
								size="small"
								type={category === opt.value ? "primary" : "default"}
								onClick={() => {
									setCategory(opt.value);
									setPage(0);
								}}
							>
								{opt.label}
							</Button>
						))}
					</Space>

					<Space size={6}>
						<Input.Search
							size="small"
							allowClear
							placeholder="搜索名称/文件名"
							value={keywordInput}
							onChange={(e) => {
								setKeywordInput(e.target.value);
								if (!e.target.value) {
									setAppliedKeyword("");
									setPage(0);
								}
							}}
							onSearch={(val) => {
								setAppliedKeyword(val.trim());
								setPage(0);
							}}
							style={{ width: 200 }}
						/>
						<Select
							size="small"
							value={uploadCategory}
							onChange={(val) => setUploadCategory(val)}
							options={SCREEN_IMAGE_CATEGORY_OPTIONS}
							style={{ width: 92 }}
						/>
						<Button
							size="small"
							type="primary"
							icon={<UploadOutlined />}
							loading={uploading}
							onClick={() => fileInputRef.current?.click()}
						>
							上传素材
						</Button>
						<input
							ref={fileInputRef}
							type="file"
							accept="image/*"
							style={{ display: "none" }}
							onChange={handleUploadFile}
						/>
					</Space>
				</div>

				<Spin spinning={loading}>
					{items.length === 0 && !loading ? (
						<div style={{ padding: "36px 0" }}>
							<Empty description="暂无图片素材，可点击右上角上传素材" />
						</div>
					) : (
						<div
							style={{
								display: "grid",
								gridTemplateColumns: "repeat(auto-fill, minmax(170px, 1fr))",
								gap: 12,
								minHeight: 240,
							}}
						>
							{items.map((asset) => {
								const isSelected = Boolean(selectedUrl && selectedUrl === asset.url);
								const isEditing = editingId === asset.id;
								const canManage = asset.canManage !== false;
								const sizeLabel = formatFileSize(asset.sizeBytes);
								return (
									<div
										key={asset.id}
										style={{
											border: isSelected ? "2px solid #1677ff" : "1px solid rgba(148, 163, 184, 0.35)",
											borderRadius: 8,
											overflow: "hidden",
											display: "flex",
											flexDirection: "column",
											background: "rgba(15, 23, 42, 0.04)",
										}}
									>
										<div
											role="button"
											tabIndex={0}
											title="点击选用该图片"
											onClick={() => {
												if (!isEditing) handleSelectAsset(asset);
											}}
											onKeyDown={(e) => {
												if (!isEditing && (e.key === "Enter" || e.key === " ")) {
													e.preventDefault();
													handleSelectAsset(asset);
												}
											}}
											style={{
												height: 110,
												display: "flex",
												alignItems: "center",
												justifyContent: "center",
												background: "#0f172a",
												cursor: isEditing ? "default" : "pointer",
												padding: 6,
												position: "relative",
											}}
										>
											<img
												src={asset.url}
												alt={asset.displayName || asset.filename}
												style={{
													maxWidth: "100%",
													maxHeight: "100%",
													objectFit: "contain",
													display: "block",
												}}
											/>
											{isSelected && (
												<Tag
													color="blue"
													style={{
														position: "absolute",
														top: 6,
														right: 2,
														margin: 0,
														fontSize: 11,
													}}
												>
													当前
												</Tag>
											)}
										</div>

										<div style={{ padding: 8, display: "flex", flexDirection: "column", gap: 6, flex: 1 }}>
											{isEditing ? (
												<>
													<Input
														size="small"
														value={editName}
														onChange={(e) => setEditName(e.target.value)}
														onPressEnter={() => void saveEdit(asset.id)}
														placeholder="素材名称"
													/>
													<Select
														size="small"
														value={editCategory}
														onChange={(val) => setEditCategory(val)}
														options={SCREEN_IMAGE_CATEGORY_OPTIONS}
														style={{ width: "100%" }}
													/>
													<div style={{ display: "flex", justifyContent: "flex-end", gap: 4 }}>
														<Button size="small" onClick={cancelEditing}>
															取消
														</Button>
														<Button
															size="small"
															type="primary"
															icon={<CheckOutlined />}
															loading={savingId === asset.id}
															onClick={() => void saveEdit(asset.id)}
														>
															保存
														</Button>
													</div>
												</>
											) : (
												<>
													<div
														title={asset.displayName || asset.filename}
														style={{
															fontSize: 12,
															fontWeight: 500,
															overflow: "hidden",
															textOverflow: "ellipsis",
															whiteSpace: "nowrap",
														}}
													>
														{asset.displayName || asset.filename}
													</div>
													<div
														style={{
															display: "flex",
															alignItems: "center",
															justifyContent: "space-between",
															fontSize: 11,
															color: "#64748b",
														}}
													>
														<Tag style={{ margin: 0, fontSize: 11 }}>
															{screenImageCategoryLabel(asset.category)}
														</Tag>
														<span>{sizeLabel}</span>
													</div>
													<div
														style={{
															display: "flex",
															alignItems: "center",
															justifyContent: "space-between",
															marginTop: "auto",
															paddingTop: 4,
														}}
													>
														<Button
															size="small"
															type={isSelected ? "primary" : "default"}
															icon={mode === "manage" ? <CopyOutlined /> : undefined}
															onClick={() => handleSelectAsset(asset)}
														>
															{mode === "select" ? "选用" : "复制链接"}
														</Button>
														{canManage && (
															<Space size={2}>
																<Button
																	size="small"
																	type="text"
																	title="编辑名称与分类"
																	icon={<EditOutlined />}
																	onClick={() => startEditing(asset)}
																/>
																<Popconfirm
																	title="确认删除该图片素材？"
																	description="若已有大屏引用该 URL，删除后图片将无法显示。"
																	okText="删除"
																	cancelText="取消"
																	onConfirm={() => void handleDelete(asset.id)}
																>
																	<Button
																		size="small"
																		type="text"
																		danger
																		title="删除素材"
																		loading={deletingId === asset.id}
																		icon={<DeleteOutlined />}
																	/>
																</Popconfirm>
															</Space>
														)}
													</div>
												</>
											)}
										</div>
									</div>
								);
							})}
						</div>
					)}
				</Spin>

				{total > PAGE_SIZE && (
					<div style={{ display: "flex", justifyContent: "flex-end" }}>
						<Pagination
							size="small"
							current={page + 1}
							pageSize={PAGE_SIZE}
							total={total}
							showSizeChanger={false}
							onChange={(nextPage) => setPage(nextPage - 1)}
						/>
					</div>
				)}
		</div>
	);
}

export function ScreenImageLibraryModal({
	open,
	defaultCategory = "GENERAL",
	selectedUrl,
	onSelect,
	onClose,
}: ScreenImageLibraryModalProps) {
	return (
		<Modal
			title="大屏图片素材库"
			open={open}
			onCancel={onClose}
			footer={null}
			width={820}
			destroyOnClose
		>
			<ScreenImageAssetLibraryPanel
				active={open}
				mode="select"
				defaultCategory={defaultCategory}
				selectedUrl={selectedUrl}
				onSelect={(url) => {
					onSelect(url);
					onClose();
				}}
			/>
		</Modal>
	);
}

export default ScreenImageLibraryModal;
