import {
	CheckCircleOutlined,
	DeleteOutlined,
	FolderOpenOutlined,
	ShareAltOutlined,
} from "@ant-design/icons";
import { Alert, Badge, Button, Card, Collapse, Input, Modal, Select, Space, Spin, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import apiClient from "@/api/apiClient";
import type { LifecycleMetrics } from "@/api/platformApi";
import { CompactTable } from "@/components/table";
import { formatTime, MetricTile } from "./assetPageShared";

type PendingLifecycleRequest = {
	id: string;
	datasetId?: string | null;
	datasetName?: string | null;
	ownerDept?: string | null;
	requestType: string;
	status: string;
	previousLifecycleStatus?: string | null;
	requestedLifecycleStatus?: string | null;
	notes?: string | null;
	createdBy?: string | null;
	createdAt?: string | null;
	sourceKind?: "LEGACY_REQUEST" | "CONTROL_ACTION" | "INGESTION_STORAGE" | string | null;
	taskId?: number | null;
	targetTable?: string | null;
	effectiveLevel?: string | null;
};

type BucketSummary = {
	assetCount: number;
	knownBytes: number | null;
	knownRows: number | null;
	unknownVolumeCount: number;
};

const DAYS_OPTIONS = [
	{ label: "近 7 天", value: 7 },
	{ label: "近 30 天", value: 30 },
	{ label: "近 90 天", value: 90 },
];

const REQUEST_TYPE_LABELS: Record<string, string> = {
	CREATE: "创建审批",
	STORE: "存储审批",
	INGESTION_STORAGE: "入湖存储审批",
	ARCHIVE: "归档申请",
	TRASH: "回收站销毁",
	DESTROY: "销毁申请",
	PERMANENT_DESTROY: "永久销毁",
	RESTORE: "恢复申请",
	SHARE: "共享申请",
	DEPRECATE: "废弃申请",
	OFFLINE: "下线申请",
};

const SOURCE_KIND_LABELS: Record<string, { label: string; color: string }> = {
	INGESTION_STORAGE: { label: "生产入湖", color: "purple" },
	CONTROL_ACTION: { label: "治理工作台", color: "geekblue" },
	LEGACY_REQUEST: { label: "生命周期单", color: "default" },
};

const LIFECYCLE_STATUS_LABELS: Record<string, string> = {
	ACTIVE: "在用",
	IN_USE: "在用",
	CREATED: "已创建",
	STORED: "已存储",
	UNAPPROVED: "待入湖审批",
	STORAGE_APPROVED: "已批准入湖",
	ARCHIVED: "已归档",
	ARCHIVE_PENDING: "待归档",
	SHARED: "已共享",
	DESTROYED: "已销毁",
	DESTROY_PENDING: "待销毁",
	TRASHED: "回收站",
	DEPRECATED: "已废弃",
};

function formatDataVolume(volume?: number | null): string {
	if (volume == null || !Number.isFinite(volume)) return "未知";
	return Number(volume).toLocaleString();
}

function lifecycleStatusLabel(raw?: string | null): string {
	if (!raw) return "-";
	const upper = String(raw).trim().toUpperCase();
	return LIFECYCLE_STATUS_LABELS[upper] || raw;
}

export function AssetLifecycleMetricsSection() {
	const [days, setDays] = useState<number>(30);
	const [metrics, setMetrics] = useState<LifecycleMetrics | null>(null);
	const [metricsLoading, setMetricsLoading] = useState(false);
	const [pendingRequests, setPendingRequests] = useState<PendingLifecycleRequest[]>([]);
	const [requestsLoading, setRequestsLoading] = useState(false);
	const [forbidden, setForbidden] = useState(false);
	const [decisionModal, setDecisionModal] = useState<{
		request: PendingLifecycleRequest;
		approved: boolean;
	} | null>(null);
	const [decisionNotes, setDecisionNotes] = useState("");
	const [deciding, setDeciding] = useState(false);
	const [collapseKeys, setCollapseKeys] = useState<string[]>([]);
	const hasAutoExpanded = useRef(false);

	const loadMetrics = useCallback(async (targetDays: number) => {
		setMetricsLoading(true);
		try {
			const data = await apiClient.get<LifecycleMetrics>({
				url: "/catalog/governance-workbench/lifecycle-metrics",
				params: { days: targetDays },
				_skipErrorToast: true,
			} as any);
			setMetrics(data || null);
			setForbidden(false);
		} catch (error: any) {
			if (error?.response?.status === 403) {
				setForbidden(true);
			}
			setMetrics(null);
		} finally {
			setMetricsLoading(false);
		}
	}, []);

	const loadPendingRequests = useCallback(async () => {
		setRequestsLoading(true);
		try {
			const list = await apiClient.get<PendingLifecycleRequest[]>({
				url: "/catalog/governance-workbench/lifecycle-requests/pending",
				params: { limit: 20 },
				_skipErrorToast: true,
			} as any);
			const next = Array.isArray(list) ? list : [];
			setPendingRequests(next);
			if (next.length > 0 && !hasAutoExpanded.current) {
				hasAutoExpanded.current = true;
				setCollapseKeys(["pending-lifecycle"]);
			}
		} catch (error: any) {
			if (error?.response?.status === 403) {
				setForbidden(true);
			}
			setPendingRequests([]);
		} finally {
			setRequestsLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadMetrics(days);
	}, [days, loadMetrics]);

	useEffect(() => {
		void loadPendingRequests();
	}, [loadPendingRequests]);

	const bucketSummaries = useMemo(() => {
		const map: Record<"ACTIVE" | "ARCHIVED" | "SHARED" | "DESTROYED", BucketSummary> = {
			ACTIVE: { assetCount: 0, knownBytes: null, knownRows: null, unknownVolumeCount: 0 },
			ARCHIVED: { assetCount: 0, knownBytes: null, knownRows: null, unknownVolumeCount: 0 },
			SHARED: { assetCount: 0, knownBytes: null, knownRows: null, unknownVolumeCount: 0 },
			DESTROYED: { assetCount: 0, knownBytes: null, knownRows: null, unknownVolumeCount: 0 },
		};
		const rows = Array.isArray(metrics?.current) ? metrics.current : [];
		for (const row of rows) {
			const rawBucket = String(row.lifecycleBucket || "").toUpperCase();
			let key: keyof typeof map | null = null;
			if (rawBucket === "IN_USE" || rawBucket === "ACTIVE") key = "ACTIVE";
			else if (rawBucket === "ARCHIVED") key = "ARCHIVED";
			else if (rawBucket === "SHARED") key = "SHARED";
			else if (rawBucket === "DESTROYED") key = "DESTROYED";
			if (!key) continue;
			map[key].assetCount += Number(row.assetCount || 0);
			if (row.knownBytes != null) map[key].knownBytes = (map[key].knownBytes ?? 0) + row.knownBytes;
			if (row.knownRows != null) map[key].knownRows = (map[key].knownRows ?? 0) + row.knownRows;
			map[key].unknownVolumeCount += Number(row.unknownVolumeCount || 0);
		}
		return map;
	}, [metrics]);

	const openDecision = (request: PendingLifecycleRequest, approved: boolean) => {
		setDecisionModal({ request, approved });
		setDecisionNotes("");
	};

	const submitDecision = async () => {
		if (!decisionModal) return;
		setDeciding(true);
		try {
			const sourceKind = String(decisionModal.request.sourceKind || "LEGACY_REQUEST").toUpperCase();
			const notes = decisionNotes.trim() || undefined;
			if (sourceKind === "INGESTION_STORAGE") {
				await apiClient.post({
					url: `/ingestion/storage-approvals/${decisionModal.request.id}/decide`,
					data: {
						approved: decisionModal.approved,
						notes,
					},
					_skipErrorToast: true,
				} as any);
			} else if (sourceKind === "CONTROL_ACTION") {
				await apiClient.post({
					url: `/catalog/lifecycle/governance/actions/${decisionModal.request.id}/${
						decisionModal.approved ? "approve" : "reject"
					}`,
					data: { notes },
					_skipErrorToast: true,
				} as any);
			} else {
				await apiClient.post({
					url: `/catalog/lifecycle/requests/${decisionModal.request.id}/decide`,
					data: {
						approved: decisionModal.approved,
						notes,
					},
					_skipErrorToast: true,
				} as any);
			}
			toast.success(decisionModal.approved ? "已批准该生命周期申请" : "已驳回该生命周期申请");
			setDecisionModal(null);
			setDecisionNotes("");
			await Promise.all([loadPendingRequests(), loadMetrics(days)]);
		} catch (error: any) {
			const msg =
				error?.response?.data?.message ||
				error?.response?.data?.detail ||
				error?.message ||
				"审批处理失败";
			toast.error(String(msg));
		} finally {
			setDeciding(false);
		}
	};

	if (forbidden) {
		return null;
	}

	const formatVolumeFootnote = (summary: BucketSummary) => {
		if (!summary.assetCount) return "暂无资产";
		const totals = `字节数 ${formatDataVolume(summary.knownBytes)} · 行数 ${formatDataVolume(summary.knownRows)}`;
		return summary.unknownVolumeCount > 0 ? `${totals}（${summary.unknownVolumeCount} 项数据量未知）` : totals;
	};

	const requestColumns: ColumnsType<PendingLifecycleRequest> = [
		{
			title: "资产 / 目标表",
			dataIndex: "datasetName",
			width: 210,
			ellipsis: true,
			render: (value?: string | null, row?: PendingLifecycleRequest) => (
				<Space size={4} wrap>
					<span>{value || row?.targetTable || row?.datasetId || "-"}</span>
					{row?.sourceKind && SOURCE_KIND_LABELS[String(row.sourceKind).toUpperCase()] ? (
						<Tag color={SOURCE_KIND_LABELS[String(row.sourceKind).toUpperCase()].color}>
							{SOURCE_KIND_LABELS[String(row.sourceKind).toUpperCase()].label}
						</Tag>
					) : null}
				</Space>
			),
		},
		{
			title: "申请类型",
			dataIndex: "requestType",
			width: 130,
			render: (value?: string, row?: PendingLifecycleRequest) => {
				const key = String(value || "").toUpperCase();
				return (
					<Space size={4} wrap>
						<Tag color="blue">{REQUEST_TYPE_LABELS[key] || value || "-"}</Tag>
						{String(row?.status || "").toUpperCase() === "SECOND_APPROVAL_PENDING" ? (
							<Tag color="orange">待二次审批</Tag>
						) : null}
					</Space>
				);
			},
		},
		{
			title: "状态流转",
			key: "transition",
			width: 170,
			render: (_: unknown, row) => (
				<Space size={4}>
					<Tag>{lifecycleStatusLabel(row.previousLifecycleStatus)}</Tag>
					<span>→</span>
					<Tag color="gold">{lifecycleStatusLabel(row.requestedLifecycleStatus)}</Tag>
				</Space>
			),
		},
		{
			title: "归属部门",
			dataIndex: "ownerDept",
			width: 120,
			render: (value?: string | null) => value || "-",
		},
		{
			title: "申请人",
			dataIndex: "createdBy",
			width: 110,
			render: (value?: string | null) => value || "-",
		},
		{
			title: "申请时间",
			dataIndex: "createdAt",
			width: 160,
			render: (value?: string | null) => formatTime(value || undefined),
		},
		{
			title: "说明",
			dataIndex: "notes",
			ellipsis: true,
			render: (value?: string | null) => value || "-",
		},
		{
			title: "操作",
			key: "actions",
			width: 140,
			fixed: "right",
			render: (_: unknown, row) => (
				<Space size={6}>
					<Button size="small" type="primary" onClick={() => openDecision(row, true)}>
						批准
					</Button>
					<Button size="small" danger onClick={() => openDecision(row, false)}>
						驳回
					</Button>
				</Space>
			),
		},
	];

	return (
		<div className="space-y-4">
			<Card
				size="small"
				title="全生命周期资产统计"
				extra={
					<Space size={8}>
						<Select
							size="small"
							value={days}
							onChange={setDays}
							options={DAYS_OPTIONS}
							style={{ width: 100 }}
						/>
						<Button
							size="small"
							loading={metricsLoading}
							onClick={() => void Promise.all([loadMetrics(days), loadPendingRequests()])}
						>
							刷新
						</Button>
					</Space>
				}
			>
				<Spin spinning={metricsLoading}>
					<div className="grid grid-cols-2 gap-3 md:grid-cols-4">
						<MetricTile
							testId="lifecycle-kpi-active"
							icon={<CheckCircleOutlined />}
							label="在用 (ACTIVE)"
							value={bucketSummaries.ACTIVE.assetCount}
							footnote={formatVolumeFootnote(bucketSummaries.ACTIVE)}
							tone="text-emerald-600"
						/>
						<MetricTile
							testId="lifecycle-kpi-archived"
							icon={<FolderOpenOutlined />}
							label="已归档 (ARCHIVED)"
							value={bucketSummaries.ARCHIVED.assetCount}
							footnote={formatVolumeFootnote(bucketSummaries.ARCHIVED)}
							tone="text-amber-600"
						/>
						<MetricTile
							testId="lifecycle-kpi-shared"
							icon={<ShareAltOutlined />}
							label="已共享 (SHARED)"
							value={bucketSummaries.SHARED.assetCount}
							footnote={formatVolumeFootnote(bucketSummaries.SHARED)}
							tone="text-blue-600"
						/>
						<MetricTile
							testId="lifecycle-kpi-destroyed"
							icon={<DeleteOutlined />}
							label="已销毁 (DESTROYED)"
							value={bucketSummaries.DESTROYED.assetCount}
							footnote={formatVolumeFootnote(bucketSummaries.DESTROYED)}
							tone="text-slate-600"
						/>
					</div>
				</Spin>
			</Card>

			<Collapse
				activeKey={collapseKeys}
				onChange={(keys) => setCollapseKeys(Array.isArray(keys) ? keys.map(String) : [String(keys)])}
				items={[
					{
						key: "pending-lifecycle",
						label: (
							<Space size={8}>
								<span className="font-medium">待审批生命周期申请</span>
								<Badge count={pendingRequests.length} showZero size="small" />
							</Space>
						),
						children: pendingRequests.length > 0 ? (
							<CompactTable<PendingLifecycleRequest>
								rowKey="id"
								size="small"
								columns={requestColumns}
								dataSource={pendingRequests}
								loading={requestsLoading}
								scroll={{ x: 1000 }}
								pagination={{ pageSize: 5 }}
							/>
						) : (
							<Alert type="info" showIcon message="当前暂无待审批的生命周期流转申请。" />
						),
					},
				]}
			/>

			<Modal
				open={Boolean(decisionModal)}
				title={
					decisionModal?.approved
						? `批准生命周期申请：${decisionModal.request.datasetName || decisionModal.request.datasetId}`
						: `驳回生命周期申请：${decisionModal?.request.datasetName || decisionModal?.request.datasetId || ""}`
				}
				okText={decisionModal?.approved ? "确认批准" : "确认驳回"}
				okButtonProps={{ danger: decisionModal?.approved === false, loading: deciding }}
				cancelText="取消"
				onOk={() => void submitDecision()}
				onCancel={() => {
					if (!deciding) setDecisionModal(null);
				}}
				destroyOnClose
			>
				<Space direction="vertical" size={10} className="w-full">
					{decisionModal ? (
						<div className="text-xs text-slate-600">
							状态流转：{lifecycleStatusLabel(decisionModal.request.previousLifecycleStatus)} →{" "}
							{lifecycleStatusLabel(decisionModal.request.requestedLifecycleStatus)}（申请人：
							{decisionModal.request.createdBy || "-"}）
						</div>
					) : null}
					<Input.TextArea
						rows={3}
						value={decisionNotes}
						onChange={(event) => setDecisionNotes(event.target.value)}
						placeholder="审批备注（可选）"
					/>
				</Space>
			</Modal>
		</div>
	);
}
