import { InboxOutlined, LinkOutlined } from "@ant-design/icons";
import {
	Alert,
	Badge,
	Button,
	Card,
	Collapse,
	Descriptions,
	Divider,
	Form,
	Input,
	List,
	Modal,
	Radio,
	Select,
	Space,
	Spin,
	Tag,
	Tooltip,
	Typography,
	Upload,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { toast } from "sonner";
import { listMetadataStandards, listReferenceCodes } from "@/api/platformApi";
import { EmptyState } from "@/components/empty-state";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable } from "@/components/table";
import { useGovernanceManageAccess } from "@/hooks/useModuleManageAccess";
import { useUserInfo, useUserRoles } from "@/store/userStore";
import { formatShanghaiTimestamp } from "@/utils/format";
import {
	canReviewDocumentFile,
	canWithdrawDocumentFile,
	extractDocumentErrorMessage,
	isEffectiveDocumentStatus,
	isPendingApprovalStatus,
	renderDocumentApprovalTag,
	resolveDocumentActor,
} from "./StandardDocumentFiles";
import {
	approveDocumentFile,
	bindDocumentBasisCodeSets,
	bindDocumentBasisElements,
	createDocumentGroup,
	DOCUMENT_DOMAIN_PRESETS,
	type DocumentFile,
	type DocumentFileLedgerPage,
	type DocumentGroup,
	type DocumentLedgerCounts,
	type DocumentReferencedCodeSet,
	type DocumentReferencedElement,
	type DocumentSettings,
	deleteDocumentGroup,
	downloadDocumentFile,
	generateDocumentGroupCode,
	getDocumentSettings,
	listDocumentFileLedger,
	listDocumentFileVersions,
	listDocumentGroups,
	rejectDocumentFile,
	requestDeleteDocumentFile,
	suggestNextVersion,
	uploadDocumentFile,
	validateDocumentMagicBytes,
	withdrawDocumentFile,
} from "./standardDocumentsApi";

const { Text } = Typography;

type StatusTabKey = "ALL" | "ACTIVE" | "PENDING" | "ARCHIVED" | "REJECTED";

type ElementOption = {
	id: string;
	fieldNameCn?: string;
	fieldNameEn?: string;
	domain?: string;
	status?: string;
};

type CodeSetOption = {
	codeTypeId: string;
	codeTypeCode?: string;
	codeTypeName?: string;
	bizCatalog?: string;
	status?: number;
};

const GOVERNANCE_POLICY_MATRIX = [
	{
		category: "1. 数据标准与元数据管理办法",
		scope: "字段标准、术语词典、代码规范与元数据采集维护",
		entries: [
			{ label: "字段标准", to: "/governance/standards/elements" },
			{ label: "元数据管理", to: "/catalog/metadata-management" },
		],
	},
	{
		category: "2. 数据模型设计规范",
		scope: "数仓分层、主题域划分、维度/事实模型与落标评审",
		entries: [
			{ label: "数仓规划", to: "/data-architecture" },
			{ label: "模型工作台", to: "/data-modeling/dimensions/workbench" },
		],
	},
	{
		category: "3. 数据集成与接口接入规范",
		scope: "数据库/API/流式/文件接入策略、离线填报及对账校验",
		entries: [
			{ label: "数据接入", to: "/foundation/data-sources" },
			{ label: "数据填报", to: "/foundation/data-sources/filling" },
		],
	},
	{
		category: "4. 数据质量管理与清洗规程",
		scope: "质量规则配置、标准联动校验、问题处置与规则清洗",
		entries: [
			{ label: "质量规则", to: "/governance/rules/catalog" },
			{ label: "质量检查", to: "/governance/rules/runs" },
		],
	},
	{
		category: "5. 数据分级分类与脱敏规范",
		scope: "涉密/敏感数据分级标注、敏感识别、脱敏策略及安全保密基线",
		entries: [
			{ label: "分类分级", to: "/security/classification" },
			{ label: "脱敏管理", to: "/security/masking" },
			{ label: "安全保密基线", to: "/security/baseline" },
		],
	},
	{
		category: "6. 数据资产目录与共享开放制度",
		scope: "资产登记检索、访问权限申请审批、API 服务开放",
		entries: [
			{ label: "资产检索", to: "/catalog/search" },
			{ label: "权限审批", to: "/security/dataset-access-approval" },
		],
	},
	{
		category: "7. 指标口径与经营分析规范",
		scope: "原子/派生/复合指标口径定义、指标血缘与看板交付",
		entries: [
			{ label: "原子指标", to: "/data-modeling/metrics/atomic" },
			{ label: "数据大屏", to: "/bi/screens" },
		],
	},
	{
		category: "8. 主数据与非结构化资产管理规程",
		scope: "核心主数据对象维护审批及非结构化文档资产归档",
		entries: [
			{ label: "主数据记录", to: "/governance/master-data/records" },
			{ label: "非结构化文件资产", to: "/catalog/unstructured-assets" },
		],
	},
	{
		category: "9. 数据备份恢复与运维审计规范",
		scope: "备份策略执行、运维告警处置及操作审计证据留存",
		entries: [
			{ label: "备份与恢复", to: "/ops/backup-recovery" },
			{ label: "告警日志", to: "/ops/alerts" },
		],
	},
];

const FORMAT_TAG_COLOR: Record<string, string> = {
	PDF: "red",
	DOCX: "blue",
	DOC: "geekblue",
};

