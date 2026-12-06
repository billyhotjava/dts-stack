import { UploadOutlined } from "@ant-design/icons";
import {
	Alert,
	Button,
	Card,
	Descriptions,
	Divider,
	Form,
	Input,
	List,
	Modal,
	Select,
	Space,
	Spin,
	Tabs,
	Tag,
	Typography,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { toast } from "sonner";
import {
	archiveMetadataStandard,
	createMetadataStandard,
	deleteMetadataStandard,
	deprecateMetadataStandard,
	getMetadataStandardReferences,
	listMetadataStandardVersions,
	listMetadataStandards,
	listReferenceCodes,
	publishMetadataStandard,
	restoreMetadataStandard,
	updateMetadataStandard,
} from "@/api/platformApi";
import { EmptyState } from "@/components/empty-state";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable } from "@/components/table";
import { useGovernanceManageAccess } from "@/hooks/useModuleManageAccess";
import { classificationLabel } from "@/utils/customerDisplayLabels";
import { formatShanghaiTimestamp } from "@/utils/format";
import { normalizeText } from "@/utils/textUtils";
import { MetadataStandardImportModal } from "./MetadataStandardImportModal";
import { StandardDocumentsPanel } from "./StandardDocumentsPanel";
import { StandardPackageActions } from "./StandardPackageActions";
import { resolveStandardOwnerReturnTo } from "./standardOwnerNavigation";

const { Text } = Typography;

const normalizeUpper = (value?: string) => normalizeText(value).toUpperCase();

type MetadataStandardStatus = "DRAFT" | "ACTIVE" | "DEPRECATED" | "ARCHIVED" | string;

type MetadataStandard = {
	id?: string;
	fieldNameCn?: string;
	fieldNameEn?: string;
	dataType?: string;
	dataLength?: number;
	dataPrecision?: number;
	dataScale?: number;
	nullable?: boolean;
	domain?: string;
	description?: string;
	sourceSystem?: string;
	codeSet?: string;
	defaultValue?: string;
	isPk?: boolean;
	securityLevel?: string;
	version?: number;
	status?: MetadataStandardStatus;
	publishedAt?: string | null;
	publishedBy?: string | null;
	deprecatedAt?: string | null;
	deprecatedBy?: string | null;
	archivedAt?: string | null;
	archivedBy?: string | null;
	statusReason?: string | null;
	createdDate?: string | null;
	lastModifiedDate?: string | null;
};

type MetadataStandardVersion = {
	id?: string;
	standardId?: string;
	version?: number;
	status?: MetadataStandardStatus;
	actionType?: string;
	changeSummary?: string | null;
	fieldNameCn?: string;
	fieldNameEn?: string;
	dataType?: string;
	dataLength?: number | null;
	domain?: string;
	description?: string;
	securityLevel?: string;
	snapshotBy?: string | null;
	snapshotAt?: string | null;
};

type LifecycleActionKind = "publish" | "deprecate" | "archive" | "restore";

const STATUS_META: Record<string, { label: string; color: string }> = {
	DRAFT: { label: "草稿", color: "default" },
	ACTIVE: { label: "已发布", color: "success" },
	DEPRECATED: { label: "已停用", color: "warning" },
	ARCHIVED: { label: "已归档", color: "default" },
};

const VERSION_ACTION_LABELS: Record<string, string> = {
	CREATE: "新建",
	UPDATE: "修订",
	PUBLISH: "发布",
	DEPRECATE: "停用",
	ARCHIVE: "归档",
	RESTORE: "恢复",
	ROLLBACK: "回滚",
	BASELINE: "基线快照",
};

const STATUS_FILTER_OPTIONS = [
	{ label: "草稿", value: "DRAFT" },
	{ label: "已发布", value: "ACTIVE" },
	{ label: "已停用", value: "DEPRECATED" },
	{ label: "已归档", value: "ARCHIVED" },
];

const LIFECYCLE_ACTION_META: Record<LifecycleActionKind, { title: string; okText: string; danger?: boolean; successMsg: string }> = {
	publish: { title: "发布字段标准", okText: "确认发布", successMsg: "字段标准已发布生效" },
	deprecate: { title: "停用字段标准", okText: "确认停用", danger: true, successMsg: "字段标准已停用" },
	archive: { title: "归档字段标准", okText: "确认归档", danger: true, successMsg: "字段标准已归档" },
	restore: { title: "恢复字段标准", okText: "恢复为草稿", successMsg: "字段标准已恢复为草稿" },
};

