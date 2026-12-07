import { useQuery } from "@tanstack/react-query";
import { Button, Card, Tabs, Tag } from "antd";
import { useNavigate, useSearchParams } from "react-router";
import {
	type ApprovalListScope,
	type ApprovalStatus,
	type ApprovalTicket,
	listMasterDataApprovals,
} from "@/api/services/masterDataBusinessService";
import { PageHeader } from "@/components/page-header";
import { type CompactColumns, CompactTable } from "@/components/table";
import { BusinessActionError } from "./BusinessActionError";
import { objectDetailPath, recordsPath } from "./masterDataRoutes";
import { useMasterDataQueryKey } from "./masterDataScope";
import { versionTime } from "./ObjectDefinitionVersionDetails";

const statuses: Record<ApprovalStatus, { label: string; color?: string }> = {
	PENDING: { label: "待审批", color: "blue" },
	APPROVED: { label: "已通过", color: "green" },
	REJECTED: { label: "已驳回", color: "red" },
};

const target = (ticket: ApprovalTicket) =>
	ticket.subjectType === "DEFINITION"
		? objectDetailPath(ticket.domainId, ticket.objectCode, ticket.version)
		: recordsPath({
				domain: ticket.domainId,
				object: ticket.objectCode,
				record: ticket.recordId ?? undefined,
				version: ticket.version,
			});

function ApprovalList({ scope }: { scope: ApprovalListScope }) {
	const queryKey = useMasterDataQueryKey();
	const navigate = useNavigate();
	const approvals = useQuery({
		queryKey: [...queryKey, "approvals", scope],
		queryFn: ({ signal }) => listMasterDataApprovals(scope, signal),
		gcTime: 0,
		retry: false,
	});
	const review = scope === "review";
	const columns: CompactColumns<ApprovalTicket> = [
		{
			title: "审批事项",
			key: "subject",
			width: 260,
			render: (_, ticket) => (
				<div className="flex flex-wrap items-center gap-2">
					<Tag>{ticket.subjectType === "DEFINITION" ? "对象定义" : "业务记录"}</Tag>
					<span>
						{ticket.subjectType === "DEFINITION"
							? ticket.objectName
							: `${ticket.objectName} · ${ticket.businessKey ?? "—"}`}
					</span>
				</div>
			),
		},
		{ title: "数据域", dataIndex: "domainName", width: 140 },
		{ title: "版本", dataIndex: "version", width: 80, render: (version: number) => `V${version}` },
		...(review ? [{ title: "提交人", dataIndex: "submitterId", width: 140 }] : []),
		{ title: "提交时间", dataIndex: "createdAt", width: 150, render: versionTime },
		{
			title: "审批方式",
			dataIndex: "provider",
			width: 130,
			render: (provider: ApprovalTicket["provider"]) => (provider === "EXTERNAL" ? "外部审批系统" : "平台审批"),
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 90,
			render: (status: ApprovalStatus) => <Tag color={statuses[status].color}>{statuses[status].label}</Tag>,
		},
		...(review
			? []
			: [
					{ title: "审批人", dataIndex: "decidedBy", width: 130, render: (value: string | null) => value ?? "—" },
					{
						title: "审批意见",
						dataIndex: "decisionComment",
						width: 200,
						render: (value: string | null) => value ?? "—",
					},
				]),
		{
			title: "操作",
			key: "open",
			width: 100,
			render: (_, ticket) => {
				const actionable = review && ticket.provider === "BUILTIN";
				return (
					<Button
						type="link"
						size="small"
						aria-label={`${actionable ? "处理" : "查看"}${ticket.objectName} V${ticket.version}`}
						onClick={() => navigate(target(ticket))}
					>
						{actionable ? "处理" : "查看"}
					</Button>
				);
			},
		},
	];
	if (approvals.isError) {
		return (
			<BusinessActionError error={approvals.error} operation="审批任务加载" onRetry={() => void approvals.refetch()} />
		);
	}
	return (
		<CompactTable
			rowKey="id"
			columns={columns}
			dataSource={approvals.data ?? []}
			autoSort={false}
			loading={approvals.isFetching}
			pagination={(approvals.data?.length ?? 0) > 20 ? { defaultPageSize: 20 } : false}
			scroll={{ x: review ? 1100 : 1290 }}
			locale={{ emptyText: approvals.isPending ? null : review ? "暂无待你审批的事项" : "暂无你提交的审批" }}
		/>
	);
}

export default function MasterDataApprovalsPage() {
	const [searchParams, setSearchParams] = useSearchParams();
	const tab: ApprovalListScope = searchParams.get("tab") === "mine" ? "mine" : "review";
	return (
		<div className="space-y-4 p-4">
			<PageHeader title="审批任务" />
			<Card className="min-w-0">
				<Tabs
					activeKey={tab}
					onChange={(key) => setSearchParams(key === "mine" ? { tab: key } : {})}
					items={[
						{ key: "review", label: "待我审批", children: tab === "review" && <ApprovalList scope="review" /> },
						{ key: "mine", label: "我提交的", children: tab === "mine" && <ApprovalList scope="mine" /> },
					]}
				/>
			</Card>
		</div>
	);
}
