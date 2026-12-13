import { Alert, Button, Input, Modal, Space, Tag, Tooltip } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import {
	decideStorageApproval,
	getTaskStorageApprovals,
	submitTaskStorageApprovals,
	type TableStorageApprovalItemDTO,
	type TaskStorageApprovalSummaryDTO,
} from "@/api/ingestionStorageApproval";
import { CompactTable } from "@/components/table";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";
import styles from "./AccessPlanDetailPage.module.css";

type Props = {
	taskId: number;
	disabled?: boolean;
	revisionKey?: string;
	onSummaryChange?: (summary: TaskStorageApprovalSummaryDTO | null) => void;
};

const STATUS_META: Record<string, { color: string; label: string }> = {
	APPROVED: { color: "success", label: "已获批" },
	PENDING: { color: "processing", label: "审批中" },
	REJECTED: { color: "error", label: "已驳回" },
	STALE: { color: "warning", label: "配置已变更" },
	UNSUBMITTED: { color: "default", label: "未提交" },
};

function extractErrorMessage(err: unknown, fallback: string): string {
	const respMsg = (err as { response?: { data?: { message?: string; detail?: string } } })?.response?.data;
	if (typeof respMsg?.message === "string" && respMsg.message.trim()) return respMsg.message.trim();
	if (typeof respMsg?.detail === "string" && respMsg.detail.trim()) return respMsg.detail.trim();
	if (err instanceof Error && err.message.trim()) return err.message.trim();
	return fallback;
}