const normalizeStandardStatus = (status?: string | null): string =>
	String(status || "DRAFT")
		.trim()
		.toUpperCase();

const renderStatusTag = (status?: string | null) => {
	const code = normalizeStandardStatus(status);
	const meta = STATUS_META[code] || { label: code || "草稿", color: "default" };
	return <Tag color={meta.color}>{meta.label}</Tag>;
};

type PagedPayload<T> = { content?: T[]; total?: number; page?: number; size?: number };
type ReferenceCodeDirectory = { codeTypeCode?: string; codeTypeName?: string };
type AssetReferenceItem = {
	type?: string;
	label?: string;
	id?: string;
	code?: string;
	name?: string;
	path?: string;
	reason?: string;
};
type AssetReferencePayload = { totalReferences?: number; items?: AssetReferenceItem[] };

const SECURITY_LEVELS = ["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"];
const parseIntOr = (value: string | null, fallback: number) => {
	const parsed = Number.parseInt(String(value || ""), 10);
	return Number.isFinite(parsed) && parsed >= 0 ? parsed : fallback;
};

type ElementsPageProps = {
	embedded?: boolean;
};

const resolveElementsTab = (tabParam: string | null, embedded: boolean): "fields" | "documents" =>
	!embedded && String(tabParam || "").trim().toLowerCase() === "documents" ? "documents" : "fields";