const formatFileSize = (bytes: number) => {
	if (!Number.isFinite(bytes) || bytes <= 0) return "0 KB";
	if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(2)} MB`;
	return `${Math.max(1, Math.ceil(bytes / 1024))} KB`;
};

const normalizeStatusTab = (raw: string | null, canManage: boolean): StatusTabKey => {
	const upper = String(raw || "ALL")
		.trim()
		.toUpperCase();
	if (!canManage) {
		return upper === "ACTIVE" ? "ACTIVE" : "ALL";
	}
	if (upper === "ACTIVE" || upper === "PENDING" || upper === "ARCHIVED" || upper === "REJECTED") {
		return upper;
	}
	return "ALL";
};

const parseNonNegInt = (value: string | null, fallback: number) => {
	const parsed = Number.parseInt(String(value || ""), 10);
	return Number.isFinite(parsed) && parsed >= 0 ? parsed : fallback;
};

const stripFileExtension = (fileName: string) => fileName.replace(/\.[^.]+$/, "").trim();

const triggerBrowserDownload = (blob: Blob, fileName: string) => {
	const url = URL.createObjectURL(blob);
	const link = document.createElement("a");
	link.href = url;
	link.download = fileName || "standard-document";
	document.body.appendChild(link);
	link.click();
	link.remove();
	URL.revokeObjectURL(url);
};

export default function StandardDocumentsPage() {
	const canManage = useGovernanceManageAccess();
	const userInfo = useUserInfo();
	const rawRoles = useUserRoles();
	const actor = useMemo(() => resolveDocumentActor(userInfo, rawRoles), [userInfo, rawRoles]);
	const navigate = useNavigate();
	const [searchParams, setSearchParams] = useSearchParams();
	const searchParamsValue = searchParams.toString();

	const statusTab = normalizeStatusTab(searchParams.get("status"), canManage);
	const keyword = searchParams.get("keyword") || "";
	const domainFilter = searchParams.get("domain") || "";
	const formatFilter = searchParams.get("format") || "";
	const standardIdFilter = searchParams.get("standardId") || "";
	const pageNum = parseNonNegInt(searchParams.get("page"), 0);
	const pageSize = parseNonNegInt(searchParams.get("size"), 10) || 10;

	const [ledger, setLedger] = useState<DocumentFileLedgerPage>({
		content: [],
		total: 0,
		page: 0,
		size: 10,
		counts: { all: 0, active: 0, pending: 0, archived: 0, rejected: 0 },
	});
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState("");
	const [groups, setGroups] = useState<DocumentGroup[]>([]);
	const [groupsLoading, setGroupsLoading] = useState(false);
	const [settings, setSettings] = useState<DocumentSettings>({
		allowedExtensions: ["doc", "docx", "pdf"],
		maxFileSize: 20 * 1024 * 1024,
	});
	const [elementOptions, setElementOptions] = useState<ElementOption[]>([]);
	const [codeSetOptions, setCodeSetOptions] = useState<CodeSetOption[]>([]);

	// Upload / Update version modal state
	const [uploadOpen, setUploadOpen] = useState(false);
	const [replaceTarget, setReplaceTarget] = useState<DocumentFile | null>(null);
	const [groupMode, setGroupMode] = useState<"existing" | "new">("existing");
	const [selectedGroupId, setSelectedGroupId] = useState<string | undefined>();
	const [newGroupName, setNewGroupName] = useState("");
	const [newGroupDomain, setNewGroupDomain] = useState<string>("管理制度");
	const [newGroupCode, setNewGroupCode] = useState("");
	const [showAdvancedCode, setShowAdvancedCode] = useState(false);
	const [uploadVersion, setUploadVersion] = useState("v1");
	const [uploadReason, setUploadReason] = useState("");
	const [uploadElementIds, setUploadElementIds] = useState<string[]>([]);
	const [selectedFile, setSelectedFile] = useState<File | null>(null);
	const [uploadBusy, setUploadBusy] = useState(false);
	const [uploadError, setUploadError] = useState("");

	// Detail & applicable field standards / code sets modal state
	const [detailTarget, setDetailTarget] = useState<DocumentFile | null>(null);
	const [detailElementIds, setDetailElementIds] = useState<string[]>([]);
	const [detailCodeSetIds, setDetailCodeSetIds] = useState<string[]>([]);
	const [detailBindBusy, setDetailBindBusy] = useState(false);
	const [detailCodeSetBindBusy, setDetailCodeSetBindBusy] = useState(false);
	const [detailError, setDetailError] = useState("");

	// Version history modal state
	const [historyTarget, setHistoryTarget] = useState<DocumentFile | null>(null);
	const [historyItems, setHistoryItems] = useState<DocumentFile[]>([]);
	const [historyLoading, setHistoryLoading] = useState(false);
	const [historyError, setHistoryError] = useState("");

	// Review / Withdraw / Delete modals state
	const [reviewTarget, setReviewTarget] = useState<{ file: DocumentFile; action: "approve" | "reject" } | null>(null);
	const [reviewComment, setReviewComment] = useState("");
	const [withdrawTarget, setWithdrawTarget] = useState<DocumentFile | null>(null);
	const [deleteTarget, setDeleteTarget] = useState<DocumentFile | null>(null);
	const [deleteReason, setDeleteReason] = useState("");
	const [actionBusy, setActionBusy] = useState(false);
	const [actionError, setActionError] = useState("");

	// Group management modal state
	const [groupManagerOpen, setGroupManagerOpen] = useState(false);
	const [groupForm] = Form.useForm<{ name: string; domain?: string; code?: string; version: string }>();
	const [groupActionBusy, setGroupActionBusy] = useState(false);
	const [groupError, setGroupError] = useState("");

	const syncQuery = useCallback(
		(patch: {
			status?: StatusTabKey;
			keyword?: string;
			domain?: string;
			format?: string;
			standardId?: string;
			page?: number;
			size?: number;
		}) => {
			const params = new URLSearchParams(searchParamsValue);
			const nextStatus = patch.status ?? statusTab;
			const nextKeyword = patch.keyword ?? keyword;
			const nextDomain = patch.domain ?? domainFilter;
			const nextFormat = patch.format ?? formatFilter;
			const nextStandardId = patch.standardId ?? standardIdFilter;
			const nextPage = patch.page ?? pageNum;
			const nextSize = patch.size ?? pageSize;

			if (nextStatus && nextStatus !== "ALL") params.set("status", nextStatus);
			else params.delete("status");
			if (nextKeyword.trim()) params.set("keyword", nextKeyword.trim());
			else params.delete("keyword");
			if (nextDomain.trim()) params.set("domain", nextDomain.trim());
			else params.delete("domain");
			if (nextFormat.trim()) params.set("format", nextFormat.trim().toUpperCase());
			else params.delete("format");
			if (nextStandardId.trim()) params.set("standardId", nextStandardId.trim());
			else params.delete("standardId");
			if (nextPage > 0) params.set("page", String(nextPage));
			else params.delete("page");
			if (nextSize !== 10) params.set("size", String(nextSize));
			else params.delete("size");

			if (params.toString() !== searchParamsValue) {
				setSearchParams(params, { replace: true });
			}
		},
		[domainFilter, formatFilter, keyword, pageNum, pageSize, searchParamsValue, setSearchParams, standardIdFilter, statusTab],
	);

	const loadLedger = useCallback(async () => {
		setLoading(true);
		setLoadError("");
		try {
			const resp = await listDocumentFileLedger({
				keyword: keyword || undefined,
				domain: domainFilter || undefined,
				format: formatFilter || undefined,
				status: statusTab,
				standardId: standardIdFilter || undefined,
				page: pageNum,
				size: pageSize,
			});
			setLedger({
				content: Array.isArray(resp?.content) ? resp.content : [],
				total: Number(resp?.total ?? 0),
				page: Number(resp?.page ?? pageNum),
				size: Number(resp?.size ?? pageSize),
				counts: resp?.counts ?? { all: 0, active: 0, pending: 0, archived: 0, rejected: 0 },
			});
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, "标准文件台账读取失败");
			setLoadError(msg);
		} finally {
			setLoading(false);
		}
	}, [domainFilter, formatFilter, keyword, pageNum, pageSize, standardIdFilter, statusTab]);

	const loadGroups = useCallback(async () => {
		setGroupsLoading(true);
		try {
			const resp = await listDocumentGroups("", 0, 200);
			setGroups(Array.isArray(resp?.content) ? resp.content : []);
		} catch {
			setGroups([]);
		} finally {
			setGroupsLoading(false);
		}
	}, []);

	const loadElementOptions = useCallback(async () => {
		try {
			const resp = (await listMetadataStandards({ page: 0, size: 200 })) as { content?: ElementOption[] };
			const items = Array.isArray(resp?.content) ? resp.content : [];
			setElementOptions(items.filter((item) => String(item.status || "").toUpperCase() !== "ARCHIVED"));
		} catch {
			setElementOptions([]);
		}
	}, []);

	const loadCodeSetOptions = useCallback(async () => {
		try {
			const resp = (await listReferenceCodes({ page: 0, size: 200 })) as { content?: CodeSetOption[] };
			const items = Array.isArray(resp?.content) ? resp.content : [];
			setCodeSetOptions(items.filter((item) => item?.codeTypeId && item.status !== 2));
		} catch {
			setCodeSetOptions([]);
		}
	}, []);

	useEffect(() => {
		void loadLedger();
	}, [loadLedger]);

	useEffect(() => {
		void loadGroups();
	}, [loadGroups]);

	useEffect(() => {
		if (!canManage) return;
		let active = true;
		void getDocumentSettings()
			.then((cfg) => {
				if (active && cfg) setSettings(cfg);
			})
			.catch(() => undefined);
		void loadElementOptions();
		return () => {
			active = false;
		};
	}, [canManage, loadElementOptions]);

	const domainOptions = useMemo(() => {
		const merged = new Set<string>(DOCUMENT_DOMAIN_PRESETS);
		for (const g of groups) {
			if (g.domain?.trim()) merged.add(g.domain.trim());
		}
		for (const row of ledger.content) {
			if (row.standardDomain?.trim()) merged.add(row.standardDomain.trim());
		}
		return Array.from(merged).map((value) => ({ label: value, value }));
	}, [groups, ledger.content]);

	const counts: DocumentLedgerCounts = ledger.counts ?? { all: 0, active: 0, pending: 0, archived: 0, rejected: 0 };

	const handleDownload = async (file: DocumentFile) => {
		if (!file.standardId) {
			toast.error("缺少标准分组信息，无法下载");
			return;
		}
		try {
			const blob = await downloadDocumentFile(file.standardId, file.id);
			triggerBrowserDownload(blob, file.fileName);
		} catch (cause) {
			toast.error(extractDocumentErrorMessage(cause, "文件下载失败"));
		}
	};

	const openUploadModal = (targetToReplace?: DocumentFile) => {
		setUploadError("");
		setSelectedFile(null);
		setUploadReason("");
		setUploadElementIds([]);
		setShowAdvancedCode(false);
		if (targetToReplace) {
			setReplaceTarget(targetToReplace);
			setGroupMode("existing");
			setSelectedGroupId(targetToReplace.standardId);
			setUploadVersion(suggestNextVersion(targetToReplace.version));
		} else {
			setReplaceTarget(null);
			setGroupMode(groups.length > 0 ? "existing" : "new");
			setSelectedGroupId(standardIdFilter || groups[0]?.id);
			setNewGroupName("");
			setNewGroupDomain(domainFilter || "管理制度");
			setNewGroupCode("");
			setUploadVersion("v1");
		}
		setUploadOpen(true);
	};

	const handleSelectUploadFile = async (candidate: File) => {
		setUploadError("");
		if (!candidate.size) {
			setSelectedFile(null);
			setUploadError("请选择非空文件");
			return Upload.LIST_IGNORE;
		}
		const ext = candidate.name.split(".").pop()?.toLowerCase() || "";
		const allowed = settings.allowedExtensions.map((value) => value.toLowerCase());
		if (allowed.length > 0 && !allowed.includes(ext)) {
			setSelectedFile(null);
			setUploadError(`不支持的文件格式（.${ext || "未知"}），支持：${settings.allowedExtensions.join("、")}`);
			return Upload.LIST_IGNORE;
		}
		if (candidate.size > settings.maxFileSize) {
			setSelectedFile(null);
			setUploadError(`文件大小超过上限（最大 ${Math.ceil(settings.maxFileSize / 1024 / 1024)} MB）`);
			return Upload.LIST_IGNORE;
		}
		const magicErr = await validateDocumentMagicBytes(candidate);
		if (magicErr) {
			setSelectedFile(null);
			setUploadError(magicErr);
			return Upload.LIST_IGNORE;
		}
		setSelectedFile(candidate);
		if (!replaceTarget && groupMode === "new" && !newGroupName.trim()) {
			setNewGroupName(stripFileExtension(candidate.name));
		}
		return false;
	};

	const submitUpload = async () => {
		if (!canManage) return;
		if (!selectedFile) {
			setUploadError("请先选择要上传的标准文件");
			return;
		}
		if (!uploadVersion.trim()) {
			setUploadError("请填写文件版本号");
			return;
		}
		setUploadBusy(true);
		setUploadError("");
		try {
			let targetStandardId = replaceTarget?.standardId || selectedGroupId;
			if (!replaceTarget && groupMode === "new") {
				const trimmedName = newGroupName.trim();
				if (!trimmedName) {
					setUploadError("请填写制度/标准分组名称");
					setUploadBusy(false);
					return;
				}
				const resolvedCode = newGroupCode.trim() || generateDocumentGroupCode(trimmedName);
				if (!/^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(resolvedCode)) {
					setUploadError("标准编码须以英文字母开头，仅含字母、数字、下划线或短横线");
					setUploadBusy(false);
					return;
				}
				const createdGroup = await createDocumentGroup({
					code: resolvedCode,
					name: trimmedName,
					domain: newGroupDomain.trim() || undefined,
					version: uploadVersion.trim(),
				});
				targetStandardId = createdGroup.id;
				await loadGroups();
			}
			if (!targetStandardId) {
				setUploadError("请选择所属制度/标准分组，或切换到「新建分组」一步完成");
				setUploadBusy(false);
				return;
			}
			const uploaded = (await uploadDocumentFile(targetStandardId, selectedFile, uploadVersion.trim(), settings, {
				replaceAttachmentId: replaceTarget?.id,
				changeReason: uploadReason.trim() || undefined,
				elementIds: !replaceTarget && uploadElementIds.length > 0 ? uploadElementIds : undefined,
			})) as DocumentFile | undefined;

			const pending = isPendingApprovalStatus(uploaded?.approvalStatus);
			if (pending && uploadElementIds.length > 0) {
				toast.success("文件已提交待审批；审批生效后可在「详情与适用标准」中确认字段标准关联");
			} else {
				toast.success(
					pending
						? replaceTarget
							? "新版本已提交，等待审批替换生效"
							: "标准文件已提交，等待审批生效"
						: replaceTarget
							? "新版本已替换生效，原版本已自动归档"
							: "标准文件已上传生效",
				);
			}
			setUploadOpen(false);
			setSelectedFile(null);
			setReplaceTarget(null);
			await loadLedger();
		} catch (cause) {
			setUploadError(extractDocumentErrorMessage(cause, "标准文件上传失败"));
		} finally {
			setUploadBusy(false);
		}
	};

	const openDetailModal = (row: DocumentFile) => {
		setDetailError("");
		setDetailTarget(row);
		setDetailElementIds((row.referencedElements || []).map((item) => item.elementId));
		setDetailCodeSetIds((row.referencedCodeSets || []).map((item) => item.codeTypeId));
		if (canManage && elementOptions.length === 0) {
			void loadElementOptions();
		}
		if (canManage && codeSetOptions.length === 0) {
			void loadCodeSetOptions();
		}
	};

	const submitBindElements = async () => {
		if (!canManage || !detailTarget?.standardId) return;
		setDetailBindBusy(true);
		setDetailError("");
		try {
			const updatedRefs = await bindDocumentBasisElements(detailTarget.standardId, detailTarget.id, detailElementIds);
			const nextRefs = Array.isArray(updatedRefs) ? updatedRefs : [];
			setDetailTarget({ ...detailTarget, referencedElements: nextRefs });
			toast.success("适用字段标准关联已保存");
			await loadLedger();
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, "保存适用字段标准失败");
			setDetailError(msg);
		} finally {
			setDetailBindBusy(false);
		}
	};

	const submitBindCodeSets = async () => {
		if (!canManage || !detailTarget?.standardId) return;
		setDetailCodeSetBindBusy(true);
		setDetailError("");
		try {
			const updatedRefs = await bindDocumentBasisCodeSets(detailTarget.standardId, detailTarget.id, detailCodeSetIds);
			const nextRefs = Array.isArray(updatedRefs) ? updatedRefs : [];
			setDetailTarget({ ...detailTarget, referencedCodeSets: nextRefs });
			toast.success("适用公共码表关联已保存");
			await loadLedger();
		} catch (cause) {
			const msg = extractDocumentErrorMessage(cause, "保存适用公共码表失败");
			setDetailError(msg);
		} finally {
			setDetailCodeSetBindBusy(false);
		}
	};

	const openHistoryModal = async (row: DocumentFile) => {
		if (!row.standardId) return;
		setHistoryTarget(row);
		setHistoryItems([]);
		setHistoryError("");
		setHistoryLoading(true);
		try {
			const list = await listDocumentFileVersions(row.standardId, row.id);
			setHistoryItems(Array.isArray(list) ? list : []);
		} catch (cause) {
			setHistoryError(extractDocumentErrorMessage(cause, "版本历史加载失败"));
		} finally {
			setHistoryLoading(false);
		}
	};

	const submitReview = async () => {
		if (!canManage || !reviewTarget?.file.standardId) return;
		setActionBusy(true);
		setActionError("");
		try {
			if (reviewTarget.action === "approve") {
				await approveDocumentFile(reviewTarget.file.standardId, reviewTarget.file.id, reviewComment);
				toast.success("标准文件审批已通过");
			} else {
				await rejectDocumentFile(reviewTarget.file.standardId, reviewTarget.file.id, reviewComment);
				toast.success("标准文件申请已驳回");
			}
			setReviewTarget(null);
			setReviewComment("");
			await loadLedger();
		} catch (cause) {
			setActionError(
				extractDocumentErrorMessage(cause, reviewTarget.action === "approve" ? "审批通过失败" : "审批驳回失败"),
			);
		} finally {
			setActionBusy(false);
		}
	};

	const submitWithdraw = async () => {
		if (!canManage || !withdrawTarget?.standardId) return;
		setActionBusy(true);
		setActionError("");
		try {
			await withdrawDocumentFile(withdrawTarget.standardId, withdrawTarget.id);
			toast.success("已撤回标准文件申请");
			setWithdrawTarget(null);
			await loadLedger();
		} catch (cause) {
			setActionError(extractDocumentErrorMessage(cause, "撤回申请失败"));
		} finally {
			setActionBusy(false);
		}
	};

	const submitDelete = async () => {
		if (!canManage || !deleteTarget?.standardId) return;
		setActionBusy(true);
		setActionError("");
		try {
			const result = await requestDeleteDocumentFile(deleteTarget.standardId, deleteTarget.id, deleteReason);
			toast.success(
				isPendingApprovalStatus(result?.approvalStatus)
					? "删除申请已提交，等待审批后归档"
					: "标准文件已归档删除",
			);
			setDeleteTarget(null);
			setDeleteReason("");
			await loadLedger();
		} catch (cause) {
			setActionError(extractDocumentErrorMessage(cause, "删除申请提交失败"));
		} finally {
			setActionBusy(false);
		}
	};

	const submitCreateGroup = async (values: { name: string; domain?: string; code?: string; version: string }) => {
		if (!canManage) return;
		setGroupActionBusy(true);
		setGroupError("");
		try {
			const code = values.code?.trim() || generateDocumentGroupCode(values.name);
			await createDocumentGroup({
				code,
				name: values.name.trim(),
				domain: values.domain?.trim() || undefined,
				version: values.version.trim() || "v1",
			});
			toast.success("标准文件分组已创建");
			groupForm.resetFields();
			await loadGroups();
		} catch (cause) {
			setGroupError(extractDocumentErrorMessage(cause, "分组创建失败"));
		} finally {
			setGroupActionBusy(false);
		}
	};

	const handleRemoveGroup = (group: DocumentGroup) => {
		if (!canManage) return;
		Modal.confirm({
			title: `确认删除分组“${group.name}”？`,
			content: "若该分组下文件仍被在用字段标准引用，系统将自动拦截删除。",
			okText: "确认删除",
			okButtonProps: { danger: true },
			cancelText: "取消",
			onOk: async () => {
				setGroupError("");
				try {
					await deleteDocumentGroup(group.id);
					toast.success("标准文件分组已删除");
					await loadGroups();
					await loadLedger();
				} catch (cause) {
					const msg = extractDocumentErrorMessage(cause, "删除分组失败");
					setGroupError(msg);
					toast.error(msg);
				}
			},
		});
	};

	const columns: ColumnsType<DocumentFile> = [
		{
			title: "文件名称",
			dataIndex: "fileName",
			ellipsis: true,
			render: (_value, row) => (
				<div className="min-w-0">
					<button
						type="button"
						className="text-left font-medium text-sky-700 hover:underline"
						onClick={() => openDetailModal(row)}
					>
						{row.fileName}
					</button>
					<div className="mt-0.5 flex flex-wrap items-center gap-1.5 text-xs text-slate-500">
						<span>{row.standardName || "未命名分组"}</span>
						{row.standardCode ? <span className="font-mono text-[11px]">{row.standardCode}</span> : null}
						{Number(row.versionCount || 0) > 1 ? (
							<Tag className="m-0 text-[11px]">{row.versionCount} 个版本</Tag>
						) : null}
					</div>
				</div>
			),
		},
		{
			title: "分类",
			dataIndex: "standardDomain",
			width: 110,
			render: (value?: string) => (value ? <Tag>{value}</Tag> : <Text type="secondary">—</Text>),
		},
		{
			title: "格式",
			dataIndex: "format",
			width: 76,
			render: (value?: string, row?: DocumentFile) => {
				const fmt = (value || row?.fileName?.split(".").pop() || "").toUpperCase();
				return fmt ? <Tag color={FORMAT_TAG_COLOR[fmt] || "default"}>{fmt}</Tag> : "—";
			},
		},
		{
			title: "版本",
			dataIndex: "version",
			width: 82,
			render: (value?: string) => <Tag color="blue">{value || "v1"}</Tag>,
		},
		{
			title: "维护状态",
			dataIndex: "approvalStatus",
			width: 150,
			render: (_value, row) => (
				<Space size={4} wrap>
					{renderDocumentApprovalTag(row)}
					{row.pendingAttachmentId ? (
						<Tooltip title={`已有待审替换版本 ${row.pendingVersion || ""}（提交人：${row.pendingSubmittedBy || "-"}）`}>
							<Tag color="processing">替换待审</Tag>
						</Tooltip>
					) : null}
				</Space>
			),
		},
		{
			title: "适用标准",
			dataIndex: "referencedElements",
			width: 240,
			render: (_value, row) => {
				const refs: DocumentReferencedElement[] = Array.isArray(row.referencedElements) ? row.referencedElements : [];
				const codeRefs: DocumentReferencedCodeSet[] = Array.isArray(row.referencedCodeSets)
					? row.referencedCodeSets
					: [];
				if (refs.length === 0 && codeRefs.length === 0) {
					return (
						<button
							type="button"
							className="text-xs text-slate-400 hover:text-sky-600"
							onClick={() => openDetailModal(row)}
						>
							{canManage && isEffectiveDocumentStatus(row.approvalStatus) ? "+ 关联适用标准" : "未关联"}
						</button>
					);
				}
				const outdatedCount =
					refs.filter((item) => item.outdated).length + codeRefs.filter((item) => item.outdated).length;
				return (
					<Space size={[4, 4]} wrap>
						{refs.slice(0, 2).map((ref) => (
							<Tag
								key={`el-${ref.elementId}`}
								color={ref.outdated ? "orange" : "cyan"}
								className="cursor-pointer"
								onClick={() => navigate(`/governance/standards/elements?elementId=${encodeURIComponent(ref.elementId)}`)}
							>
								{ref.fieldNameCn || ref.fieldNameEn}
							</Tag>
						))}
						{codeRefs.slice(0, 1).map((ref) => (
							<Tag
								key={`cs-${ref.codeTypeId}`}
								color={ref.outdated ? "orange" : "purple"}
								className="cursor-pointer"
								onClick={() =>
									navigate(`/governance/standards/reference?codeTypeId=${encodeURIComponent(ref.codeTypeId)}`)
								}
							>
								{`码表:${ref.codeTypeName || ref.codeTypeCode}`}
							</Tag>
						))}
						{refs.length + codeRefs.length > 3 ? (
							<Tag className="cursor-pointer" onClick={() => openDetailModal(row)}>
								+{refs.length + codeRefs.length - 3}
							</Tag>
						) : null}
						{outdatedCount > 0 ? (
							<Tooltip title="存在仍引用旧版文件的字段标准或公共码表，请在详情中核对升级">
								<Tag color="warning" className="cursor-pointer" onClick={() => openDetailModal(row)}>
									{outdatedCount} 项待核对
								</Tag>
							</Tooltip>
						) : null}
					</Space>
				);
			},
		},
		{
			title: "大小",
			dataIndex: "fileSize",
			width: 88,
			render: (value: number) => formatFileSize(value),
		},
		{
			title: "更新时间",
			dataIndex: "createdDate",
			width: 156,
			render: (_value, row) => formatShanghaiTimestamp(row.submittedAt || row.createdDate) || "—",
		},
		actionColumn<DocumentFile>(
			(row) => {
				const effective = isEffectiveDocumentStatus(row.approvalStatus);
				const allowReview = canReviewDocumentFile(row, canManage, actor.login);
				const allowWithdraw = canWithdrawDocumentFile(row, canManage, actor.login, actor.isAdmin);
				return [
					{
						key: "download",
						label: "下载",
						onClick: () => void handleDownload(row),
					},
					{
						key: "detail",
						label: "详情",
						onClick: () => openDetailModal(row),
					},
					{
						key: "versions",
						label: "版本历史",
						onClick: () => void openHistoryModal(row),
					},
					{
						key: "replace",
						label: "更新版本",
						hidden: !canManage || !effective,
						disabled: Boolean(row.pendingAttachmentId),
						tooltip: row.pendingAttachmentId ? "当前已有在途替换审批，审批或撤回后再更新" : undefined,
						onClick: () => openUploadModal(row),
					},
					{
						key: "approve",
						label: "通过",
						hidden: !allowReview,
						onClick: () => {
							setActionError("");
							setReviewComment("");
							setReviewTarget({ file: row, action: "approve" });
						},
					},
					{
						key: "reject",
						label: "驳回",
						hidden: !allowReview,
						danger: true,
						onClick: () => {
							setActionError("");
							setReviewComment("");
							setReviewTarget({ file: row, action: "reject" });
						},
					},
					{
						key: "withdraw",
						label: "撤回申请",
						hidden: !allowWithdraw,
						onClick: () => {
							setActionError("");
							setWithdrawTarget(row);
						},
					},
					{
						key: "delete",
						label: "申请删除",
						hidden: !canManage || !effective,
						danger: true,
						disabled: Boolean(row.pendingAttachmentId),
						tooltip: row.pendingAttachmentId ? "存在待审替换申请，暂不可删除" : undefined,
						onClick: () => {
							setActionError("");
							setDeleteReason("");
							setDeleteTarget(row);
						},
					},
				];
			},
			{ maxActions: 4 },
		),
	];

	const statusOptions: Array<{ value: StatusTabKey; label: React.ReactNode }> = [
		{ value: "ALL", label: `全部 (${counts.all})` },
		{ value: "ACTIVE", label: `已生效 (${counts.active})` },
		...(canManage
			? [
					{
						value: "PENDING" as StatusTabKey,
						label: (
							<Space size={4}>
								<span>待审批</span>
								<Badge count={counts.pending} size="small" showZero color={counts.pending > 0 ? "#fa8c16" : "#d9d9d9"} />
							</Space>
						),
					},
					{ value: "ARCHIVED" as StatusTabKey, label: `历史归档 (${counts.archived})` },
					{ value: "REJECTED" as StatusTabKey, label: `已驳回/撤回 (${counts.rejected})` },
				]
			: []),
	];

	return (
		<div className="space-y-4" data-testid="standard-documents-page">
			<PageHeader
				title="标准文件"
				actions={
					<Space wrap>
						<Button onClick={() => navigate("/governance/standards/elements")}>字段标准</Button>
						<Button
							onClick={() => {
								setGroupError("");
								setGroupManagerOpen(true);
							}}
							data-testid="standard-documents-group-manager-btn"
						>
							分组管理 ({groups.length})
						</Button>
						<Button
							type="primary"
							disabled={!canManage}
							onClick={() => openUploadModal()}
							data-testid="standard-documents-upload-btn"
						>
							上传/送审标准文件
						</Button>
					</Space>
				}
			/>

			{loadError ? (
				<Alert
					type="error"
					showIcon
					message="标准文件台账加载失败"
					description={loadError}
					action={
						<Button size="small" onClick={() => void loadLedger()}>
							重新加载
						</Button>
					}
				/>
			) : null}

			<Card>
				<div className="mb-4 flex flex-wrap items-center justify-between gap-3">
					<Radio.Group
						optionType="button"
						value={statusTab}
						onChange={(e) => syncQuery({ status: e.target.value as StatusTabKey, page: 0 })}
						data-testid="standard-documents-status-tabs"
					>
						{statusOptions.map((item) => (
							<Radio.Button key={item.value} value={item.value}>
								{item.label}
							</Radio.Button>
						))}
					</Radio.Group>
					<Space wrap>
						<Input.Search
							allowClear
							placeholder="搜索文件名、制度名称、编码或说明"
							style={{ width: 260 }}
							value={keyword}
							onChange={(e) => syncQuery({ keyword: e.target.value, page: 0 })}
							onSearch={(val) => syncQuery({ keyword: val || "", page: 0 })}
							data-testid="standard-documents-search"
						/>
						<Select
							allowClear
							placeholder="全部分类"
							style={{ width: 132 }}
							value={domainFilter || undefined}
							options={domainOptions}
							onChange={(val) => syncQuery({ domain: val || "", page: 0 })}
							data-testid="standard-documents-domain-filter"
						/>
						<Select
							allowClear
							placeholder="全部格式"
							style={{ width: 112 }}
							value={formatFilter || undefined}
							options={[
								{ label: "PDF", value: "PDF" },
								{ label: "DOCX", value: "DOCX" },
								{ label: "DOC", value: "DOC" },
							]}
							onChange={(val) => syncQuery({ format: val || "", page: 0 })}
							data-testid="standard-documents-format-filter"
						/>
						<Select
							allowClear
							showSearch
							optionFilterProp="label"
							placeholder="所属制度分组"
							style={{ width: 180 }}
							value={standardIdFilter || undefined}
							options={groups.map((g) => ({ label: g.name, value: g.id }))}
							onChange={(val) => syncQuery({ standardId: val || "", page: 0 })}
							data-testid="standard-documents-group-filter"
						/>
						<Button
							onClick={() =>
								syncQuery({ status: "ALL", keyword: "", domain: "", format: "", standardId: "", page: 0 })
							}
						>
							重置
						</Button>
					</Space>
				</div>

				{!loading && !loadError && ledger.content.length === 0 ? (
					<EmptyState
						title={statusTab === "PENDING" ? "当前无待审批标准文件" : "暂无符合条件的标准文件"}
						description={
							canManage
								? "可点击右上角「上传/送审标准文件」直接上传 Word/PDF 文档，无需提前跳转建分组。"
								: "当前暂无已生效的标准制度文件可供查看。"
						}
					/>
				) : (
					<CompactTable<DocumentFile>
						rowKey="id"
						loading={loading}
						dataSource={ledger.content}
						columns={columns}
						scroll={{ x: 1080 }}
						pagination={{
							current: ledger.page + 1,
							pageSize: ledger.size,
							total: ledger.total,
							showSizeChanger: true,
							pageSizeOptions: [10, 20, 50],
							showTotal: (total) => `共 ${total} 份文件`,
							onChange: (page, size) => syncQuery({ page: size !== pageSize ? 0 : page - 1, size }),
						}}
					/>
				)}
			</Card>

			<Collapse
				size="small"
				items={[
					{
						key: "policy-matrix",
						label: (
							<Space>
								<LinkOutlined />
								<span>九类数据管理制度与平台业务入口对照（展开查阅）</span>
							</Space>
						),
						children: (
							<div className="grid gap-3 md:grid-cols-3" data-testid="standard-documents-policy-matrix">
								{GOVERNANCE_POLICY_MATRIX.map((item) => (
									<div key={item.category} className="rounded-md border border-slate-200 bg-slate-50/60 p-3">
										<div className="text-sm font-medium text-slate-900">{item.category}</div>
										<div className="mt-1 text-xs text-slate-500">{item.scope}</div>
										<div className="mt-2 flex flex-wrap gap-1.5">
											{item.entries.map((entry) => (
												<Button
													key={entry.to}
													size="small"
													type="link"
													className="h-auto p-0 text-xs"
													onClick={() => navigate(entry.to)}
												>
													{entry.label} →
												</Button>
											))}
										</div>
									</div>
								))}
							</div>
						),
					},
				]}
			/>

			{/* One-Step Upload / Update Version Modal */}
			<Modal
				open={uploadOpen}
				title={replaceTarget ? `更新标准文件版本：${replaceTarget.fileName}` : "上传 / 送审标准文件"}
				okText={replaceTarget ? "提交新版本" : "提交上传"}
				cancelText="取消"
				confirmLoading={uploadBusy}
				okButtonProps={{ disabled: !canManage || !selectedFile }}
				width={640}
				onCancel={() => {
					if (!uploadBusy) setUploadOpen(false);
				}}
				onOk={() => void submitUpload()}
				destroyOnClose
			>
				<div className="space-y-4">
					{replaceTarget ? (
						<Alert
							type="info"
							showIcon
							message={`将基于现行文件「${replaceTarget.fileName}」(${replaceTarget.version || "v1"}) 提交新版本替换；审批通过后原版本自动归档，现有字段标准引用保留追溯并提示待核对。`}
						/>
					) : (
						<div className="space-y-3 rounded-md border border-slate-200 bg-slate-50/60 p-3">
							<Radio.Group
								value={groupMode}
								onChange={(e) => setGroupMode(e.target.value)}
								options={[
									{ label: "归属已有制度分组", value: "existing" },
									{ label: "一步新建制度分组并上传", value: "new" },
								]}
							/>
							{groupMode === "existing" ? (
								<Select
									className="w-full"
									showSearch
									optionFilterProp="label"
									placeholder="请选择所属制度/标准分组"
									value={selectedGroupId}
									onChange={(val) => setSelectedGroupId(val)}
									options={groups.map((g) => ({
										label: `${g.name}${g.domain ? `（${g.domain}）` : ""} · ${g.code}`,
										value: g.id,
									}))}
									data-testid="upload-existing-group-select"
								/>
							) : (
								<div className="grid gap-3 md:grid-cols-2">
									<div>
										<div className="mb-1 text-xs font-medium text-slate-700">制度/分组名称 *</div>
										<Input
											placeholder="选择文件后自动填充，可修改"
											value={newGroupName}
											onChange={(e) => setNewGroupName(e.target.value)}
											data-testid="upload-new-group-name"
										/>
									</div>
									<div>
										<div className="mb-1 text-xs font-medium text-slate-700">制度分类</div>
										<Select
											className="w-full"
											value={newGroupDomain}
											onChange={(val) => setNewGroupDomain(val)}
											options={domainOptions}
											data-testid="upload-new-group-domain"
										/>
									</div>
									<div className="md:col-span-2">
										<button
											type="button"
											className="text-xs text-sky-700 hover:underline"
											onClick={() => setShowAdvancedCode((prev) => !prev)}
										>
											{showAdvancedCode ? "收起自定义编码（默认自动生成）" : "自定义标准编码（可选，默认自动生成）"}
										</button>
										{showAdvancedCode ? (
											<Input
												className="mt-1"
												placeholder="留空则自动生成 DOC_YYYYMMDD_XXXX"
												value={newGroupCode}
												onChange={(e) => setNewGroupCode(e.target.value)}
											/>
										) : null}
									</div>
								</div>
							)}
						</div>
					)}

					<div>
						<div className="mb-1 text-xs font-medium text-slate-700">
							选择标准文档（支持 {settings.allowedExtensions.map((v) => `.${v}`).join(" / ")}，最大{" "}
							{Math.ceil(settings.maxFileSize / 1024 / 1024)} MB）*
						</div>
						<Upload.Dragger
							multiple={false}
							maxCount={1}
							accept={settings.allowedExtensions.map((ext) => `.${ext}`).join(",")}
							beforeUpload={(file) => handleSelectUploadFile(file as unknown as File)}
							fileList={selectedFile ? [{ uid: "selected", name: selectedFile.name, status: "done" }] : []}
							onRemove={() => {
								setSelectedFile(null);
								setUploadError("");
							}}
						>
							<p className="ant-upload-drag-icon">
								<InboxOutlined />
							</p>
							<p className="ant-upload-text">点击或拖拽 Word / PDF 标准文件至此区域</p>
							<p className="ant-upload-hint">前端与服务端双重校验文件头签名，上传后按密级加密存储</p>
						</Upload.Dragger>
					</div>

					<div className="grid gap-3 md:grid-cols-2">
						<div>
							<div className="mb-1 text-xs font-medium text-slate-700">版本号 *</div>
							<Input
								value={uploadVersion}
								onChange={(e) => setUploadVersion(e.target.value)}
								placeholder="如 v1 / v2"
								data-testid="upload-version-input"
							/>
						</div>
						<div>
							<div className="mb-1 text-xs font-medium text-slate-700">变更说明</div>
							<Input
								value={uploadReason}
								onChange={(e) => setUploadReason(e.target.value)}
								placeholder={replaceTarget ? "如：2026年度条款修订" : "如：首发制度文档"}
								data-testid="upload-reason-input"
							/>
						</div>
					</div>

					{!replaceTarget ? (
						<div>
							<div className="mb-1 text-xs font-medium text-slate-700">关联适用字段标准（可选）</div>
							<Select
								mode="multiple"
								allowClear
								showSearch
								optionFilterProp="label"
								className="w-full"
								placeholder="可选择本文件适用的字段标准（严格审批模式下生效后可在详情中维护）"
								value={uploadElementIds}
								onChange={(vals) => setUploadElementIds(vals)}
								options={elementOptions.map((item) => ({
									label: `${item.fieldNameCn || item.fieldNameEn} (${item.fieldNameEn || "-"}) · ${item.domain || "-"}`,
									value: item.id,
								}))}
							/>
						</div>
					) : null}

					{uploadError ? <Alert type="error" showIcon message={uploadError} /> : null}
				</div>
			</Modal>

			{/* Detail & Bidirectional Field Standards Modal */}
			<Modal
				open={Boolean(detailTarget)}
				title={detailTarget ? `标准文件详情与适用标准：${detailTarget.fileName}` : "标准文件详情"}
				width={760}
				footer={
					<Space>
						{detailTarget ? (
							<Button onClick={() => void handleDownload(detailTarget)}>下载此文件</Button>
						) : null}
						{detailTarget ? (
							<Button
								onClick={() => {
									const target = detailTarget;
									setDetailTarget(null);
									void openHistoryModal(target);
								}}
							>
								查看版本历史
							</Button>
						) : null}
						<Button type="primary" onClick={() => setDetailTarget(null)}>
							关闭
						</Button>
					</Space>
				}
				onCancel={() => setDetailTarget(null)}
				destroyOnClose
			>
				{detailTarget ? (
					<div className="space-y-4" data-testid="standard-document-detail-modal">
						<Descriptions bordered size="small" column={2}>
							<Descriptions.Item label="文件名称">{detailTarget.fileName}</Descriptions.Item>
							<Descriptions.Item label="当前版本">
								<Tag color="blue">{detailTarget.version || "v1"}</Tag>
							</Descriptions.Item>
							<Descriptions.Item label="所属分组">
								{detailTarget.standardName || "-"}
								{detailTarget.standardCode ? ` (${detailTarget.standardCode})` : ""}
							</Descriptions.Item>
							<Descriptions.Item label="制度分类">{detailTarget.standardDomain || "-"}</Descriptions.Item>
							<Descriptions.Item label="维护状态">{renderDocumentApprovalTag(detailTarget)}</Descriptions.Item>
							<Descriptions.Item label="文件大小">{formatFileSize(detailTarget.fileSize)}</Descriptions.Item>
							<Descriptions.Item label="提交人 / 时间">
								{detailTarget.submittedBy || detailTarget.createdBy || "-"} ·{" "}
								{formatShanghaiTimestamp(detailTarget.submittedAt || detailTarget.createdDate) || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="审批人 / 时间">
								{detailTarget.approvedBy
									? `${detailTarget.approvedBy} · ${formatShanghaiTimestamp(detailTarget.approvedAt) || "-"}`
									: "-"}
							</Descriptions.Item>
							{detailTarget.changeReason ? (
								<Descriptions.Item label="变更说明" span={2}>
									{detailTarget.changeReason}
								</Descriptions.Item>
							) : null}
							{detailTarget.approvalComment ? (
								<Descriptions.Item label="审批意见" span={2}>
									{detailTarget.approvalComment}
								</Descriptions.Item>
							) : null}
						</Descriptions>

						<Divider className="my-3" />

						<div className="space-y-3">
							<div className="flex items-center justify-between">
								<Text strong>适用字段标准（双向关联 · {detailTarget.referencedElements?.length || 0} 项）</Text>
								{canManage && isEffectiveDocumentStatus(detailTarget.approvalStatus) ? (
									<Text type="secondary" className="text-xs">
										保存关联可将待核对字段标准的依据版本同步确认至当前版本 {detailTarget.version || "v1"}
									</Text>
								) : null}
							</div>

							{detailError ? <Alert type="error" showIcon message={detailError} /> : null}

							{canManage && isEffectiveDocumentStatus(detailTarget.approvalStatus) ? (
								<div className="flex flex-wrap items-center gap-2">
									<Select
										mode="multiple"
										allowClear
										showSearch
										optionFilterProp="label"
										className="min-w-[320px] flex-1"
										placeholder="选择适用此标准文件的字段标准"
										value={detailElementIds}
										onChange={(vals) => setDetailElementIds(vals)}
										options={elementOptions.map((item) => ({
											label: `${item.fieldNameCn || item.fieldNameEn} (${item.fieldNameEn || "-"}) · ${item.domain || "-"}`,
											value: item.id,
										}))}
										data-testid="detail-bind-elements-select"
									/>
									<Button
										type="primary"
										loading={detailBindBusy}
										onClick={() => void submitBindElements()}
										data-testid="detail-save-basis-elements"
									>
										保存适用标准关联
									</Button>
								</div>
							) : null}

							{detailTarget.referencedElements && detailTarget.referencedElements.length > 0 ? (
								<List
									size="small"
									bordered
									dataSource={detailTarget.referencedElements}
									renderItem={(ref) => (
										<List.Item
											actions={[
												<Button
													key="jump"
													type="link"
													size="small"
													onClick={() => {
														setDetailTarget(null);
														navigate(`/governance/standards/elements?elementId=${encodeURIComponent(ref.elementId)}`);
													}}
												>
													查看字段标准
												</Button>,
											]}
										>
											<List.Item.Meta
												title={
													<Space size={6} wrap>
														<Text strong>{ref.fieldNameCn || ref.fieldNameEn}</Text>
														<Text className="font-mono text-xs text-slate-500">{ref.fieldNameEn}</Text>
														<Tag>{`已引用 ${ref.basisVersion || "v1"}`}</Tag>
														{ref.outdated ? (
															<Tag color="warning">
																{`文件已升版（${ref.basisVersion || "旧版"} → ${ref.currentVersion || detailTarget.version || "新版"}，待核对）`}
															</Tag>
														) : (
															<Tag color="success">版本一致</Tag>
														)}
													</Space>
												}
												description={`主题域：${ref.domain || "-"} · 字段标准版本：V${ref.elementVersion ?? 1}`}
											/>
										</List.Item>
									)}
								/>
							) : (
								<Text type="secondary" className="text-xs">
									当前尚无字段标准引用此文件作为编制依据。
								</Text>
							)}
						</div>

						<Divider className="my-3" />

						<div className="space-y-3">
							<div className="flex items-center justify-between">
								<Text strong>适用公共码表（双向关联 · {detailTarget.referencedCodeSets?.length || 0} 项）</Text>
							</div>

							{canManage && isEffectiveDocumentStatus(detailTarget.approvalStatus) ? (
								<div className="flex flex-wrap items-center gap-2">
									<Select
										mode="multiple"
										allowClear
										showSearch
										optionFilterProp="label"
										className="min-w-[320px] flex-1"
										placeholder="选择适用此标准文件的公共码表"
										value={detailCodeSetIds}
										onChange={(vals) => setDetailCodeSetIds(vals)}
										options={codeSetOptions.map((item) => ({
											label: `${item.codeTypeName || item.codeTypeCode} (${item.codeTypeCode || item.codeTypeId})`,
											value: item.codeTypeId,
										}))}
										data-testid="detail-bind-code-sets-select"
									/>
									<Button
										type="primary"
										loading={detailCodeSetBindBusy}
										onClick={() => void submitBindCodeSets()}
										data-testid="detail-save-basis-code-sets"
									>
										保存适用码表关联
									</Button>
								</div>
							) : null}

							{detailTarget.referencedCodeSets && detailTarget.referencedCodeSets.length > 0 ? (
								<List
									size="small"
									bordered
									dataSource={detailTarget.referencedCodeSets}
									renderItem={(ref) => (
										<List.Item
											actions={[
												<Button
													key="jump-code-set"
													type="link"
													size="small"
													onClick={() => {
														setDetailTarget(null);
														navigate(`/governance/standards/reference?codeTypeId=${encodeURIComponent(ref.codeTypeId)}`);
													}}
												>
													查看公共码表
												</Button>,
											]}
										>
											<List.Item.Meta
												title={
													<Space size={6} wrap>
														<Text strong>{ref.codeTypeName || ref.codeTypeCode}</Text>
														<Text className="font-mono text-xs text-slate-500">{ref.codeTypeCode}</Text>
														<Tag>{`已引用 ${ref.basisVersion || "v1"}`}</Tag>
														{ref.outdated ? (
															<Tag color="warning">
																{`文件已升版（${ref.basisVersion || "旧版"} → ${ref.currentVersion || detailTarget.version || "新版"}，待核对）`}
															</Tag>
														) : (
															<Tag color="success">版本一致</Tag>
														)}
													</Space>
												}
												description={`业务分类：${ref.bizCatalog || "-"} · 码表版本：${ref.version || "-"}`}
											/>
										</List.Item>
									)}
								/>
							) : (
								<Text type="secondary" className="text-xs">
									当前尚无公共码表引用此文件作为编制依据。
								</Text>
							)}
						</div>
					</div>
				) : null}
			</Modal>

			{/* Version History Modal */}
			<Modal
				open={Boolean(historyTarget)}
				title={historyTarget ? `版本历史追溯：${historyTarget.fileName}` : "版本历史"}
				width={720}
				footer={
					<Button type="primary" onClick={() => setHistoryTarget(null)}>
						关闭
					</Button>
				}
				onCancel={() => setHistoryTarget(null)}
				destroyOnClose
			>
				<div className="space-y-3" data-testid="standard-document-history-modal">
					{historyError ? <Alert type="error" showIcon message={historyError} /> : null}
					{historyLoading ? (
						<div className="py-8 text-center">
							<Spin />
						</div>
					) : historyItems.length === 0 ? (
						<Text type="secondary">暂无历史版本记录</Text>
					) : (
						<List
							size="small"
							bordered
							dataSource={historyItems}
							renderItem={(item) => (
								<List.Item
									actions={[
										<Button key="dl" type="link" size="small" onClick={() => void handleDownload(item)}>
											下载该版本
										</Button>,
									]}
								>
									<List.Item.Meta
										title={
											<Space size={6} wrap>
												<Tag color="blue">{item.version || "v1"}</Tag>
												{renderDocumentApprovalTag(item)}
												<Text strong>{item.fileName}</Text>
												<Text type="secondary" className="text-xs">
													{formatFileSize(item.fileSize)}
												</Text>
											</Space>
										}
										description={
											<div className="space-y-0.5 text-xs">
												<div>
													提交：{item.submittedBy || item.createdBy || "-"} ·{" "}
													{formatShanghaiTimestamp(item.submittedAt || item.createdDate) || "-"}
													{item.approvedBy
														? ` ｜ 审批：${item.approvedBy} · ${formatShanghaiTimestamp(item.approvedAt) || "-"}`
														: ""}
												</div>
												{item.changeReason ? <div>变更说明：{item.changeReason}</div> : null}
												{item.approvalComment ? <div>审批意见：{item.approvalComment}</div> : null}
											</div>
										}
									/>
								</List.Item>
							)}
						/>
					)}
				</div>
			</Modal>

			{/* Approve / Reject Modal */}
			<Modal
				open={Boolean(reviewTarget)}
				title={reviewTarget?.action === "approve" ? "审批通过标准文件申请" : "驳回标准文件申请"}
				okText={reviewTarget?.action === "approve" ? "确认通过" : "确认驳回"}
				cancelText="取消"
				confirmLoading={actionBusy}
				okButtonProps={{ danger: reviewTarget?.action === "reject", disabled: !canManage }}
				onCancel={() => {
					if (!actionBusy) {
						setReviewTarget(null);
						setReviewComment("");
					}
				}}
				onOk={() => void submitReview()}
				destroyOnClose
			>
				<div className="space-y-3">
					<p>
						文件：<strong>{reviewTarget?.file.fileName}</strong>（{reviewTarget?.file.version || "v1"}）
						{reviewTarget?.file.submittedBy ? ` · 提交人：${reviewTarget.file.submittedBy}` : ""}
					</p>
					{reviewTarget?.file.changeReason ? (
						<div className="rounded bg-slate-50 p-2 text-xs text-slate-600">
							变更说明：{reviewTarget.file.changeReason}
						</div>
					) : null}
					<Input.TextArea
						rows={3}
						placeholder="请输入审批意见（可选）"
						value={reviewComment}
						onChange={(e) => setReviewComment(e.target.value)}
					/>
					{actionError ? <Alert type="error" showIcon message={actionError} /> : null}
				</div>
			</Modal>

			{/* Withdraw Modal */}
			<Modal
				open={Boolean(withdrawTarget)}
				title="撤回标准文件申请？"
				okText="确认撤回"
				cancelText="取消"
				confirmLoading={actionBusy}
				okButtonProps={{ disabled: !canManage }}
				onCancel={() => {
					if (!actionBusy) setWithdrawTarget(null);
				}}
				onOk={() => void submitWithdraw()}
				destroyOnClose
			>
				<div className="space-y-3">
					<p>
						确认撤回“<strong>{withdrawTarget?.fileName}</strong>”的待审批申请？撤回后原生效文件保持不变。
					</p>
					{actionError ? <Alert type="error" showIcon message={actionError} /> : null}
				</div>
			</Modal>

			{/* Delete Request Modal */}
			<Modal
				open={Boolean(deleteTarget)}
				title="申请删除标准文件"
				okText="提交删除申请"
				cancelText="取消"
				confirmLoading={actionBusy}
				okButtonProps={{ danger: true, disabled: !canManage }}
				onCancel={() => {
					if (!actionBusy) {
						setDeleteTarget(null);
						setDeleteReason("");
					}
				}}
				onOk={() => void submitDelete()}
				destroyOnClose
			>
				<div className="space-y-3">
					<p>
						确定对“<strong>{deleteTarget?.fileName}</strong>”（{deleteTarget?.version || "v1"}）发起删除申请？
					</p>
					{deleteTarget?.referencedElements && deleteTarget.referencedElements.length > 0 ? (
						<Alert
							type="warning"
							showIcon
							message={`当前有 ${deleteTarget.referencedElements.length} 项在用字段标准引用该文件，请先解除关联后再删除。`}
						/>
					) : null}
					<Input.TextArea
						rows={2}
						placeholder="请输入删除说明（如：制度已废止）"
						value={deleteReason}
						onChange={(e) => setDeleteReason(e.target.value)}
					/>
					{actionError ? <Alert type="error" showIcon message={actionError} /> : null}
				</div>
			</Modal>

			{/* Group Manager Modal */}
			<Modal
				open={groupManagerOpen}
				title="标准文件分组管理"
				width={700}
				footer={
					<Button type="primary" onClick={() => setGroupManagerOpen(false)}>
						关闭
					</Button>
				}
				onCancel={() => setGroupManagerOpen(false)}
				destroyOnClose
			>
				<div className="space-y-4">
					{groupError ? <Alert type="error" showIcon message={groupError} /> : null}
					{canManage ? (
						<Form
							form={groupForm}
							layout="inline"
							initialValues={{ domain: "管理制度", version: "v1" }}
							onFinish={(vals) => void submitCreateGroup(vals)}
							className="flex flex-wrap gap-2"
						>
							<Form.Item name="name" rules={[{ required: true, message: "请输入分组名称" }]}>
								<Input placeholder="新建制度/标准分组名称" style={{ width: 220 }} />
							</Form.Item>
							<Form.Item name="domain">
								<Select style={{ width: 120 }} options={domainOptions} />
							</Form.Item>
							<Form.Item name="version">
								<Input placeholder="v1" style={{ width: 72 }} />
							</Form.Item>
							<Form.Item>
								<Button type="primary" htmlType="submit" loading={groupActionBusy}>
									新建分组
								</Button>
							</Form.Item>
						</Form>
					) : null}
					<CompactTable<DocumentGroup>
						rowKey="id"
						loading={groupsLoading}
						dataSource={groups}
						pagination={{ pageSize: 8 }}
						columns={[
							{ title: "分组名称", dataIndex: "name", ellipsis: true },
							{ title: "编码", dataIndex: "code", width: 150, render: (v?: string) => <Text className="font-mono text-xs">{v}</Text> },
							{ title: "分类", dataIndex: "domain", width: 100, render: (v?: string) => v || "—" },
							actionColumn<DocumentGroup>(
								(row) => [
									{
										key: "filter",
										label: "查看文件",
										onClick: () => {
											setGroupManagerOpen(false);
											syncQuery({ standardId: row.id, page: 0 });
										},
									},
									{
										key: "delete",
										label: "删除",
										hidden: !canManage,
										danger: true,
										onClick: () => handleRemoveGroup(row),
									},
								],
								{ maxActions: 2 },
							),
						]}
					/>
				</div>
			</Modal>
		</div>
	);
}
