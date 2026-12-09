import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Card, Input, Select, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { isAxiosError } from "axios";
import { Bell, CheckCheck, CheckCircle2, ExternalLink, Link2, MessageSquarePlus, Plus, RefreshCw, Shield, Workflow } from "lucide-react";
import { useCallback, useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import apiClient from "@/api/apiClient";
import { listMasterDataApprovals } from "@/api/services/masterDataBusinessService";
import workbenchService, { type WorkbenchTodoItem } from "@/api/services/workbenchService";
import { PlatformSummaryCards } from "@/components/console-page";
import { EmptyState } from "@/components/empty-state";
import { actionColumn, CompactTable } from "@/components/table";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { useRouter } from "@/routes/hooks";
import { useUserInfo, useUserRoles } from "@/store/userStore";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { formatTime } from "@/utils/textUtils";
import { approvalsPath } from "../master-data/masterDataRoutes";
import { useMasterDataQueryKey } from "../master-data/masterDataScope";
import RequirementFeedbackPanel from "./components/RequirementFeedbackPanel";

type UnifiedTodoItem = WorkbenchTodoItem & {
	id?: string;
	route?: string;
	sourceSystem?: string;
	externalTaskId?: string;
	externalUrl?: string;
	dueAt?: string;
	periodKey?: string;
	category?: string;
	actionType?: string;
	standardId?: string;
};

type ExternalTodoRecord = {
	id: string;
	sourceSystem: string;
	externalTaskId: string;
	title: string;
	assigneeLogin: string;
	assigneeDept?: string | null;
	status: string;
	externalUrl?: string | null;
	dueAt?: string | null;
	updatedAt?: string | null;
};

type ExternalSystemLink = {
	id?: string;
	entryKey: string;
	name?: string | null;
	url?: string | null;
	description?: string | null;
	enabled?: boolean | null;
};

type ExternalTodoDraft = {
	sourceSystem: string;
	externalTaskId: string;
	title: string;
	assigneeLogin: string;
	assigneeDept: string;
	externalUrl: string;
};

const EXTERNAL_TODO_ADMIN_ROLES = new Set(["ROLE_ADMIN", "ADMIN", "ROLE_OP_ADMIN", "OP_ADMIN", "OPADMIN"]);

const TYPE_OPTIONS = [
	{ label: "全部", value: "ALL" },
	{ label: "权限审批", value: "ACCESS_APPROVAL" },
	{ label: "标准附件审批", value: "STANDARD_ATTACHMENT_APPROVAL" },
	{ label: "元数据审批", value: "METADATA_APPROVAL" },
	{ label: "生命周期审批", value: "LIFECYCLE_APPROVAL" },
	{ label: "主数据审批", value: "MDM_APPROVAL" },
	{ label: "质量工单", value: "QUALITY" },
	{ label: "质量问题工单", value: "QUALITY_ISSUE" },
	{ label: "结构漂移", value: "SCHEMA_DRIFT" },
	{ label: "数据填报", value: "FILL_TASK" },
	{ label: "需求反馈", value: "REQUIREMENT_FEEDBACK" },
	{ label: "外部待办", value: "EXTERNAL_TODO" },
];

const TODO_TYPE_LABELS = Object.fromEntries(
	TYPE_OPTIONS.filter((option) => option.value !== "ALL").map((option) => [option.value, option.label]),
) as Readonly<Record<string, string>>;

const TODO_COLORS: Record<string, string> = {
	ACCESS_APPROVAL: "orange",
	STANDARD_ATTACHMENT_APPROVAL: "gold",
	METADATA_APPROVAL: "purple",
	LIFECYCLE_APPROVAL: "magenta",
	MDM_APPROVAL: "blue",
	QUALITY: "blue",
	QUALITY_ISSUE: "blue",
	SCHEMA_DRIFT: "green",
	FILL_TASK: "cyan",
	REQUIREMENT_FEEDBACK: "geekblue",
	EXTERNAL_TODO: "volcano",
};

const APPROVAL_TYPES = new Set([
	"ACCESS_APPROVAL",
	"STANDARD_ATTACHMENT_APPROVAL",
	"METADATA_APPROVAL",
	"LIFECYCLE_APPROVAL",
	"MDM_APPROVAL",
]);

const EXTRA_STATUS_LABELS: Record<string, string> = {
	SUBMITTED: "已提交",
	PENDING_UPLOAD: "待审核上传",
	PENDING_DELETE: "待审核删除",
	PENDING_PUBLISH: "待审批发布",
	SECOND_APPROVAL_PENDING: "待二次审批",
};

const todoTypeLabel = (value: unknown): string => TODO_TYPE_LABELS[String(value ?? "")] ?? "其他待办";

const resolveStatusText = (value: unknown): string => {
	const key = String(value ?? "").trim().toUpperCase();
	if (key && EXTRA_STATUS_LABELS[key]) return EXTRA_STATUS_LABELS[key];
	return statusLabel(value);
};

function isSafeInternalRoute(route?: string | null): route is string {
	if (!route) return false;
	const trimmed = route.trim();
	return trimmed.startsWith("/") && !trimmed.startsWith("//");
}

function isSafeHttpUrl(url?: string | null): url is string {
	if (!url) return false;
	const trimmed = url.trim();
	if (!trimmed) return false;
	const lower = trimmed.toLowerCase();
	if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
	try {
		const parsed = new URL(trimmed);
		return parsed.protocol === "http:" || parsed.protocol === "https:";
	} catch {
		return false;
	}
}

function isSafeExternalUrl(url?: string | null): url is string {
	if (!url) return false;
	const trimmed = url.trim();
	if (!trimmed) return false;
	if (trimmed.startsWith("/") && !trimmed.startsWith("//")) return true;
	if (isSafeHttpUrl(trimmed)) return true;
	return false;
}

function internalActionLabel(type: string): string {
	if (APPROVAL_TYPES.has(type)) return "前往审批";
	if (type === "FILL_TASK") return "前往填报";
	if (type === "REQUIREMENT_FEEDBACK") return "查看需求";
	return "前往处理";
}

type PortalNotificationItem = {
	sourceType: string;
	sourceId: string;
	title: string;
	summary?: string;
	severity?: string;
	route?: string;
	occurredAt?: string;
	read?: boolean;
};

const NOTIFICATION_TYPE_OPTIONS = [
	{ label: "全部通知", value: "ALL" },
	{ label: "新增报表通知", value: "NEW_REPORT" },
	{ label: "待审批提醒", value: "APPROVAL_PENDING" },
	{ label: "需求反馈回复", value: "REQUIREMENT_REPLY" },
	{ label: "待填报任务", value: "FILL_TASK" },
	{ label: "质量告警", value: "QUALITY_ALERT" },
	{ label: "运维告警", value: "OPS_ALERT" },
];

const NOTIFICATION_TYPE_META: Record<string, { label: string; color: string }> = {
	NEW_REPORT: { label: "新增报表", color: "blue" },
	APPROVAL_PENDING: { label: "待审批", color: "gold" },
	REQUIREMENT_REPLY: { label: "需求反馈", color: "purple" },
	FILL_TASK: { label: "待填报", color: "cyan" },
	QUALITY_ALERT: { label: "质量告警", color: "orange" },
	OPS_ALERT: { label: "运维告警", color: "red" },
};

function resolveInitialTab(): "todos" | "notifications" | "requirements" {
	if (typeof window === "undefined") return "todos";
	try {
		const params = new URLSearchParams(window.location.search || "");
		const tab = params.get("tab");
		if (tab === "requirements") return "requirements";
		if (tab === "notifications") return "notifications";
		return "todos";
	} catch {
		return "todos";
	}
}

function stripExternalTitlePrefix(title?: string, sourceSystem?: string): string {
	const raw = String(title || "").trim();
	if (!raw) return "外部待办";
	if (sourceSystem) {
		const prefix = `[${sourceSystem}] `;
		if (raw.startsWith(prefix)) {
			return raw.slice(prefix.length).trim() || raw;
		}
	}
	return raw;
}

export default function Page() {
	const { push } = useRouter();
	const canAccess = useMenuRouteAccess();
	const userInfo = useUserInfo();
	const rawRoles = useUserRoles();
	const mdmQueryKey = useMasterDataQueryKey();
	const mdmApprovalRoute = approvalsPath();
	const canAccessMdmApprovals = canAccess(mdmApprovalRoute);

	const currentLogin = useMemo(() => {
		const bag = (userInfo || {}) as Record<string, unknown>;
		const candidate = userInfo?.username || bag.preferredUsername || bag.preferred_username || "";
		return String(candidate).trim();
	}, [userInfo]);

	const isExternalTodoAdmin = useMemo(() => {
		if (currentLogin.toLowerCase() === "opadmin") return true;
		const list = Array.isArray(rawRoles) ? rawRoles : [];
		return list.some((role) => EXTERNAL_TODO_ADMIN_ROLES.has(String(role || "").trim().toUpperCase()));
	}, [currentLogin, rawRoles]);

	const [activeView, setActiveView] = useState<"todos" | "notifications" | "requirements">(resolveInitialTab);
	const [workbenchTodos, setWorkbenchTodos] = useState<UnifiedTodoItem[]>([]);
	const mdmApprovals = useQuery({
		queryKey: [...mdmQueryKey, "approvals", "review", "BUILTIN"],
		queryFn: async ({ signal }) => {
			const tickets = await listMasterDataApprovals("review", signal, "BUILTIN");
			if (!Array.isArray(tickets)) throw new Error("主数据审批列表格式无效");
			return tickets;
		},
		enabled: canAccessMdmApprovals && activeView === "todos",
		gcTime: 0,
		retry: false,
	});
	const mdmTodosFailed = canAccessMdmApprovals && mdmApprovals.isError;
	const mdmTodosForbidden = isAxiosError(mdmApprovals.error) && mdmApprovals.error.response?.status === 403;
	const todos = useMemo<UnifiedTodoItem[]>(() => {
		if (!canAccessMdmApprovals || mdmTodosFailed || !mdmApprovals.data?.length) return workbenchTodos;
		const approvalTodos = mdmApprovals.data
			.filter((ticket) => ticket.provider === "BUILTIN" && ticket.status === "PENDING")
			.map((ticket) => ({
				id: ticket.id,
				type: "MDM_APPROVAL",
				title: [ticket.objectName, ticket.businessKey, `V${ticket.version}`].filter(Boolean).join(" · "),
				message: [ticket.domainName, ticket.subjectType === "DEFINITION" ? "对象定义" : "业务记录"].join(" · "),
				status: ticket.status,
				requester: ticket.submitterId,
				createdAt: ticket.createdAt,
				route: mdmApprovalRoute,
			}));
		return [...workbenchTodos, ...approvalTodos];
	}, [canAccessMdmApprovals, mdmApprovalRoute, mdmApprovals.data, mdmTodosFailed, workbenchTodos]);
	const [notifications, setNotifications] = useState<PortalNotificationItem[]>([]);
	const [notificationsLoading, setNotificationsLoading] = useState(false);
	const [notificationTypeFilter, setNotificationTypeFilter] = useState<string>("ALL");
	const [notificationUnreadOnly, setNotificationUnreadOnly] = useState(false);
	const [markingAllRead, setMarkingAllRead] = useState(false);
	const [externalTodoMeta, setExternalTodoMeta] = useState<Record<string, ExternalTodoRecord>>({});
	const [externalLinks, setExternalLinks] = useState<ExternalSystemLink[]>([]);
	const [linksLoading, setLinksLoading] = useState(false);
	const [loading, setLoading] = useState(false);
	const [mutatingTodoKey, setMutatingTodoKey] = useState<string | null>(null);
	const [typeFilter, setTypeFilter] = useState<string>("ALL");

	const [registerPanelOpen, setRegisterPanelOpen] = useState(false);
	const [registerSaving, setRegisterSaving] = useState(false);
	const [registerError, setRegisterError] = useState("");
	const [draft, setDraft] = useState<ExternalTodoDraft>({
		sourceSystem: "OA",
		externalTaskId: "",
		title: "",
		assigneeLogin: "",
		assigneeDept: "",
		externalUrl: "",
	});

	const loadNotifications = useCallback(async (onlyUnread = notificationUnreadOnly, sourceType = notificationTypeFilter) => {
		setNotificationsLoading(true);
		try {
			const list = await apiClient.get<PortalNotificationItem[]>({
				url: "/notifications",
				params: {
					unreadOnly: onlyUnread,
					sourceType: sourceType !== "ALL" ? sourceType : undefined,
					limit: 100,
				},
				_skipErrorToast: true,
			} as any);
			setNotifications(Array.isArray(list) ? list : []);
		} catch {
			setNotifications([]);
		} finally {
			setNotificationsLoading(false);
		}
	}, [notificationTypeFilter, notificationUnreadOnly]);

	const loadExternalLinks = useCallback(async () => {
		setLinksLoading(true);
		try {
			const list = await apiClient.get<ExternalSystemLink[]>({
				url: "/infra/external-links",
				_skipErrorToast: true,
			} as any);
			setExternalLinks(Array.isArray(list) ? list : []);
		} catch {
			setExternalLinks([]);
		} finally {
			setLinksLoading(false);
		}
	}, []);

	const loadTodos = useCallback(async () => {
		setLoading(true);
		try {
			const list = await workbenchService.todos();
			setWorkbenchTodos(Array.isArray(list) ? (list as UnifiedTodoItem[]) : []);
		} catch {
			setWorkbenchTodos([]);
		} finally {
			setLoading(false);
		}
		if (isExternalTodoAdmin) {
			try {
				const rawExternal = await apiClient.get<ExternalTodoRecord[]>({
					url: "/internal/workbench/external-todos",
					_skipErrorToast: true,
				} as any);
				const index: Record<string, ExternalTodoRecord> = {};
				if (Array.isArray(rawExternal)) {
					for (const item of rawExternal) {
						if (item.sourceSystem && item.externalTaskId) {
							index[`${item.sourceSystem}::${item.externalTaskId}`] = item;
						}
					}
				}
				setExternalTodoMeta(index);
			} catch {
				setExternalTodoMeta({});
			}
		}
	}, [isExternalTodoAdmin]);

	useEffect(() => {
		void loadTodos();
	}, [loadTodos]);

	useEffect(() => {
		void loadExternalLinks();
	}, [loadExternalLinks]);

	useEffect(() => {
		if (activeView === "notifications") {
			void loadNotifications();
		}
	}, [activeView, loadNotifications]);

	useEffect(() => {
		if (typeof window === "undefined") return;
		const onSwitchTab = (event: Event) => {
			const detail = (event as CustomEvent<string>).detail;
			if (detail === "requirements" || detail === "todos" || detail === "notifications") {
				setActiveView(detail);
			}
		};
		window.addEventListener("dts:workflow-tab", onSwitchTab);
		return () => {
			window.removeEventListener("dts:workflow-tab", onSwitchTab);
		};
	}, []);

	const handleMarkAllNotificationsRead = async () => {
		setMarkingAllRead(true);
		try {
			await apiClient.post({ url: "/notifications/read", data: { all: true } });
			toast.success("全部通知已标为已读");
			setNotifications((prev) => (notificationUnreadOnly ? [] : prev.map((item) => ({ ...item, read: true }))));
		} catch {
			// handled by interceptor
		} finally {
			setMarkingAllRead(false);
		}
	};

	const handleOpenNotification = async (item: PortalNotificationItem) => {
		if (!item.read) {
			setNotifications((prev) =>
				prev
					.map((entry) =>
						entry.sourceType === item.sourceType && entry.sourceId === item.sourceId
							? { ...entry, read: true }
							: entry,
					)
					.filter((entry) => !(notificationUnreadOnly && entry.read)),
			);
			try {
				await apiClient.post({
					url: "/notifications/read",
					data: { sourceType: item.sourceType, sourceId: item.sourceId },
					_skipErrorToast: true,
				} as any);
			} catch {
				// ignore optimistic sync failure
			}
		}
		if (isSafeInternalRoute(item.route)) {
			push(item.route.trim());
		}
	};

	const visibleExternalLinks = useMemo(
		() => externalLinks.filter((item) => item.enabled !== false && isSafeHttpUrl(item.url)),
		[externalLinks],
	);

	const handleOpenExternalSystem = (link: ExternalSystemLink) => {
		if (!isSafeHttpUrl(link.url)) return;
		if (link.entryKey) {
			void apiClient
				.post({
					url: `/infra/external-links/${encodeURIComponent(link.entryKey)}/visit`,
					data: { source: "workbench_todo_sso" },
					_skipErrorToast: true,
				} as any)
				.catch(() => undefined);
		}
		window.open(link.url.trim(), "_blank", "noopener,noreferrer");
	};

	const handleUpdateExternalTodoStatus = async (record: UnifiedTodoItem, nextStatus: "DONE" | "CANCELLED") => {
		if (!isExternalTodoAdmin || !record.sourceSystem || !record.externalTaskId) return;
		const key = `${record.sourceSystem}::${record.externalTaskId}`;
		const existing = externalTodoMeta[key];
		setMutatingTodoKey(key);
		try {
			await apiClient.put({
				url: "/internal/workbench/external-todos",
				data: {
					sourceSystem: record.sourceSystem,
					externalTaskId: record.externalTaskId,
					title: existing?.title || stripExternalTitlePrefix(record.title, record.sourceSystem),
					assigneeLogin: existing?.assigneeLogin || currentLogin || "opadmin",
					assigneeDept: existing?.assigneeDept || undefined,
					status: nextStatus,
					externalUrl: existing?.externalUrl ?? record.externalUrl ?? undefined,
					dueAt: existing?.dueAt ?? record.dueAt ?? undefined,
				},
			});
			toast.success(nextStatus === "DONE" ? "外部待办已标记为已办" : "外部待办已忽略");
			await loadTodos();
		} catch {
			// handled by interceptor
		} finally {
			setMutatingTodoKey(null);
		}
	};

	const openRegisterExternalTodoPanel = () => {
		setRegisterError("");
		setDraft({
			sourceSystem: "OA",
			externalTaskId: `EXT-${Date.now()}`,
			title: "",
			assigneeLogin: currentLogin || "opadmin",
			assigneeDept: "",
			externalUrl: "",
		});
		setRegisterPanelOpen(true);
	};

	const handleRegisterExternalTodo = async () => {
		const sourceSystem = draft.sourceSystem.trim();
		const externalTaskId = draft.externalTaskId.trim();
		const title = draft.title.trim();
		const assigneeLogin = draft.assigneeLogin.trim();
		const externalUrl = draft.externalUrl.trim();
		if (!sourceSystem || !externalTaskId || !title || !assigneeLogin) {
			setRegisterError("请填写来源系统、外部任务编号、待办标题与办理人账号");
			return;
		}
		if (externalUrl && !isSafeExternalUrl(externalUrl)) {
			setRegisterError("外部跳转地址仅支持 http://、https:// 或站内相对路径");
			return;
		}
		setRegisterSaving(true);
		setRegisterError("");
		try {
			await apiClient.put({
				url: "/internal/workbench/external-todos",
				data: {
					sourceSystem,
					externalTaskId,
					title,
					assigneeLogin,
					assigneeDept: draft.assigneeDept.trim() || undefined,
					status: "OPEN",
					externalUrl: externalUrl || undefined,
				},
			});
			toast.success("外部待办样例已登记");
			setRegisterPanelOpen(false);
			await loadTodos();
		} catch (cause) {
			setRegisterError(cause instanceof Error ? cause.message : "外部待办登记失败");
		} finally {
			setRegisterSaving(false);
		}
	};

	const filteredTodos = useMemo(() => {
		if (typeFilter === "ALL") return todos;
		return todos.filter((item) => item.type === typeFilter);
	}, [todos, typeFilter]);

	const stats = useMemo(
		() => [
			{
				label: "全部待办",
				value: todos.length,
				icon: <Workflow className="h-5 w-5" />,
			},
			{
				label: "审批待办",
				value: todos.filter((item) => APPROVAL_TYPES.has(item.type)).length,
				icon: <Shield className="h-5 w-5" />,
				tone: "warning" as const,
			},
			{
				label: "质量与填报",
				value: todos.filter((item) => item.type === "QUALITY" || item.type === "SCHEMA_DRIFT" || item.type === "FILL_TASK")
					.length,
				icon: <CheckCircle2 className="h-5 w-5" />,
				tone: "info" as const,
			},
			{
				label: "需求与外部待办",
				value: todos.filter((item) => item.type === "REQUIREMENT_FEEDBACK" || item.type === "EXTERNAL_TODO").length,
				icon: <ExternalLink className="h-5 w-5" />,
				tone: "success" as const,
			},
		],
		[todos],
	);

	const columns: ColumnsType<UnifiedTodoItem> = [
		{
			title: "类型",
			dataIndex: "type",
			width: 150,
			render: (value) => <Tag color={TODO_COLORS[value || ""] || "default"}>{todoTypeLabel(value)}</Tag>,
		},
		{
			title: "事项",
			dataIndex: "title",
			sorter: (a, b) => (a.title || "").localeCompare(b.title || ""),
			render: (value, record) => (
				<div className="space-y-1">
					<div className="flex flex-wrap items-center gap-1.5 font-medium text-foreground">
						<span>{value || "-"}</span>
						{record.sourceSystem ? <Tag color="volcano">{record.sourceSystem}</Tag> : null}
						{record.periodKey ? <Tag>{record.periodKey}</Tag> : null}
					</div>
					{record.message ? <div className="text-sm text-muted-foreground">{record.message}</div> : null}
					{record.requester || record.dueAt ? (
						<div className="flex flex-wrap gap-3 text-xs text-muted-foreground">
							{record.requester ? <span>发起人：{record.requester}</span> : null}
							{record.dueAt ? <span>截止时间：{formatTime(record.dueAt)}</span> : null}
						</div>
					) : null}
				</div>
			),
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 140,
			render: (value) => resolveStatusText(value),
		},
		{
			title: "时间",
			dataIndex: "createdAt",
			sorter: (a, b) => {
				const ta = a.createdAt ? new Date(a.createdAt as any).getTime() : 0;
				const tb = b.createdAt ? new Date(b.createdAt as any).getTime() : 0;
				return ta - tb;
			},
			width: 200,
			render: (value) => formatTime(value),
		},
		actionColumn<UnifiedTodoItem>(
			(record) => {
				const isLegacyType =
					record.type === "ACCESS_APPROVAL" || record.type === "QUALITY" || record.type === "SCHEMA_DRIFT";
				const safeRoute = isSafeInternalRoute(record.route) ? record.route.trim() : null;
				const safeExternalUrl = isSafeExternalUrl(record.externalUrl) ? record.externalUrl.trim() : null;
				const extKey =
					record.sourceSystem && record.externalTaskId ? `${record.sourceSystem}::${record.externalTaskId}` : "";
				const canManageExternal = Boolean(isExternalTodoAdmin && record.type === "EXTERNAL_TODO" && extKey);
				const isUpdatingExternal = Boolean(extKey && mutatingTodoKey === extKey);

				return [
					{
						key: "approval",
						label: "前往审批",
						hidden: record.type !== "ACCESS_APPROVAL" || !canAccess("/security/dataset-access-approval"),
						onClick: () => push("/security/dataset-access-approval"),
					},
					{
						key: "quality",
						label: "查看质量",
						hidden: record.type !== "QUALITY" || (!safeRoute && !canAccess("/governance/rules/catalog")),
						onClick: () =>
							push(
								safeRoute ||
									(canAccess("/governance/rules/catalog") ? "/governance/rules/catalog" : "/governance/rules/runs"),
							),
					},
					{
						key: "drift",
						label: "查看",
						hidden: record.type !== "SCHEMA_DRIFT" || !canAccess("/catalog/assets"),
						onClick: () => push("/catalog/assets"),
					},
					{
						key: "internal-route",
						label: internalActionLabel(record.type),
						hidden:
							isLegacyType ||
							record.type === "EXTERNAL_TODO" ||
							(record.type !== "REQUIREMENT_FEEDBACK" && !safeRoute),
						onClick: () => {
							if (record.type === "REQUIREMENT_FEEDBACK") {
								setActiveView("requirements");
								return;
							}
							if (safeRoute) push(safeRoute);
						},
					},
					{
						key: "external-open",
						label: "打开外部任务",
						hidden: record.type !== "EXTERNAL_TODO" || !safeExternalUrl,
						onClick: () => {
							if (safeExternalUrl) {
								window.open(safeExternalUrl, "_blank", "noopener,noreferrer");
							}
						},
					},
					{
						key: "external-done",
						label: "标记已办",
						hidden: !canManageExternal,
						loading: isUpdatingExternal,
						disabled: Boolean(mutatingTodoKey),
						onClick: () => void handleUpdateExternalTodoStatus(record, "DONE"),
					},
					{
						key: "external-cancel",
						label: "忽略",
						danger: true,
						hidden: !canManageExternal,
						loading: isUpdatingExternal,
						disabled: Boolean(mutatingTodoKey),
						onClick: () => void handleUpdateExternalTodoStatus(record, "CANCELLED"),
					},
				];
			},
			{ width: 240, fixed: false },
		),
	];

	const notificationColumns: ColumnsType<PortalNotificationItem> = [
		{
			title: "通知类型",
			dataIndex: "sourceType",
			width: 130,
			render: (value: string) => {
				const meta = NOTIFICATION_TYPE_META[String(value || "").toUpperCase()] ?? {
					label: value || "系统通知",
					color: "default",
				};
				return <Tag color={meta.color}>{meta.label}</Tag>;
			},
		},
		{
			title: "通知标题与说明",
			dataIndex: "title",
			render: (value: string, record) => (
				<div className="space-y-1">
					<div className="flex flex-wrap items-center gap-2 font-medium text-foreground">
						<span>{value || "-"}</span>
						{!record.read ? <Tag color="error">未读</Tag> : <Tag>已读</Tag>}
					</div>
					{record.summary ? <div className="text-sm text-muted-foreground">{record.summary}</div> : null}
				</div>
			),
		},
		{
			title: "发布/发生时间",
			dataIndex: "occurredAt",
			width: 200,
			render: (value) => formatTime(value),
		},
		actionColumn<PortalNotificationItem>(
			(record) => [
				{
					key: "open",
					label: isSafeInternalRoute(record.route) ? "查看详情" : "标为已读",
					hidden: Boolean(record.read && !isSafeInternalRoute(record.route)),
					onClick: () => void handleOpenNotification(record),
				},
			],
			{ width: 130, fixed: false },
		),
	];

	const unreadNotificationCount = notifications.filter((item) => !item.read).length;

	return (
		<div className="space-y-6">
			<Card
				title="待办中心"
				extra={
					<Space>
						<Button disabled={!canAccess("/workbench")} onClick={() => push("/workbench")}>
							返回工作台
						</Button>
						<Button
							type={activeView === "todos" ? "primary" : "default"}
							onClick={() => setActiveView("todos")}
						>
							待办清单
						</Button>
						<Button
							type={activeView === "notifications" ? "primary" : "default"}
							data-testid="workflow-center-notifications-btn"
							onClick={() => setActiveView("notifications")}
						>
							<span className="inline-flex items-center gap-1">
								<Bell className="h-3.5 w-3.5" aria-hidden="true" />
								新增报表与消息通知
							</span>
						</Button>
						<Button
							type={activeView === "requirements" ? "primary" : "default"}
							onClick={() => setActiveView((prev) => (prev === "requirements" ? "todos" : "requirements"))}
						>
							<span className="inline-flex items-center gap-1">
								<MessageSquarePlus className="h-3.5 w-3.5" aria-hidden="true" />
								{activeView === "requirements" ? "返回待办清单" : "用户需求反馈"}
							</span>
						</Button>
						<Button
							onClick={() => {
								void loadTodos();
								if (canAccessMdmApprovals) void mdmApprovals.refetch();
								void loadExternalLinks();
								if (activeView === "notifications") void loadNotifications();
							}}
						>
							<span className="inline-flex items-center gap-1">
								<RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
								刷新待办
							</span>
						</Button>
					</Space>
				}
			>
				<PlatformSummaryCards items={stats} />
			</Card>

			<Card
				size="small"
				title={
					<span className="inline-flex items-center gap-1.5">
						<Link2 className="h-4 w-4" aria-hidden="true" />
						关联业务系统单点登录入口
					</span>
				}
				extra={
					<Space size={8}>
						<Tag>{visibleExternalLinks.length} 个已配置</Tag>
						<Button size="small" loading={linksLoading} onClick={() => void loadExternalLinks()}>
							刷新入口
						</Button>
					</Space>
				}
				data-testid="workbench-sso-links-card"
			>
				{visibleExternalLinks.length > 0 ? (
					<div className="flex flex-wrap gap-2">
						{visibleExternalLinks.map((link) => (
							<Button
								key={link.entryKey}
								onClick={() => handleOpenExternalSystem(link)}
								title={link.description || link.url || undefined}
							>
								<span className="inline-flex items-center gap-1.5">
									<span>{link.name || link.entryKey}</span>
									<ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
								</span>
							</Button>
						))}
					</div>
				) : (
					<Typography.Text type="secondary">
						暂未配置关联业务系统单点登录（SSO）入口。如需对接 OA、ERP、PLM 等外部系统，请联系管理员在“外部平台入口配置”中登记受信任的
						http/https 地址并完成统一认证联调。
					</Typography.Text>
				)}
			</Card>

			{activeView === "requirements" ? (
				<div className="-mx-4" data-testid="workflow-center-requirements-section">
					<RequirementFeedbackPanel />
				</div>
			) : activeView === "notifications" ? (
				<Card
					title="新增报表与消息通知"
					data-testid="workflow-center-notifications-section"
					extra={
						<Space>
							<Tag>{notifications.length} 条</Tag>
							{unreadNotificationCount > 0 ? <Tag color="error">{unreadNotificationCount} 条未读</Tag> : null}
							<Button
								disabled={unreadNotificationCount === 0}
								loading={markingAllRead}
								onClick={() => void handleMarkAllNotificationsRead()}
							>
								<span className="inline-flex items-center gap-1">
									<CheckCheck className="h-3.5 w-3.5" aria-hidden="true" />
									全部已读
								</span>
							</Button>
						</Space>
					}
				>
					<div className="mb-4 flex flex-wrap items-center gap-2">
						<Select
							value={notificationTypeFilter}
							onChange={(val) => setNotificationTypeFilter(val || "ALL")}
							options={NOTIFICATION_TYPE_OPTIONS}
							style={{ width: 200 }}
						/>
						<Button
							type={notificationTypeFilter === "NEW_REPORT" ? "primary" : "default"}
							onClick={() => setNotificationTypeFilter((prev) => (prev === "NEW_REPORT" ? "ALL" : "NEW_REPORT"))}
						>
							仅看新增报表通知
						</Button>
						<Button
							type={notificationUnreadOnly ? "primary" : "default"}
							onClick={() => setNotificationUnreadOnly((prev) => !prev)}
						>
							{notificationUnreadOnly ? "查看全部状态" : "仅看未读"}
						</Button>
						<Button loading={notificationsLoading} onClick={() => void loadNotifications()}>
							刷新通知
						</Button>
					</div>
					{notifications.length > 0 ? (
						<CompactTable<PortalNotificationItem>
							rowKey={(record) => `${record.sourceType}:${record.sourceId}`}
							columns={notificationColumns}
							dataSource={notifications}
							loading={notificationsLoading}
							scroll={{ x: 960 }}
						/>
					) : (
						<EmptyState
							title={notificationUnreadOnly ? "暂无未读通知" : "暂无系统通知"}
							description="当有新增报表或大屏发布、待审批事项、质量/运维告警或需求回复时，通知将展示在此页面。"
						/>
					)}
				</Card>
			) : (
				<Card title="待办清单" extra={<Tag>{filteredTodos.length} 条</Tag>}>
					<div className="mb-4 flex flex-wrap items-center gap-2">
						<Select value={typeFilter} onChange={setTypeFilter} options={TYPE_OPTIONS} style={{ width: 200 }} />
						{canAccess("/security/dataset-access-approval") ? (
							<Button onClick={() => push("/security/dataset-access-approval")}>审批入口</Button>
						) : null}
						{canAccess("/governance/rules/catalog") ? (
							<Button onClick={() => push("/governance/rules/catalog")}>质量规则</Button>
						) : null}
						{isExternalTodoAdmin ? (
							<Button
								type={registerPanelOpen ? "primary" : "default"}
								onClick={() => (registerPanelOpen ? setRegisterPanelOpen(false) : openRegisterExternalTodoPanel())}
								data-testid="register-external-todo-btn"
							>
								<span className="inline-flex items-center gap-1">
									<Plus className="h-3.5 w-3.5" aria-hidden="true" />
									{registerPanelOpen ? "收起外部待办登记" : "登记外部待办"}
								</span>
							</Button>
						) : null}
					</div>
					{registerPanelOpen ? (
						<Card
							size="small"
							title="登记外部待办联调样例"
							className="mb-4"
							extra={
								<Space>
									<Button onClick={() => setRegisterPanelOpen(false)}>取消</Button>
									<Button type="primary" loading={registerSaving} onClick={() => void handleRegisterExternalTodo()}>
										确认登记
									</Button>
								</Space>
							}
						>
							<div className="grid gap-3 md:grid-cols-3">
								<div>
									<div className="mb-1 text-xs text-muted-foreground">来源系统 *</div>
									<Input
										placeholder="例如 OA / ERP / PLM"
										value={draft.sourceSystem}
										onChange={(e) => setDraft((prev) => ({ ...prev, sourceSystem: e.target.value }))}
									/>
								</div>
								<div>
									<div className="mb-1 text-xs text-muted-foreground">外部任务编号 *</div>
									<Input
										placeholder="例如 OA-2026-001"
										value={draft.externalTaskId}
										onChange={(e) => setDraft((prev) => ({ ...prev, externalTaskId: e.target.value }))}
									/>
								</div>
								<div>
									<div className="mb-1 text-xs text-muted-foreground">待办标题 *</div>
									<Input
										placeholder="输入待办事项标题"
										value={draft.title}
										onChange={(e) => setDraft((prev) => ({ ...prev, title: e.target.value }))}
									/>
								</div>
								<div>
									<div className="mb-1 text-xs text-muted-foreground">办理人账号 *</div>
									<Input
										placeholder="例如 opadmin"
										value={draft.assigneeLogin}
										onChange={(e) => setDraft((prev) => ({ ...prev, assigneeLogin: e.target.value }))}
									/>
								</div>
								<div>
									<div className="mb-1 text-xs text-muted-foreground">办理部门编码（可选）</div>
									<Input
										placeholder="例如 D01"
										value={draft.assigneeDept}
										onChange={(e) => setDraft((prev) => ({ ...prev, assigneeDept: e.target.value }))}
									/>
								</div>
								<div>
									<div className="mb-1 text-xs text-muted-foreground">外部跳转链接（可选）</div>
									<Input
										placeholder="https://oa.example.local/tasks/001"
										value={draft.externalUrl}
										onChange={(e) => setDraft((prev) => ({ ...prev, externalUrl: e.target.value }))}
									/>
								</div>
							</div>
							{registerError ? <Typography.Text type="danger">{registerError}</Typography.Text> : null}
						</Card>
					) : null}
				{mdmTodosFailed && (
					<Alert
						className="mb-4"
						showIcon
						type="warning"
						message={mdmTodosForbidden ? "当前账号无权查看主数据审批待办" : "主数据审批待办加载失败"}
						action={
							!mdmTodosForbidden && (
								<Button size="small" onClick={() => void mdmApprovals.refetch()} loading={mdmApprovals.isFetching}>
									重试
								</Button>
							)
						}
					/>
				)}
				{filteredTodos.length ? (
						<CompactTable
							rowKey={(record, idx) =>
								`${record.type}-${record.id || record.taskId || record.requestId || record.externalTaskId || record.datasetId || record.title || idx}`
							}
							columns={columns}
							dataSource={filteredTodos}
							loading={loading}
							scroll={{ x: 1120 }}
						/>
				) : loading || (canAccessMdmApprovals && mdmApprovals.isFetching) ? (
					<Typography.Text type="secondary">正在加载待办…</Typography.Text>
				) : !mdmTodosFailed ? (
						<EmptyState title="暂无待办" description="当前没有待处理的事项。" />
				) : null}
				</Card>
			)}
		</div>
	);
}