export default function ElementsPage({ embedded = false }: ElementsPageProps = {}) {
	const [searchParams, setSearchParams] = useSearchParams();
	const searchParamsValue = searchParams.toString();
	const tabParam = searchParams.get("tab");
	const [activeTab, setActiveTab] = useState<"fields" | "documents">(() => resolveElementsTab(tabParam, embedded));
	const [createDocGroupSignal, setCreateDocGroupSignal] = useState(0);
	const navigate = useNavigate();

	useEffect(() => {
		setActiveTab(resolveElementsTab(tabParam, embedded));
	}, [tabParam, embedded]);

	const handleTabChange = (nextKey: string) => {
		const resolved = resolveElementsTab(nextKey, embedded);
		setActiveTab(resolved);
		if (embedded) return;
		const params = new URLSearchParams(searchParamsValue);
		if (resolved === "documents") {
			params.set("tab", "documents");
		} else {
			params.delete("tab");
		}
		if (params.toString() !== searchParamsValue) {
			setSearchParams(params, { replace: true });
		}
	};
	const keyword = searchParams.get("keyword") || "";
	const statusFilter = searchParams.get("status") || "";
	const standardPackageApplied = searchParams.get("applied") === "1";
	const returnTarget = useMemo(() => resolveStandardOwnerReturnTo(searchParams), [searchParams]);
	const ownerModelSpecId = searchParams.get("modelSpecId")?.trim();
	const pageNum = parseIntOr(searchParams.get("page"), 0);
	const pageSize = parseIntOr(searchParams.get("size"), 10) || 10;
	const [data, setData] = useState<PagedPayload<MetadataStandard> | null>(null);
	const [loading, setLoading] = useState(false);
	const [modalOpen, setModalOpen] = useState(false);
	const [importModalOpen, setImportModalOpen] = useState(false);
	const [saving, setSaving] = useState(false);
	const [editing, setEditing] = useState<MetadataStandard | null>(null);
	const [detailOpen, setDetailOpen] = useState(false);
	const [detailElement, setDetailElement] = useState<MetadataStandard | null>(null);
	const [referenceLoading, setReferenceLoading] = useState(false);
	const [references, setReferences] = useState<AssetReferencePayload | null>(null);
	const [versionsLoading, setVersionsLoading] = useState(false);
	const [versions, setVersions] = useState<MetadataStandardVersion[]>([]);
	const [lifecycleModal, setLifecycleModal] = useState<{
		row: MetadataStandard;
		action: LifecycleActionKind;
	} | null>(null);
	const [lifecycleReason, setLifecycleReason] = useState("");
	const [lifecycleSubmitting, setLifecycleSubmitting] = useState(false);
	const [codeOptions, setCodeOptions] = useState<ReferenceCodeDirectory[]>([]);
	const [loadError, setLoadError] = useState("");
	const [form] = Form.useForm();
	const canManage = useGovernanceManageAccess();

	const syncQuery = (patch?: { keyword?: string; status?: string; page?: number; size?: number }) => {
		const params = new URLSearchParams(searchParamsValue);
		const nextKeyword = patch?.keyword ?? keyword;
		const nextStatus = patch?.status ?? statusFilter;
		const nextPage = patch?.page ?? pageNum;
		const nextSize = patch?.size ?? pageSize;
		if (nextKeyword?.trim()) {
			params.set("keyword", nextKeyword.trim());
		} else {
			params.delete("keyword");
		}
		if (nextStatus?.trim()) {
			params.set("status", nextStatus.trim().toUpperCase());
		} else {
			params.delete("status");
		}
		if (nextPage > 0) {
			params.set("page", String(nextPage));
		} else {
			params.delete("page");
		}
		if (nextSize !== 10) {
			params.set("size", String(nextSize));
		} else {
			params.delete("size");
		}
		if (params.toString() !== searchParamsValue) setSearchParams(params, { replace: true });
	};

	const loadElements = useCallback(async () => {
		setLoading(true);
		setLoadError("");
		try {
			const resp = (await listMetadataStandards({
				page: pageNum,
				size: pageSize,
				keyword: normalizeText(keyword) || undefined,
				status: normalizeText(statusFilter) || undefined,
			})) as PagedPayload<MetadataStandard>;
			setData(resp || null);
		} catch (err: any) {
			const message = err?.message || "加载数据元失败";
			setLoadError(message);
			toast.error(message);
		} finally {
			setLoading(false);
		}
	}, [keyword, pageNum, pageSize, statusFilter]);

	useEffect(() => {
		void loadElements();
	}, [loadElements]);

	useEffect(() => {
		const loadCodeOptions = async () => {
			try {
				const resp = (await listReferenceCodes({ page: 0, size: 200 })) as PagedPayload<ReferenceCodeDirectory>;
				setCodeOptions(resp?.content ?? []);
			} catch {
				setCodeOptions([]);
			}
		};
		void loadCodeOptions();
	}, []);

	const loadReferences = useCallback(async (id?: string) => {
		if (!id) {
			setReferences(null);
			return;
		}
		setReferenceLoading(true);
		try {
			const resp = (await getMetadataStandardReferences(id)) as AssetReferencePayload;
			setReferences(resp || null);
		} catch (err: any) {
			setReferences(null);
			toast.error(err?.message || "加载引用关系失败");
		} finally {
			setReferenceLoading(false);
		}
	}, []);

	const loadVersions = useCallback(async (id?: string) => {
		if (!id) {
			setVersions([]);
			return;
		}
		setVersionsLoading(true);
		try {
			const resp = await listMetadataStandardVersions(id);
			setVersions(Array.isArray(resp) ? (resp as MetadataStandardVersion[]) : []);
		} catch (err: any) {
			setVersions([]);
			toast.error(err?.message || "加载历史版本失败");
		} finally {
			setVersionsLoading(false);
		}
	}, []);

	const openDetail = useCallback(
		(row: MetadataStandard) => {
			setDetailElement(row);
			setDetailOpen(true);
			void loadReferences(row.id);
			void loadVersions(row.id);
		},
		[loadReferences, loadVersions],
	);

	const openLifecycleAction = (row: MetadataStandard, action: LifecycleActionKind) => {
		if (!canManage) {
			toast.error("当前账号无治理维护权限");
			return;
		}
		if (!row.id) return;
		setLifecycleModal({ row, action });
		setLifecycleReason("");
	};

	const submitLifecycleAction = async () => {
		if (!lifecycleModal?.row.id) return;
		const { row, action } = lifecycleModal;
		const id = row.id as string;
		const reason = lifecycleReason.trim() || undefined;
		setLifecycleSubmitting(true);
		try {
			let updated: MetadataStandard | null = null;
			if (action === "publish") {
				updated = (await publishMetadataStandard(id, reason)) as MetadataStandard;
			} else if (action === "deprecate") {
				updated = (await deprecateMetadataStandard(id, reason)) as MetadataStandard;
			} else if (action === "archive") {
				updated = (await archiveMetadataStandard(id, reason)) as MetadataStandard;
			} else {
				updated = (await restoreMetadataStandard(id, reason)) as MetadataStandard;
			}
			toast.success(LIFECYCLE_ACTION_META[action].successMsg);
			setLifecycleModal(null);
			setLifecycleReason("");
			if (detailOpen && detailElement?.id === id) {
				setDetailElement(updated || detailElement);
				void loadVersions(id);
			}
			await loadElements();
		} catch (err: any) {
			const msg = err?.response?.data?.message || err?.message || "状态流转失败";
			toast.error(String(msg));
		} finally {
			setLifecycleSubmitting(false);
		}
	};

	const openModal = (row?: MetadataStandard) => {
		setEditing(row || null);
		form.resetFields();
		form.setFieldsValue({
			fieldNameCn: row?.fieldNameCn,
			fieldNameEn: row?.fieldNameEn,
			dataType: row?.dataType,
			dataLength: row?.dataLength,
			dataPrecision: row?.dataPrecision,
			dataScale: row?.dataScale,
			nullable: row?.nullable,
			domain: row?.domain,
			description: row?.description,
			sourceSystem: row?.sourceSystem,
			codeSet: row?.codeSet,
			defaultValue: row?.defaultValue,
			isPk: row?.isPk,
			securityLevel: row?.securityLevel,
		});
		setModalOpen(true);
	};

	const submit = async () => {
		if (!canManage) {
			toast.error("当前账号无治理维护权限");
			return;
		}
		setSaving(true);
		try {
			const values = await form.validateFields([
				"fieldNameCn",
				"fieldNameEn",
				"dataType",
				"domain",
				"description",
				"sourceSystem",
			]);
			const payload = {
				fieldNameCn: normalizeText(values.fieldNameCn),
				fieldNameEn: normalizeText(values.fieldNameEn),
				dataType: normalizeText(values.dataType),
				dataLength: form.getFieldValue("dataLength") ?? undefined,
				dataPrecision: form.getFieldValue("dataPrecision") ?? undefined,
				dataScale: form.getFieldValue("dataScale") ?? undefined,
				nullable: form.getFieldValue("nullable"),
				domain: normalizeText(values.domain),
				description: normalizeText(values.description),
				sourceSystem: normalizeText(values.sourceSystem),
				codeSet: normalizeText(form.getFieldValue("codeSet")) || undefined,
				defaultValue: normalizeText(form.getFieldValue("defaultValue")) || undefined,
				isPk: form.getFieldValue("isPk"),
				securityLevel: normalizeUpper(form.getFieldValue("securityLevel")) || undefined,
			};
			if (editing?.id) {
				const updated = (await updateMetadataStandard(editing.id, payload)) as MetadataStandard;
				toast.success("数据元已更新");
				if (detailOpen && detailElement?.id === editing.id) {
					setDetailElement(updated || detailElement);
					void loadVersions(editing.id);
				}
			} else {
				await createMetadataStandard(payload);
				toast.success("数据元已创建");
			}
			setModalOpen(false);
			setEditing(null);
			await loadElements();
		} catch (err: any) {
			toast.error(err?.message || "保存失败");
		} finally {
			setSaving(false);
		}
	};

	const removeElement = (row: MetadataStandard) => {
		if (!canManage) {
			toast.error("当前账号无治理维护权限");
			return;
		}
		if (!row?.id) return;
		void (async () => {
			try {
				const refs = (await getMetadataStandardReferences(row.id as string)) as AssetReferencePayload;
				const impactCount = Number(refs?.totalReferences || 0);
				if (impactCount > 0) {
					Modal.warning({
						title: `删除被拦截：存在 ${impactCount} 个引用对象`,
						content: (
							<List
								size="small"
								dataSource={(refs?.items || []).slice(0, 8)}
								renderItem={(item) => (
									<List.Item>
										<Text>
											{item.label || item.type}：{item.name || item.code || item.id}
										</Text>
									</List.Item>
								)}
							/>
						),
					});
					return;
				}
				Modal.confirm({
					title: "删除数据元？",
					content: "删除后无法恢复。",
					okText: "删除",
					cancelText: "取消",
					onOk: async () => {
						try {
							await deleteMetadataStandard(row.id as string);
							toast.success("数据元已删除");
							await loadElements();
						} catch (err: any) {
							toast.error(err?.message || "删除失败");
						}
					},
				});
			} catch (err: any) {
				toast.error(err?.message || "删除前检查失败");
			}
		})();
	};

	const columns: ColumnsType<MetadataStandard> = [
		{ title: "数据元名称", dataIndex: "fieldNameCn", render: (t) => <Text strong>{t}</Text> },
		{ title: "标准字段名", dataIndex: "fieldNameEn", render: (c) => <Text className="font-mono text-xs">{c}</Text> },
		{ title: "标准类型", dataIndex: "dataType", render: (t) => <Tag color="blue">{t}</Tag> },
		{ title: "长度限制", dataIndex: "dataLength", render: (t) => (t == null ? "-" : t) },
		{
			title: "状态",
			dataIndex: "status",
			width: 96,
			render: (status) => renderStatusTag(status),
		},
		{
			title: "版本",
			dataIndex: "version",
			width: 72,
			render: (v) => <Tag>{`V${v ?? 1}`}</Tag>,
		},
		{ title: "格式规则", dataIndex: "description", ellipsis: true, render: (t) => t || "-" },
		{
			title: "脱敏等级",
			dataIndex: "securityLevel",
			render: (s) => (
				<Tag color={s === "SECRET" || s === "CONFIDENTIAL" ? "red" : "default"}>{classificationLabel(s)}</Tag>
			),
		},
		actionColumn<MetadataStandard>(
			(row) => {
				const status = normalizeStandardStatus(row.status);
				const primaryLifecycleAction =
					status === "DRAFT"
						? {
								key: "publish",
								label: "发布",
								disabled: !canManage,
								onClick: () => openLifecycleAction(row, "publish"),
							}
						: status === "ACTIVE"
							? {
									key: "deprecate",
									label: "停用",
									disabled: !canManage,
									onClick: () => openLifecycleAction(row, "deprecate"),
								}
							: status === "DEPRECATED"
								? {
										key: "archive",
										label: "归档",
										disabled: !canManage,
										onClick: () => openLifecycleAction(row, "archive"),
									}
								: {
										key: "restore",
										label: "恢复",
										disabled: !canManage,
										onClick: () => openLifecycleAction(row, "restore"),
									};
				return [
					{
						key: "detail",
						label: "详情",
						testId: "governance-elements-view-references",
						onClick: () => openDetail(row),
					},
					{
						key: "edit",
						label: "编辑",
						disabled: !canManage || status === "ARCHIVED",
						tooltip: status === "ARCHIVED" ? "已归档标准不可直接编辑，请先恢复" : undefined,
						onClick: () => openModal(row),
					},
					primaryLifecycleAction,
					{
						key: "delete",
						label: "删除",
						danger: true,
						disabled: !canManage,
						onClick: () => removeElement(row),
					},
				];
			},
			{ maxActions: 4 },
		),
	];

	const content = data?.content ?? [];
	const headerActions = (
		<Space wrap>
			{returnTarget ? <Button onClick={() => navigate(returnTarget.href)}>{returnTarget.label}</Button> : null}
			{!embedded && activeTab === "fields" ? <StandardPackageActions source="elements" inline /> : null}
			{activeTab === "documents" ? (
				<Button
					type="primary"
					onClick={() => setCreateDocGroupSignal((value) => value + 1)}
					disabled={!canManage}
					data-testid="governance-documents-create-group"
				>
					+ 新建分组
				</Button>
			) : (
				<>
					<Button
						icon={<UploadOutlined />}
						onClick={() => setImportModalOpen(true)}
						disabled={!canManage}
						data-testid="governance-elements-import-excel-csv"
					>
						导入 Excel/CSV
					</Button>
					<Button
						type="primary"
						onClick={() => openModal()}
						disabled={!canManage}
						data-testid="governance-elements-create"
					>
						+ 新增数据元
					</Button>
				</>
			)}
		</Space>
	);

	return (
		<div className="space-y-4">
			{embedded ? (
				<div className="flex flex-wrap items-start justify-between gap-3 border-b border-slate-200 px-4 py-3">
					<div>
						<div className="font-semibold text-slate-950">数据元</div>
					</div>
					{headerActions}
				</div>
			) : (
				<PageHeader title="字段标准" actions={headerActions} />
			)}
			{returnTarget ? (
				<Alert
					showIcon
					data-testid="standard-owner-context"
					type="info"
					message={ownerModelSpecId ? "正在维护模型字段引用的数据元" : "正在维护建设规划引用的数据元"}
					action={
						<Button size="small" onClick={() => navigate(returnTarget.href)}>
							{returnTarget.label}
						</Button>
					}
				/>
			) : null}
			{!embedded ? (
				<Tabs
					activeKey={activeTab}
					onChange={handleTabChange}
					items={[
						{ key: "fields", label: "字段标准" },
						{ key: "documents", label: "标准文件" },
					]}
				/>
			) : null}
			{activeTab === "documents" ? (
				<StandardDocumentsPanel canManage={canManage} hideHeader createSignal={createDocGroupSignal} />
			) : null}
			<section hidden={activeTab !== "fields"}>
				{loadError ? (
					<Alert
						showIcon
						type="error"
						message="数据元加载失败"
						description={loadError}
						action={
							<Button size="small" onClick={() => void loadElements()}>
								重新加载
							</Button>
						}
					/>
				) : null}
				{standardPackageApplied ? <Alert type="success" showIcon message="标准包已应用" /> : null}

				<Card>
					<Space wrap className="mb-4">
						<Input.Search
							placeholder="搜索数据元..."
							style={{ width: 300 }}
							value={keyword}
							onChange={(e) => {
								syncQuery({ keyword: e.target.value, page: 0 });
							}}
							onSearch={(value) => {
								syncQuery({ keyword: value || "", page: 0 });
							}}
							allowClear
						/>
						<Select
							allowClear
							placeholder="全部状态"
							style={{ width: 140 }}
							value={statusFilter || undefined}
							options={STATUS_FILTER_OPTIONS}
							onChange={(val) => {
								syncQuery({ status: val || "", page: 0 });
							}}
							data-testid="governance-elements-status-filter"
						/>
						<Button
							onClick={() => {
								syncQuery({ keyword: "", status: "", page: 0 });
							}}
						>
							重置
						</Button>
					</Space>
					{loadError && content.length === 0 ? (
						<div className="rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-8 text-center text-sm text-red-700">
							数据元加载失败，请使用上方“重新加载”恢复列表。
						</div>
					) : content.length === 0 && !loading ? (
						<EmptyState title="暂无数据元" description="请先新增数据元规范。" />
					) : (
						<CompactTable
							rowKey={(row) => row.id || row.fieldNameEn || row.fieldNameCn || Math.random().toString(36)}
							dataSource={content}
							columns={columns}
							loading={loading}
							pagination={{
								current: (data?.page ?? 0) + 1,
								pageSize: data?.size ?? pageSize,
								total: data?.total ?? 0,
								showSizeChanger: true,
								pageSizeOptions: [10, 20, 50, 100],
								showTotal: (total) => `共 ${total} 条`,
								onChange: (page, size) => {
									syncQuery({ page: size !== pageSize ? 0 : page - 1, size });
								},
							}}
						/>
					)}
				</Card>

				{activeTab === "fields" && detailOpen && detailElement ? (
					<Card
						data-testid="governance-elements-detail-panel"
						title={`数据元详情：${detailElement.fieldNameCn || detailElement.fieldNameEn || ""}`}
						extra={
							<Space wrap>
								{canManage ? (
									<>
										{normalizeStandardStatus(detailElement.status) === "DRAFT" ||
										normalizeStandardStatus(detailElement.status) === "DEPRECATED" ? (
											<Button
												type="primary"
												data-testid="governance-elements-publish"
												onClick={() => openLifecycleAction(detailElement, "publish")}
											>
												发布
											</Button>
										) : null}
										{normalizeStandardStatus(detailElement.status) === "ACTIVE" ||
										normalizeStandardStatus(detailElement.status) === "DRAFT" ? (
											<Button
												data-testid="governance-elements-deprecate"
												onClick={() => openLifecycleAction(detailElement, "deprecate")}
											>
												停用
											</Button>
										) : null}
										{normalizeStandardStatus(detailElement.status) !== "ARCHIVED" ? (
											<Button
												data-testid="governance-elements-archive"
												onClick={() => openLifecycleAction(detailElement, "archive")}
											>
												归档
											</Button>
										) : null}
										{normalizeStandardStatus(detailElement.status) === "DEPRECATED" ||
										normalizeStandardStatus(detailElement.status) === "ARCHIVED" ? (
											<Button
												data-testid="governance-elements-restore"
												onClick={() => openLifecycleAction(detailElement, "restore")}
											>
												恢复
											</Button>
										) : null}
										<Button
											disabled={normalizeStandardStatus(detailElement.status) === "ARCHIVED"}
											onClick={() => openModal(detailElement)}
										>
											编辑
										</Button>
									</>
								) : null}
								<Button onClick={() => setDetailOpen(false)}>返回数据元列表</Button>
							</Space>
						}
					>
					<Descriptions bordered size="small" column={2}>
						<Descriptions.Item label="数据元名称">{detailElement?.fieldNameCn || "-"}</Descriptions.Item>
						<Descriptions.Item label="标准字段名">{detailElement?.fieldNameEn || "-"}</Descriptions.Item>
						<Descriptions.Item label="生命周期状态">{renderStatusTag(detailElement?.status)}</Descriptions.Item>
						<Descriptions.Item label="当前版本">{`V${detailElement?.version ?? 1}`}</Descriptions.Item>
						<Descriptions.Item label="标准类型">{detailElement?.dataType || "-"}</Descriptions.Item>
						<Descriptions.Item label="长度">{detailElement?.dataLength ?? "-"}</Descriptions.Item>
						<Descriptions.Item label="精度">{detailElement?.dataPrecision ?? "-"}</Descriptions.Item>
						<Descriptions.Item label="小数位">{detailElement?.dataScale ?? "-"}</Descriptions.Item>
						<Descriptions.Item label="可空">
							{detailElement?.nullable == null ? "-" : detailElement?.nullable ? "是" : "否"}
						</Descriptions.Item>
						<Descriptions.Item label="主题域">{detailElement?.domain || "-"}</Descriptions.Item>
						<Descriptions.Item label="来源系统">{detailElement?.sourceSystem || "-"}</Descriptions.Item>
						<Descriptions.Item label="脱敏等级">{detailElement?.securityLevel || "-"}</Descriptions.Item>
						<Descriptions.Item label="码表编码">{detailElement?.codeSet || "-"}</Descriptions.Item>
						<Descriptions.Item label="默认值">{detailElement?.defaultValue || "-"}</Descriptions.Item>
						<Descriptions.Item label="主键字段">
							{detailElement?.isPk == null ? "-" : detailElement?.isPk ? "是" : "否"}
						</Descriptions.Item>
						<Descriptions.Item label="最近发布">
							{detailElement?.publishedAt
								? `${detailElement.publishedBy || "-"} · ${formatShanghaiTimestamp(detailElement.publishedAt)}`
								: "-"}
						</Descriptions.Item>
						<Descriptions.Item label="格式规则" span={2}>
							{detailElement?.description || "-"}
						</Descriptions.Item>
						{detailElement?.statusReason ? (
							<Descriptions.Item label="状态变更说明" span={2}>
								{detailElement.statusReason}
							</Descriptions.Item>
						) : null}
					</Descriptions>
					<Divider />
					<Text strong>历史版本</Text>
					<div className="mt-2" data-testid="governance-elements-version-history">
						{versionsLoading ? (
							<Spin size="small" />
						) : versions.length === 0 ? (
							<Text type="secondary">暂无历史版本记录</Text>
						) : (
							<List
								size="small"
								bordered
								dataSource={versions}
								renderItem={(item) => {
									const actionLabel =
										VERSION_ACTION_LABELS[String(item.actionType || "").toUpperCase()] || item.actionType || "变更";
									return (
										<List.Item>
											<List.Item.Meta
												title={
													<Space size={6} wrap>
														<Tag>{`V${item.version ?? 1}`}</Tag>
														<Tag color="blue">{actionLabel}</Tag>
														{renderStatusTag(item.status)}
														<Text type="secondary" className="text-xs">
															{item.snapshotBy || "-"} · {formatShanghaiTimestamp(item.snapshotAt) || "-"}
														</Text>
													</Space>
												}
												description={
													<div className="space-y-1 text-xs">
														<div>{item.changeSummary || "-"}</div>
														<div className="text-slate-500">
															字段：{item.fieldNameCn || "-"} ({item.fieldNameEn || "-"}) · 类型：{item.dataType || "-"}
															{item.dataLength != null ? `(${item.dataLength})` : ""} · 主题域：{item.domain || "-"} ·
															密级：{classificationLabel(item.securityLevel)}
														</div>
													</div>
												}
											/>
										</List.Item>
									);
								}}
							/>
						)}
					</div>
					<Divider />
					<Text strong>引用关系</Text>
					<div className="mt-2">
						{referenceLoading ? (
							<Spin size="small" />
						) : Number(references?.totalReferences || 0) === 0 ? (
							<Text type="secondary">暂无引用对象</Text>
						) : (
							<List
								size="small"
								dataSource={references?.items || []}
								renderItem={(item) => (
									<List.Item
										actions={[
											item.path ? (
												<Button
													key="jump"
													type="link"
													size="small"
													onClick={() => {
														navigate(item.path as string);
														setDetailOpen(false);
													}}
												>
													跳转
												</Button>
											) : null,
										]}
									>
										<List.Item.Meta
											title={`${item.label || item.type || "引用"} · ${item.name || item.code || item.id || "-"}`}
											description={item.reason || "-"}
										/>
									</List.Item>
								)}
							/>
						)}
					</div>
					</Card>
				) : null}
			</section>

			<Modal
				open={modalOpen}
				title={editing ? "编辑数据元" : "新增数据元"}
				onCancel={() => setModalOpen(false)}
				onOk={submit}
				okText="保存"
				cancelText="取消"
				confirmLoading={saving}
				okButtonProps={{ disabled: !canManage }}
				width={720}
			>
				<Form layout="vertical" form={form}>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="fieldNameCn" label="数据元名称" rules={[{ required: true, message: "请输入名称" }]}>
							<Input placeholder="手机号码" />
						</Form.Item>
						<Form.Item name="fieldNameEn" label="标准字段名" rules={[{ required: true, message: "请输入英文名" }]}>
							<Input placeholder="mobile_no" />
						</Form.Item>
					</div>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="dataType" label="标准类型" rules={[{ required: true, message: "请输入类型" }]}>
							<Input placeholder="STRING" />
						</Form.Item>
						<Form.Item name="dataLength" label="长度限制">
							<Input placeholder="11" />
						</Form.Item>
					</div>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="dataPrecision" label="精度">
							<Input placeholder="可选" />
						</Form.Item>
						<Form.Item name="dataScale" label="小数位">
							<Input placeholder="可选" />
						</Form.Item>
					</div>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="domain" label="主题域" rules={[{ required: true, message: "请输入主题域" }]}>
							<Input placeholder="用户域" />
						</Form.Item>
						<Form.Item name="sourceSystem" label="来源系统" rules={[{ required: true, message: "请输入来源系统" }]}>
							<Input placeholder="ERP" />
						</Form.Item>
					</div>
					<Form.Item name="description" label="格式规则" rules={[{ required: true, message: "请输入描述" }]}>
						<Input.TextArea rows={2} placeholder="Regex 或规则说明" />
					</Form.Item>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="codeSet" label="码表编码">
							<Select
								allowClear
								showSearch
								placeholder="建议选择标准码表"
								options={codeOptions.map((item) => ({
									label:
										item.codeTypeName && item.codeTypeCode
											? `${item.codeTypeName} (${item.codeTypeCode})`
											: `${item.codeTypeName || item.codeTypeCode || ""}`.trim(),
									value: item.codeTypeCode,
								}))}
							/>
						</Form.Item>
						<Form.Item name="defaultValue" label="默认值">
							<Input placeholder="可选" />
						</Form.Item>
					</div>
					<div className="grid gap-4 md:grid-cols-2">
						<Form.Item name="isPk" label="主键字段">
							<Select
								allowClear
								options={[
									{ label: "是", value: true },
									{ label: "否", value: false },
								]}
							/>
						</Form.Item>
						<Form.Item name="nullable" label="可为空">
							<Select
								allowClear
								options={[
									{ label: "是", value: true },
									{ label: "否", value: false },
								]}
							/>
						</Form.Item>
					</div>
					<Form.Item name="securityLevel" label="脱敏等级">
						<Select allowClear options={SECURITY_LEVELS.map((item) => ({ label: item, value: item }))} />
					</Form.Item>
				</Form>
			</Modal>

			<MetadataStandardImportModal
				open={importModalOpen}
				canManage={canManage}
				onClose={() => setImportModalOpen(false)}
				onImported={() => void loadElements()}
			/>

			<Modal
				open={Boolean(lifecycleModal)}
				title={
					lifecycleModal
						? `${LIFECYCLE_ACTION_META[lifecycleModal.action].title}：${lifecycleModal.row.fieldNameCn || lifecycleModal.row.fieldNameEn || ""}`
						: ""
				}
				okText={lifecycleModal ? LIFECYCLE_ACTION_META[lifecycleModal.action].okText : "确认"}
				okButtonProps={{
					danger: lifecycleModal ? Boolean(LIFECYCLE_ACTION_META[lifecycleModal.action].danger) : false,
					loading: lifecycleSubmitting,
				}}
				cancelText="取消"
				onOk={() => void submitLifecycleAction()}
				onCancel={() => {
					if (!lifecycleSubmitting) setLifecycleModal(null);
				}}
				destroyOnClose
			>
				<Space direction="vertical" size={10} className="w-full">
					<div className="text-xs text-slate-600">
						当前状态：{renderStatusTag(lifecycleModal?.row.status)} · 当前版本：V{lifecycleModal?.row.version ?? 1}
					</div>
					<Input.TextArea
						rows={3}
						value={lifecycleReason}
						onChange={(e) => setLifecycleReason(e.target.value)}
						placeholder="请输入本次状态变更说明（可选）"
					/>
				</Space>
			</Modal>
		</div>
	);
}
