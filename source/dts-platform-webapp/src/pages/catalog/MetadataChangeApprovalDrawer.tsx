import { Alert, Button, Card, Descriptions, Input, Modal, Select, Space, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import apiClient from "@/api/apiClient";
import { CompactTable } from "@/components/table";
import { formatTime } from "./assets/assetPageShared";

const { Text } = Typography;

export type MetadataApprovalBatch = {
	id: string;
	batchNo: string;
	sourceType: string;
	sourceId?: string | null;
	datasetId?: string | null;
	assetName?: string | null;
	actionType: string;
	status: string;
	diffSummaryJson?: string | null;
	payloadJson?: string | null;
	submittedBy: string;
	submittedAt: string;
	approvedBy?: string | null;
	approvedAt?: string | null;
	approvalComment?: string | null;
};

export type DatasetPublishActionResult = {
	id?: string;
	enabled?: boolean;
	pendingApproval?: boolean;
	batchNo?: string;
	approvalId?: string;
	status?: string;
};

export const listMetadataApprovals = (params?: { status?: string; actionType?: string; limit?: number }) =>
	apiClient.get<MetadataApprovalBatch[]>({
		url: "/catalog/metadata-approvals",
		params,
	});

export const listPendingMetadataApprovals = (limit = 100, silent = false) =>
	apiClient.get<MetadataApprovalBatch[]>({
		url: "/catalog/metadata-approvals/pending",
		params: { limit },
		...(silent ? { _skipErrorToast: true } : {}),
	} as any);

export const stageMetadataApproval = (data: Record<string, unknown>) =>
	apiClient.post<MetadataApprovalBatch>({
		url: "/catalog/metadata-approvals",
		data,
	});

export const approveMetadataApproval = (id: string, comment?: string) =>
	apiClient.post<MetadataApprovalBatch>({
		url: `/catalog/metadata-approvals/${id}/approve`,
		data: { comment: comment || "" },
		_skipErrorToast: true,
	} as any);

export const rejectMetadataApproval = (id: string, comment?: string) =>
	apiClient.post<MetadataApprovalBatch>({
		url: `/catalog/metadata-approvals/${id}/reject`,
		data: { comment: comment || "" },
		_skipErrorToast: true,
	} as any);

export const publishCatalogDataset = (id: string) =>
	apiClient.post<DatasetPublishActionResult>({
		url: `/catalog/datasets/${id}/publish`,
	});

export const offlineCatalogDataset = (id: string) =>
	apiClient.post<DatasetPublishActionResult>({
		url: `/catalog/datasets/${id}/offline`,
	});

const ACTION_TYPE_LABELS: Record<string, { label: string; color: string }> = {
	PUBLISH: { label: "发布", color: "green" },
	OFFLINE: { label: "下线", color: "volcano" },
	UPDATE: { label: "变更", color: "blue" },
	CREATE: { label: "新增", color: "cyan" },
	SYNC: { label: "同步", color: "geekblue" },
};

const STATUS_LABELS: Record<string, { label: string; color: string }> = {
	PENDING: { label: "待审批", color: "gold" },
	APPROVED: { label: "已通过", color: "green" },
	REJECTED: { label: "已驳回", color: "red" },
};

const STATUS_OPTIONS = [
	{ label: "全部状态", value: "ALL" },
	{ label: "待审批", value: "PENDING" },
	{ label: "已通过", value: "APPROVED" },
	{ label: "已驳回", value: "REJECTED" },
];

const ACTION_OPTIONS = [
	{ label: "全部变更类型", value: "ALL" },
	{ label: "发布", value: "PUBLISH" },
	{ label: "下线", value: "OFFLINE" },
	{ label: "变更", value: "UPDATE" },
	{ label: "新增", value: "CREATE" },
	{ label: "同步", value: "SYNC" },
];

function formatJsonPreview(raw?: string | null): string {
	if (!raw) return "-";
	const trimmed = String(raw).trim();
	if (!trimmed) return "-";
	try {
		return JSON.stringify(JSON.parse(trimmed), null, 2);
	} catch {
		return trimmed;
	}
}

function summarizeDiff(raw?: string | null): string {
	if (!raw) return "-";
	const trimmed = String(raw).trim();
	if (!trimmed) return "-";
	try {
		const parsed = JSON.parse(trimmed);
		if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
			const entries = Object.entries(parsed as Record<string, unknown>);
			if (entries.length === 0) return "-";
			return entries
				.slice(0, 3)
				.map(([k, v]) => `${k}: ${typeof v === "object" ? JSON.stringify(v) : String(v)}`)
				.join("；");
		}
		return trimmed.length > 80 ? `${trimmed.slice(0, 80)}...` : trimmed;
	} catch {
		return trimmed.length > 80 ? `${trimmed.slice(0, 80)}...` : trimmed;
	}
}

