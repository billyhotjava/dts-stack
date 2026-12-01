import { Button, Card, Select, Space, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { CheckCircle2, ExternalLink, RefreshCw, Shield, Workflow } from "lucide-react";
import { useEffect, useMemo, useState } from "react";
import workbenchService, { type WorkbenchTodoItem } from "@/api/services/workbenchService";
import { PlatformSummaryCards } from "@/components/console-page";
import { EmptyState } from "@/components/empty-state";
import { actionColumn, CompactTable } from "@/components/table";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { useRouter } from "@/routes/hooks";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { formatTime } from "@/utils/textUtils";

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

const TYPE_OPTIONS = [
	{ label: "全部", value: "ALL" },
	{ label: "权限审批", value: "ACCESS_APPROVAL" },
	{ label: "标准附件审批", value: "STANDARD_ATTACHMENT_APPROVAL" },
	{ label: "元数据审批", value: "METADATA_APPROVAL" },
	{ label: "生命周期审批", value: "LIFECYCLE_APPROVAL" },
	{ label: "质量工单", value: "QUALITY" },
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
	QUALITY: "blue",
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
]);

const EXTRA_STATUS_LABELS: Record<string, string> = {
	SUBMITTED: "已提交",
	PENDING_UPLOAD: "待审核上传",
	PENDING_DELETE: "待审核删除",
	PENDING_PUBLISH: "待审批发布",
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

function isSafeExternalUrl(url?: string | null): url is string {
	if (!url) return false;
	const trimmed = url.trim();
	if (!trimmed) return false;
	if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return true;
	if (trimmed.startsWith("/") && !trimmed.startsWith("//")) return true;
	return false;
}

function internalActionLabel(type: string): string {
	if (APPROVAL_TYPES.has(type)) return "前往审批";
	if (type === "FILL_TASK") return "前往填报";
	if (type === "REQUIREMENT_FEEDBACK") return "查看需求";
	return "前往处理";
}

export default function Page() {
	const { push } = useRouter();
	const canAccess = useMenuRouteAccess();
	const [todos, setTodos] = useState<UnifiedTodoItem[]>([]);
	const [loading, setLoading] = useState(false);
	const [typeFilter, setTypeFilter] = useState<string>("ALL");

	const loadTodos = async () => {
		setLoading(true);
		try {
			const list = await workbenchService.todos();
			setTodos(Array.isArray(list) ? (list as UnifiedTodoItem[]) : []);
		} catch {
			setTodos([]);
		} finally {
			setLoading(false);
		}
	};

	useEffect(() => {
		void loadTodos();
	}, []);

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
						hidden: record.type !== "QUALITY" || !canAccess("/governance/rules/catalog"),
						onClick: () => push("/governance/rules/catalog"),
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
						hidden: isLegacyType || record.type === "EXTERNAL_TODO" || !safeRoute,
						onClick: () => {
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
				];
			},
			{ width: 160, fixed: false },
		),
	];

	return (
		<div className="space-y-6">
			<Card
				title="待办中心"
				extra={
					<Space>
						<Button disabled={!canAccess("/workbench")} onClick={() => push("/workbench")}>
							返回工作台
						</Button>
						<Button type="primary" onClick={() => void loadTodos()}>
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

			<Card title="待办清单" extra={<Tag>{filteredTodos.length} 条</Tag>}>
				<div className="mb-4 flex flex-wrap items-center gap-2">
					<Select value={typeFilter} onChange={setTypeFilter} options={TYPE_OPTIONS} style={{ width: 200 }} />
					{canAccess("/security/dataset-access-approval") ? (
						<Button onClick={() => push("/security/dataset-access-approval")}>审批入口</Button>
					) : null}
					{canAccess("/governance/rules/catalog") ? (
						<Button onClick={() => push("/governance/rules/catalog")}>质量规则</Button>
					) : null}
				</div>
				{filteredTodos.length ? (
					<CompactTable
						rowKey={(record, idx) =>
							`${record.type}-${record.id || record.taskId || record.requestId || record.externalTaskId || record.datasetId || record.title || idx}`
						}
						columns={columns}
						dataSource={filteredTodos}
						loading={loading}
						scroll={{ x: 1040 }}
					/>
				) : (
					<EmptyState title="暂无待办" description="当前没有待处理的事项。" />
				)}
			</Card>
		</div>
	);
}