export function AccessStorageApprovalPanel({ taskId, disabled = false, revisionKey, onSummaryChange }: Props) {
	const [summary, setSummary] = useState<TaskStorageApprovalSummaryDTO | null>(null);
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState<string>("");
	const [submitModal, setSubmitModal] = useState<{ targetTables: string[]; label: string } | null>(null);
	const [submitReason, setSubmitReason] = useState("");
	const [submitting, setSubmitting] = useState(false);
	const [decisionModal, setDecisionModal] = useState<{
		item: TableStorageApprovalItemDTO;
		approved: boolean;
	} | null>(null);
	const [decisionNotes, setDecisionNotes] = useState("");
	const [deciding, setDeciding] = useState(false);
	const requestIdRef = useRef(0);

	const loadSummary = useCallback(async () => {
		if (!taskId || taskId <= 0) return;
		const reqId = ++requestIdRef.current;
		setLoading(true);
		setLoadError("");
		try {
			const data = await getTaskStorageApprovals(taskId);
			if (requestIdRef.current !== reqId) return;
			if (data && typeof data === "object" && Array.isArray(data.tables)) {
				setSummary(data);
				onSummaryChange?.(data);
			} else {
				setSummary(null);
				onSummaryChange?.(null);
			}
		} catch (err: any) {
			if (requestIdRef.current !== reqId) return;
			setSummary(null);
			onSummaryChange?.(null);
			const status = err?.response?.status;
			if (typeof status === "number" && status >= 400) {
				setLoadError(extractErrorMessage(err, "加载入湖存储审批状态失败，请刷新重试。"));
			}
		} finally {
			if (requestIdRef.current === reqId) {
				setLoading(false);
			}
		}
	}, [onSummaryChange, taskId]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: reload storage approval status whenever the task revision or latest execution changes.
	useEffect(() => {
		void loadSummary();
		return () => {
			requestIdRef.current += 1;
		};
	}, [loadSummary, revisionKey]);

	const submittableTargets = useMemo(() => {
		if (!summary?.tables?.length) return [];
		return summary.tables
			.filter((row) => !row.approved && row.status !== "PENDING")
			.map((row) => row.targetTableKey);
	}, [summary]);

	const handleSubmitConfirm = async () => {
		if (!submitModal) return;
		setSubmitting(true);
		try {
			const next = await submitTaskStorageApprovals(taskId, {
				targetTables: submitModal.targetTables,
				reason: submitReason.trim() || undefined,
			});
			setSummary(next);
			onSummaryChange?.(next);
			const approved = submitModal.targetTables.every((key) =>
				next.tables.some((row) => row.targetTableKey === key && row.approved),
			);
			toast.success(approved ? "入湖存储审批已通过" : "入湖存储审批申请已提交");
			setSubmitModal(null);
			setSubmitReason("");
		} catch (err) {
			toast.error(extractErrorMessage(err, "提交入湖存储审批失败"));
		} finally {
			setSubmitting(false);
		}
	};

	const handleDecideConfirm = async () => {
		if (!decisionModal?.item.requestId) return;
		setDeciding(true);
		try {
			await decideStorageApproval(decisionModal.item.requestId, {
				approved: decisionModal.approved,
				notes: decisionNotes.trim() || undefined,
			});
			toast.success(decisionModal.approved ? "已批准该表入湖存储申请" : "已驳回该表入湖存储申请");
			setDecisionModal(null);
			setDecisionNotes("");
			await loadSummary();
		} catch (err) {
			toast.error(extractErrorMessage(err, "审批处理失败"));
		} finally {
			setDeciding(false);
		}
	};

	if (!summary && !loadError) {
		return null;
	}

	const columns: ColumnsType<TableStorageApprovalItemDTO> = [
		{
			title: "源表 / 资源",
			dataIndex: "sourceTable",
			key: "sourceTable",
			width: 160,
			ellipsis: true,
			render: (value?: string | null) => value || "未记录",
		},
		{
			title: "目标表",
			dataIndex: "targetTableKey",
			key: "targetTableKey",
			width: 200,
			ellipsis: true,
		},
		{
			title: "写入策略",
			dataIndex: "writeMode",
			key: "writeMode",
			width: 130,
			render: (value?: string | null) => value || "DEFAULT",
		},
		{
			title: "审批状态",
			dataIndex: "status",
			key: "status",
			width: 120,
			render: (status: string, row) => {
				const meta = STATUS_META[String(status || "").toUpperCase()] || { color: "default", label: status || "未知" };
				const tag = <Tag color={meta.color}>{meta.label}</Tag>;
				return row.mismatchReason ? <Tooltip title={row.mismatchReason}>{tag}</Tooltip> : tag;
			},
		},
		{
			title: "申请人 / 审批人",
			key: "actors",
			width: 170,
			render: (_: unknown, row) => {
				if (!row.requester && !row.approver) return "-";
				return (
					<div className="text-xs leading-5">
						<div>申请：{row.requester || "-"}</div>
						{row.approver ? <div>审批：{row.approver}</div> : null}
					</div>
				);
			},
		},
		{
			title: "审批说明",
			key: "notes",
			width: 180,
			ellipsis: true,
			render: (_: unknown, row) => row.decisionNotes || row.reason || "-",
		},
		{
			title: "关联执行记录",
			key: "execution",
			width: 170,
			render: (_: unknown, row) => {
				if (!row.lastExecutionId) return "-";
				return (
					<div className="text-xs leading-5">
						<div className="font-mono">{row.lastExecutionId}</div>
						{row.lastExecutedAt ? <div>{formatTimestamp(row.lastExecutedAt)}</div> : null}
					</div>
				);
			},
		},
		{
			title: "操作",
			key: "actions",
			width: 170,
			fixed: "right",
			render: (_: unknown, row) => {
				if (row.status === "APPROVED") {
					return <span className="text-xs text-emerald-700">可执行入湖</span>;
				}
				if (row.status === "PENDING" && row.requestId) {
					if (row.canApprove) {
						return (
							<Space size={6}>
								<Button
									size="small"
									type="primary"
									disabled={disabled}
									onClick={() => {
										setDecisionModal({ item: row, approved: true });
										setDecisionNotes("");
									}}
								>
									批准
								</Button>
								<Button
									size="small"
									danger
									disabled={disabled}
									onClick={() => {
										setDecisionModal({ item: row, approved: false });
										setDecisionNotes("");
									}}
								>
									驳回
								</Button>
							</Space>
						);
					}
					return (
						<Tooltip title="严格模式下需由其他授权审批人审批（或在资产概览待审批列表处理）">
							<Tag color="processing">待审批人处理</Tag>
						</Tooltip>
					);
				}
				return (
					<Button
						size="small"
						disabled={disabled}
						onClick={() => {
							setSubmitModal({
								targetTables: [row.targetTableKey],
								label: row.targetTableKey,
							});
							setSubmitReason("");
						}}
					>
						{row.status === "REJECTED" || row.status === "STALE" ? "重新申请" : "提交审批"}
					</Button>
				);
			},
		},
	];

	return (
		<section className={styles.section} data-testid="platform-access-storage-approval-panel">
			<div className={styles.sectionHeading}>
				<Space size={8} wrap>
					<h2>生产入湖存储审批（逐表）</h2>
					{summary ? (
						summary.allApproved ? (
							<Tag color="success">
								已获批 {summary.approvedCount}/{summary.totalTables}
							</Tag>
						) : (
							<Tag color={summary.strictMode ? "warning" : "default"}>
								{summary.autoApproval ? "执行时自动审批" : summary.strictMode ? "严格门禁" : "宽松模式"} · 已获批{" "}
								{summary.approvedCount}/{summary.totalTables}
							</Tag>
						)
					) : null}
				</Space>
				<Space size={8}>
					{submittableTargets.length > 0 ? (
						<Button
							size="small"
							type="primary"
							disabled={disabled || loading}
							data-testid="platform-access-storage-approval-submit-all"
							onClick={() => {
								setSubmitModal({
									targetTables: submittableTargets,
									label: `全部 ${submittableTargets.length} 张待审批目标表`,
								});
								setSubmitReason("");
							}}
						>
							批量提交审批
						</Button>
					) : null}
					<Button size="small" loading={loading} onClick={() => void loadSummary()}>
						刷新审批状态
					</Button>
				</Space>
			</div>

			{loadError ? (
				<Alert type="error" showIcon message="入湖存储审批状态加载失败" description={loadError} />
			) : null}

			{summary?.strictMode && !summary.allApproved && summary.blockingReason ? (
				<Alert
					type="warning"
					showIcon
					message="未通过逐表存储审批，当前禁止建表或写入"
					description={summary.blockingReason}
					data-testid="platform-access-storage-approval-blocking-alert"
				/>
			) : null}

			{summary ? (
				<CompactTable<TableStorageApprovalItemDTO>
					rowKey="targetTableKey"
					size="small"
					columns={columns}
					dataSource={summary.tables}
					loading={loading}
					scroll={{ x: 1120 }}
					pagination={summary.tables.length > 10 ? { pageSize: 10 } : false}
					locale={{ emptyText: "当前任务未配置明确目标表" }}
				/>
			) : null}

			<Modal
				open={Boolean(submitModal)}
				title={`提交生产入湖存储审批：${submitModal?.label || ""}`}
				okText="确认提交"
				okButtonProps={{ loading: submitting }}
				cancelText="取消"
				onOk={() => void handleSubmitConfirm()}
				onCancel={() => {
					if (!submitting) setSubmitModal(null);
				}}
				destroyOnClose
			>
				<Space direction="vertical" size={10} className="w-full">
					<div className="text-xs text-slate-600">
						目标表范围：{submitModal?.targetTables.join("、") || "-"}
					</div>
					<Input.TextArea
						rows={3}
						value={submitReason}
						onChange={(event) => setSubmitReason(event.target.value)}
						placeholder="请填写本次入湖存储用途与业务说明（可选）"
					/>
				</Space>
			</Modal>

			<Modal
				open={Boolean(decisionModal)}
				title={
					decisionModal?.approved
						? `批准入湖存储申请：${decisionModal.item.targetTableKey}`
						: `驳回入湖存储申请：${decisionModal?.item.targetTableKey || ""}`
				}
				okText={decisionModal?.approved ? "确认批准" : "确认驳回"}
				okButtonProps={{ danger: decisionModal?.approved === false, loading: deciding }}
				cancelText="取消"
				onOk={() => void handleDecideConfirm()}
				onCancel={() => {
					if (!deciding) setDecisionModal(null);
				}}
				destroyOnClose
			>
				<Space direction="vertical" size={10} className="w-full">
					{decisionModal ? (
						<div className="text-xs text-slate-600">
							目标表：{decisionModal.item.targetTableKey} · 写入策略：{decisionModal.item.writeMode || "DEFAULT"} · 申请人：
							{decisionModal.item.requester || "-"}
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
		</section>
	);
}