export function MetadataChangeApprovalDrawer({
	open,
	onClose,
	onChanged,
}: {
	open: boolean;
	onClose: () => void;
	onChanged?: () => void;
}) {
	const [statusFilter, setStatusFilter] = useState<string>("PENDING");
	const [actionFilter, setActionFilter] = useState<string>("ALL");
	const [records, setRecords] = useState<MetadataApprovalBatch[]>([]);
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState<string | null>(null);
	const [decisionTarget, setDecisionTarget] = useState<{
		batch: MetadataApprovalBatch;
		mode: "APPROVE" | "REJECT";
	} | null>(null);
	const [decisionComment, setDecisionComment] = useState("");
	const [submitting, setSubmitting] = useState(false);
	const [previewTarget, setPreviewTarget] = useState<MetadataApprovalBatch | null>(null);

	const loadRecords = useCallback(async () => {
		setLoading(true);
		setLoadError(null);
		try {
			const list = await listMetadataApprovals({
				status: statusFilter === "ALL" ? undefined : statusFilter,
				actionType: actionFilter === "ALL" ? undefined : actionFilter,
				limit: 100,
			});
			setRecords(Array.isArray(list) ? list : []);
		} catch (error: any) {
			setRecords([]);
			setLoadError(error?.message || "待审批变更列表加载失败");
		} finally {
			setLoading(false);
		}
	}, [statusFilter, actionFilter]);

	useEffect(() => {
		if (!open) return;
		void loadRecords();
	}, [open, loadRecords]);

	const openDecision = (batch: MetadataApprovalBatch, mode: "APPROVE" | "REJECT") => {
		setDecisionTarget({ batch, mode });
		setDecisionComment("");
	};

	const submitDecision = async () => {
		if (!decisionTarget) return;
		const { batch, mode } = decisionTarget;
		setSubmitting(true);
		try {
			if (mode === "APPROVE") {
				await approveMetadataApproval(batch.id, decisionComment.trim() || undefined);
				toast.success(`已审批通过变更批次 ${batch.batchNo}`);
			} else {
				await rejectMetadataApproval(batch.id, decisionComment.trim() || undefined);
				toast.success(`已驳回变更批次 ${batch.batchNo}`);
			}
			setDecisionTarget(null);
			setDecisionComment("");
			await loadRecords();
			onChanged?.();
		} catch (error: any) {
			const msg =
				error?.response?.data?.message ||
				error?.response?.data?.detail ||
				error?.message ||
				(mode === "APPROVE" ? "审批通过失败" : "驳回失败");
			toast.error(String(msg));
		} finally {
			setSubmitting(false);
		}
	};

	const columns: ColumnsType<MetadataApprovalBatch> = [
		{
			title: "批次号",
			dataIndex: "batchNo",
			width: 190,
			render: (value: string) => <Text code>{value || "-"}</Text>,
		},
		{
			title: "资产名称",
			dataIndex: "assetName",
			width: 180,
			ellipsis: true,
			render: (value?: string | null) => value || "-",
		},
		{
			title: "变更类型",
			dataIndex: "actionType",
			width: 90,
			render: (value?: string) => {
				const key = String(value || "").toUpperCase();
				const meta = ACTION_TYPE_LABELS[key] || { label: value || "-", color: "default" };
				return <Tag color={meta.color}>{meta.label}</Tag>;
			},
		},
		{
			title: "来源",
			dataIndex: "sourceType",
			width: 100,
			render: (value?: string) => <Tag>{value || "-"}</Tag>,
		},
		{
			title: "状态",
			dataIndex: "status",
			width: 90,
			render: (value?: string) => {
				const key = String(value || "").toUpperCase();
				const meta = STATUS_LABELS[key] || { label: value || "-", color: "default" };
				return <Tag color={meta.color}>{meta.label}</Tag>;
			},
		},
		{
			title: "提交人",
			dataIndex: "submittedBy",
			width: 110,
			render: (value?: string) => value || "-",
		},
		{
			title: "提交时间",
			dataIndex: "submittedAt",
			width: 165,
			render: (value?: string) => formatTime(value),
		},
		{
			title: "变更摘要",
			dataIndex: "diffSummaryJson",
			width: 220,
			ellipsis: true,
			render: (_: unknown, row) => (
				<Space size={4}>
					<span className="max-w-[150px] truncate text-xs text-slate-600" title={summarizeDiff(row.diffSummaryJson)}>
						{summarizeDiff(row.diffSummaryJson)}
					</span>
					<Button type="link" size="small" className="px-0" onClick={() => setPreviewTarget(row)}>
						详情
					</Button>
				</Space>
			),
		},
		{
			title: "操作",
			key: "actions",
			width: 170,
			fixed: "right",
			render: (_: unknown, row) => {
				const isPending = String(row.status || "").toUpperCase() === "PENDING";
				if (!isPending) {
					return (
						<span className="text-xs text-slate-500">
							{row.approvedBy ? `${row.approvedBy} 处理` : "已处理"}
						</span>
					);
				}
				return (
					<Space size={6}>
						<Button size="small" type="primary" onClick={() => openDecision(row, "APPROVE")}>
							通过
						</Button>
						<Button size="small" danger onClick={() => openDecision(row, "REJECT")}>
							驳回
						</Button>
					</Space>
				);
			},
		},
	];

	if (!open) return null;

	return (
		<>
			<Card
				title="元数据变更审批"
				data-testid="metadata-change-approval-panel"
				extra={
					<Space wrap>
						<Select
							size="small"
							value={statusFilter}
							onChange={setStatusFilter}
							options={STATUS_OPTIONS}
							style={{ width: 120 }}
						/>
						<Select
							size="small"
							value={actionFilter}
							onChange={setActionFilter}
							options={ACTION_OPTIONS}
							style={{ width: 130 }}
						/>
						<Button size="small" loading={loading} onClick={() => void loadRecords()}>
							刷新
						</Button>
						<Button size="small" onClick={onClose}>
							返回
						</Button>
					</Space>
				}
			>
				<Space direction="vertical" size={12} className="w-full">
					<Alert
						type="info"
						showIcon
						message="未配置审核节点时，元数据变更提交后自动通过。已配置节点时，由具备审核角色的其他人员复核。"
					/>
					{loadError ? <Alert type="error" showIcon message={loadError} /> : null}
					<CompactTable<MetadataApprovalBatch>
						rowKey="id"
						columns={columns}
						dataSource={records}
						loading={loading}
						scroll={{ x: 1120 }}
						pagination={{ pageSize: 10 }}
					/>
				</Space>
			</Card>

			<Modal
				open={Boolean(decisionTarget)}
				title={
					decisionTarget?.mode === "APPROVE"
						? `确认审批通过：${decisionTarget.batch.batchNo}`
						: `确认驳回变更：${decisionTarget?.batch.batchNo || ""}`
				}
				okText={decisionTarget?.mode === "APPROVE" ? "确认通过" : "确认驳回"}
				okButtonProps={{ danger: decisionTarget?.mode === "REJECT", loading: submitting }}
				cancelText="取消"
				onOk={() => void submitDecision()}
				onCancel={() => {
					if (!submitting) setDecisionTarget(null);
				}}
				destroyOnClose
			>
				{decisionTarget ? (
					<Space direction="vertical" size={12} className="w-full">
						<Descriptions size="small" column={1} bordered>
							<Descriptions.Item label="批次号">{decisionTarget.batch.batchNo}</Descriptions.Item>
							<Descriptions.Item label="资产名称">{decisionTarget.batch.assetName || "-"}</Descriptions.Item>
							<Descriptions.Item label="变更类型">{decisionTarget.batch.actionType}</Descriptions.Item>
							<Descriptions.Item label="提交人">{decisionTarget.batch.submittedBy}</Descriptions.Item>
							<Descriptions.Item label="变更摘要">
								{summarizeDiff(decisionTarget.batch.diffSummaryJson)}
							</Descriptions.Item>
						</Descriptions>
						<div>
							<div className="mb-1 text-xs text-slate-600">审批意见（可选）</div>
							<Input.TextArea
								rows={3}
								value={decisionComment}
								onChange={(event) => setDecisionComment(event.target.value)}
								placeholder={
									decisionTarget.mode === "APPROVE" ? "输入审批通过说明" : "输入驳回原因，便于提交人修正"
								}
							/>
						</div>
					</Space>
				) : null}
			</Modal>

			<Modal
				open={Boolean(previewTarget)}
				title={previewTarget ? `变更详情：${previewTarget.batchNo}` : "变更详情"}
				footer={
					<Button onClick={() => setPreviewTarget(null)}>关闭</Button>
				}
				onCancel={() => setPreviewTarget(null)}
				width={680}
			>
				{previewTarget ? (
					<Space direction="vertical" size={12} className="w-full">
						<Descriptions size="small" column={2} bordered>
							<Descriptions.Item label="批次号">{previewTarget.batchNo}</Descriptions.Item>
							<Descriptions.Item label="资产名称">{previewTarget.assetName || "-"}</Descriptions.Item>
							<Descriptions.Item label="变更类型">{previewTarget.actionType}</Descriptions.Item>
							<Descriptions.Item label="来源">{previewTarget.sourceType}</Descriptions.Item>
							<Descriptions.Item label="状态">{previewTarget.status}</Descriptions.Item>
							<Descriptions.Item label="提交人">{previewTarget.submittedBy}</Descriptions.Item>
							<Descriptions.Item label="提交时间">{formatTime(previewTarget.submittedAt)}</Descriptions.Item>
							<Descriptions.Item label="审批人">{previewTarget.approvedBy || "-"}</Descriptions.Item>
							<Descriptions.Item label="审批时间">{formatTime(previewTarget.approvedAt || undefined)}</Descriptions.Item>
							<Descriptions.Item label="审批意见">{previewTarget.approvalComment || "-"}</Descriptions.Item>
						</Descriptions>
						<div>
							<div className="mb-1 text-xs font-medium text-slate-600">变更差异摘要 (diffSummary)</div>
							<pre className="max-h-48 overflow-auto rounded border border-slate-200 bg-slate-50 p-2 text-xs">
								{formatJsonPreview(previewTarget.diffSummaryJson)}
							</pre>
						</div>
						{previewTarget.payloadJson ? (
							<div>
								<div className="mb-1 text-xs font-medium text-slate-600">变更载荷 (payload)</div>
								<pre className="max-h-48 overflow-auto rounded border border-slate-200 bg-slate-50 p-2 text-xs">
									{formatJsonPreview(previewTarget.payloadJson)}
								</pre>
							</div>
						) : null}
					</Space>
				) : null}
			</Modal>
		</>
	);
}
