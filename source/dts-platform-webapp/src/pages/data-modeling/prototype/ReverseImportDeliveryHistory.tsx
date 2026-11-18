import dayjs from "dayjs";
import { ChevronDown, ChevronUp, RefreshCw } from "lucide-react";
import { useEffect, useId, useState } from "react";
import { getImportDeliveryHistory, type ImportDeliveryHistory } from "@/api/modelImportDeliveryApi";
import { CompactTable, type CompactColumns } from "@/components/table";
import { Button, RequestState, Status } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

// The history endpoint returns the preview run state, not the apply attempt outcome.
const previewStates: Record<string, { label: string; tone: string }> = {
	PREVIEWED: { label: "已生成预览", tone: "info" },
	BLOCKED: { label: "已阻断", tone: "danger" },
	EXPIRED: { label: "已过期", tone: "warning" },
};

export function ReverseImportDeliveryHistory({ planId, onOpen }: { planId: string; onOpen: (runId: string) => void }) {
	const [open, setOpen] = useState(true);
	const [rows, setRows] = useState<ImportDeliveryHistory[]>([]);
	const [loading, setLoading] = useState(true);
	const [failure, setFailure] = useState("");
	const [refresh, setRefresh] = useState(0);
	const [page, setPage] = useState(1);
	const [pageSize, setPageSize] = useState(10);
	const contentId = useId();
	useEffect(() => {
		if (!open || !planId) return;
		let current = true;
		setLoading(true);
		setRows([]);
		setPage(1);
		setFailure("");
		getImportDeliveryHistory(planId)
			.then((result) => {
				if (current) setRows(result);
			})
			.catch((error) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "导入历史读取失败。").message);
			})
			.finally(() => {
				if (current) setLoading(false);
			});
		return () => {
			current = false;
		};
	}, [planId, open, refresh]);
	const columns: CompactColumns<ImportDeliveryHistory> = [
		{
			title: "导入时间",
			dataIndex: "createdAt",
			width: 185,
			align: "left",
			render: (value: string) => (
				<span className="dmx-history-time">
					{dayjs(value).isValid() ? dayjs(value).format("YYYY-MM-DD HH:mm:ss") : "—"}
				</span>
			),
		},
		{
			title: "批次编号",
			dataIndex: "runId",
			width: 320,
			align: "left",
			render: (value: string) => <code className="dmx-history-run-id">{value}</code>,
		},
		{
			title: "模型数",
			dataIndex: "modelCount",
			width: 100,
			align: "right",
			render: (value: number) => <span className="dmx-history-count">{value}</span>,
		},
		{
			title: "预览状态",
			dataIndex: "status",
			width: 130,
			align: "left",
			render: (value: string) => (
				<Status tone={previewStates[value]?.tone}>{previewStates[value]?.label || "未知状态"}</Status>
			),
		},
		{
			title: "操作",
			key: "actions",
			width: 150,
			align: "left",
			render: (_, row) => (
				<Button className="dmx-history-open-btn" onClick={() => onOpen(row.runId)}>
					查看批次进度
				</Button>
			),
		},
	];
	if (!planId) return null;
	return (
		<section className="dmx-panel dmx-import-history" aria-label="导入历史与批次进度">
			<header>
				<div className="dmx-import-history__heading">
					<h2>导入历史与批次进度</h2>
					{!loading && !failure && rows.length > 0 ? (
						<span className="dmx-status dmx-status--info">共 {rows.length} 批</span>
					) : null}
				</div>
				<div className="dmx-import-history__actions">
					{open ? (
						<Button type="text" disabled={loading} onClick={() => setRefresh((value) => value + 1)}>
							<RefreshCw size={14} />
							刷新
						</Button>
					) : null}
					<Button type="text" aria-expanded={open} aria-controls={contentId} onClick={() => setOpen((value) => !value)}>
						{open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
						{open ? "收起" : "展开"}
					</Button>
				</div>
			</header>
			<div id={contentId} className="dmx-import-history__body" hidden={!open}>
				{open ? (
					loading ? (
						<RequestState kind="loading" title="正在读取导入历史…" description="请稍候。" />
					) : failure ? (
						<RequestState
							kind="error"
							title="导入历史读取失败"
							description={failure}
							onRetry={() => setRefresh((value) => value + 1)}
						/>
					) : (
						<CompactTable<ImportDeliveryHistory>
							columns={columns}
							dataSource={rows}
							rowKey="runId"
							autoSort={false}
							scroll={{ x: 760 }}
							locale={{ emptyText: "当前规划暂无导入历史。完成首次导入后，可在这里查看批次进度。" }}
							pagination={{
								current: page,
								pageSize,
								onChange: (nextPage, nextSize) => {
									setPage(nextSize !== pageSize ? 1 : nextPage);
									setPageSize(nextSize);
								},
							}}
						/>
					)
				) : null}
			</div>
		</section>
	);
}
