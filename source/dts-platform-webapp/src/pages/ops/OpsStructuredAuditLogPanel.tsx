import { useCallback, useEffect, useState } from "react";
import { Alert, Button, Card, Descriptions, Input, Select, Space, Tag, Typography, message } from "antd";
import type { ColumnsType } from "antd/es/table";
import apiClient from "@/api/apiClient";
import { listAuditLogs } from "@/api/platformApi";
import { CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";

const { Text } = Typography;

type StructuredAuditLogRow = {
	id?: string | number;
	occurredAt?: string;
	clientIp?: string;
	sourceIp?: string;
	targetIp?: string;
	operationName?: string;
	operationCode?: string;
	moduleName?: string;
	moduleKey?: string;
	result?: string;
	httpStatus?: number | null;
	errorMessage?: string;
	affectedFeature?: string;
	actorName?: string;
	actorId?: string;
	requestUri?: string;
	httpMethod?: string;
	durationMs?: number | null;
	summary?: string;
	metadata?: Record<string, unknown>;
};

const RESULT_OPTIONS = [
	{ label: "全部结果", value: "" },
	{ label: "仅异常 / 失败", value: "FAILED" },
	{ label: "仅成功", value: "SUCCESS" },
];

function resolveText(row: StructuredAuditLogRow, primary: unknown, metaKey?: string): string {
	if (typeof primary === "string" && primary.trim()) return primary.trim();
	if (metaKey && row.metadata && typeof row.metadata[metaKey] === "string") {
		const m = String(row.metadata[metaKey]).trim();
		if (m) return m;
	}
	return "-";
}

function isErrorResult(row: StructuredAuditLogRow): boolean {
	const r = String(row.result || "").toUpperCase();
	if (["FAILED", "FAIL", "ERROR", "DENIED", "FORBIDDEN"].includes(r)) return true;
	return typeof row.httpStatus === "number" && row.httpStatus >= 400;
}

function normalizeAuditPage(raw: unknown): {
	content: StructuredAuditLogRow[];
	total: number;
	faultSummaryOnly: boolean;
} {
	if (!raw || typeof raw !== "object") return { content: [], total: 0, faultSummaryOnly: false };
	const obj = raw as Record<string, unknown>;
	const list = Array.isArray(obj.content)
		? (obj.content as StructuredAuditLogRow[])
		: Array.isArray(obj.items)
			? (obj.items as StructuredAuditLogRow[])
			: Array.isArray(raw)
				? (raw as StructuredAuditLogRow[])
				: [];
	const total = Number(obj.totalElements ?? obj.total ?? list.length);
	return {
		content: list,
		total: Number.isFinite(total) ? total : list.length,
		faultSummaryOnly: Boolean(obj.faultSummaryOnly),
	};
}

export function OpsStructuredAuditLogPanel() {
	const [rows, setRows] = useState<StructuredAuditLogRow[]>([]);
	const [total, setTotal] = useState(0);
	const [faultSummaryOnly, setFaultSummaryOnly] = useState(false);
	const [page, setPage] = useState(1);
	const [pageSize, setPageSize] = useState(20);
	const [loading, setLoading] = useState(false);
	const [exporting, setExporting] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const [resultFilter, setResultFilter] = useState<string>("");
	const [keyword, setKeyword] = useState("");
	const [appliedKeyword, setAppliedKeyword] = useState("");
	const [targetIpFilter, setTargetIpFilter] = useState("");
	const [affectedFeatureFilter, setAffectedFeatureFilter] = useState("");
	const [selectedRow, setSelectedRow] = useState<StructuredAuditLogRow | null>(null);

	const loadLogs = useCallback(async () => {
		setLoading(true);
		setError(null);
		try {
			const res = await listAuditLogs({
				page: page - 1,
				size: pageSize,
				result: resultFilter || undefined,
				keyword: appliedKeyword || undefined,
				targetIp: targetIpFilter.trim() || undefined,
				affectedFeature: affectedFeatureFilter.trim() || undefined,
			});
			const normalized = normalizeAuditPage(res);
			setRows(normalized.content);
			setTotal(normalized.total);
			setFaultSummaryOnly(normalized.faultSummaryOnly);
			if (normalized.faultSummaryOnly && resultFilter === "SUCCESS") {
				setResultFilter("");
			}
		} catch (err: unknown) {
			const status = Number((err as { response?: { status?: unknown } })?.response?.status ?? 0);
			if (status === 403) {
				setError("当前账号无权查看平台结构化错误与审计日志（需所级特权或安全审计角色）。");
			} else {
				setError(err instanceof Error ? err.message : "结构化运行与错误日志读取失败");
			}
			setRows([]);
			setTotal(0);
		} finally {
			setLoading(false);
		}
	}, [affectedFeatureFilter, appliedKeyword, page, pageSize, resultFilter, targetIpFilter]);

	const handleExportCsv = useCallback(async () => {
		setExporting(true);
		try {
			const blob = await apiClient.get<Blob>({
				url: "/security/audit-logs/export",
				params: {
					result: faultSummaryOnly ? undefined : resultFilter || undefined,
					keyword: (appliedKeyword || keyword).trim() || undefined,
					targetIp: targetIpFilter.trim() || undefined,
					affectedFeature: affectedFeatureFilter.trim() || undefined,
				},
				responseType: "blob",
				headers: { Accept: "text/csv" },
			});
			const targetBlob =
				blob instanceof Blob ? blob : new Blob([blob as unknown as BlobPart], { type: "text/csv;charset=utf-8" });
			const url = URL.createObjectURL(targetBlob);
			try {
				const link = document.createElement("a");
				link.href = url;
				link.download = "audit-logs.csv";
				document.body.appendChild(link);
				link.click();
				document.body.removeChild(link);
			} finally {
				URL.revokeObjectURL(url);
			}
			message.success("日志导出成功");
		} catch (err: unknown) {
			const status = Number((err as { response?: { status?: unknown } })?.response?.status ?? 0);
			if (status === 403) {
				message.error("当前账号无权导出审计日志");
			} else {
				message.error(err instanceof Error ? err.message : "审计日志导出失败");
			}
		} finally {
			setExporting(false);
		}
	}, [affectedFeatureFilter, appliedKeyword, faultSummaryOnly, keyword, resultFilter, targetIpFilter]);

	useEffect(() => {
		void loadLogs();
	}, [loadLogs]);

	const columns: ColumnsType<StructuredAuditLogRow> = [
		{
			title: "时间",
			dataIndex: "occurredAt",
			width: 175,
			render: (v?: string) => formatTime(v),
		},
		{
			title: "源IP",
			key: "sourceIp",
			width: 135,
			render: (_, row) => resolveText(row, row.clientIp || row.sourceIp, "sourceIp"),
		},
		{
			title: "目标IP",
			key: "targetIp",
			width: 135,
			render: (_, row) => resolveText(row, row.targetIp, "targetIp"),
		},
		{
			title: "操作",
			key: "operation",
			width: 200,
			ellipsis: true,
			render: (_, row) => (
				<div>
					<div className="font-medium">{row.operationName || row.operationCode || "-"}</div>
					{row.httpMethod || row.requestUri ? (
						<div className="truncate text-xs text-slate-500">
							{[row.httpMethod, row.requestUri].filter(Boolean).join(" ")}
						</div>
					) : null}
				</div>
			),
		},
		{
			title: "状态",
			key: "result",
			width: 110,
			render: (_, row) => {
				const err = isErrorResult(row);
				return (
					<Space size={4}>
						<Tag color={err ? "error" : "success"}>{err ? "异常" : "正常"}</Tag>
						{row.httpStatus != null ? <Tag>{row.httpStatus}</Tag> : null}
					</Space>
				);
			},
		},
		{
			title: "受影响的功能",
			key: "affectedFeature",
			width: 170,
			ellipsis: true,
			render: (_, row) => resolveText(row, row.affectedFeature || row.moduleName || row.moduleKey, "affectedFeature"),
		},
		{
			title: "异常原因",
			key: "errorReason",
			minWidth: 200,
			ellipsis: true,
			render: (_, row) => {
				const text = resolveText(row, row.errorMessage, "errorReason");
				return isErrorResult(row) && text !== "-" ? <Text type="danger">{text}</Text> : text;
			},
		},
		{
			title: "操作人",
			key: "actor",
			width: 110,
			render: (_, row) => row.actorName || row.actorId || "-",
		},
		{
			title: "详情",
			key: "detail",
			width: 84,
			fixed: "right",
			render: (_, row) => (
				<Button
					type="link"
					size="small"
					onClick={() => setSelectedRow((prev) => (prev?.id === row.id ? null : row))}
				>
					{selectedRow?.id === row.id ? "收起" : "查看"}
				</Button>
			),
		},
	];

	const visibleResultOptions = faultSummaryOnly
		? RESULT_OPTIONS.filter((opt) => opt.value !== "SUCCESS")
		: RESULT_OPTIONS;

	return (
		<Space direction="vertical" size={16} className="w-full" data-testid="ops-structured-audit-log-panel">
			<Card
				title="功能运行、接口调用与错误日志"
				extra={
					<Space wrap>
						{!faultSummaryOnly ? (
							<Button
								type={resultFilter === "FAILED" ? "primary" : "default"}
								onClick={() => {
									setPage(1);
									setResultFilter((prev) => (prev === "FAILED" ? "" : "FAILED"));
								}}
							>
								{resultFilter === "FAILED" ? "显示全部日志" : "仅看错误日志"}
							</Button>
						) : null}
						<Button loading={exporting} onClick={() => void handleExportCsv()}>
							导出 CSV
						</Button>
						<Button loading={loading} onClick={() => void loadLogs()}>
							刷新
						</Button>
					</Space>
				}
			>
				<Space direction="vertical" size={12} className="w-full">
					{faultSummaryOnly ? (
						<Alert
							type="info"
							showIcon
							message="当前处于运维故障摘要模式：仅展示异常/失败事件（FAILED / HTTP >= 400）的脱敏诊断摘要；全量操作审计明细仅限安全审计三员查看。"
						/>
					) : null}
					<Space wrap>
						<Select
							value={resultFilter}
							options={visibleResultOptions}
							style={{ width: 150 }}
							onChange={(val) => {
								setPage(1);
								setResultFilter(val || "");
							}}
						/>
						<Input.Search
							allowClear
							placeholder="搜索操作、路径、异常原因或操作人"
							value={keyword}
							style={{ width: 280 }}
							onChange={(e) => {
								setKeyword(e.target.value);
								if (!e.target.value) {
									setPage(1);
									setAppliedKeyword("");
								}
							}}
							onSearch={(val) => {
								setPage(1);
								setAppliedKeyword(val.trim());
							}}
						/>
						<Input
							allowClear
							placeholder="目标IP筛选"
							value={targetIpFilter}
							style={{ width: 160 }}
							onChange={(e) => {
								setPage(1);
								setTargetIpFilter(e.target.value);
							}}
						/>
						<Input
							allowClear
							placeholder="受影响功能筛选"
							value={affectedFeatureFilter}
							style={{ width: 180 }}
							onChange={(e) => {
								setPage(1);
								setAffectedFeatureFilter(e.target.value);
							}}
						/>
					</Space>

					{error ? <Alert type="warning" showIcon message={error} /> : null}

					{selectedRow ? (
						<Card
							size="small"
							title="日志详情"
							extra={<Button size="small" onClick={() => setSelectedRow(null)}>收起详情</Button>}
						>
							<Descriptions bordered size="small" column={{ xs: 1, md: 2 }}>
								<Descriptions.Item label="时间">{formatTime(selectedRow.occurredAt)}</Descriptions.Item>
								<Descriptions.Item label="操作人">{selectedRow.actorName || selectedRow.actorId || "-"}</Descriptions.Item>
								<Descriptions.Item label="源IP">
									{resolveText(selectedRow, selectedRow.clientIp || selectedRow.sourceIp, "sourceIp")}
								</Descriptions.Item>
								<Descriptions.Item label="目标IP">
									{resolveText(selectedRow, selectedRow.targetIp, "targetIp")}
								</Descriptions.Item>
								<Descriptions.Item label="操作">
									{selectedRow.operationName || selectedRow.operationCode || "-"}
								</Descriptions.Item>
								<Descriptions.Item label="受影响的功能">
									{resolveText(selectedRow, selectedRow.affectedFeature || selectedRow.moduleName || selectedRow.moduleKey, "affectedFeature")}
								</Descriptions.Item>
								<Descriptions.Item label="请求路径" span={2}>
									{[selectedRow.httpMethod, selectedRow.requestUri].filter(Boolean).join(" ") || "-"}
								</Descriptions.Item>
								<Descriptions.Item label="HTTP 状态 / 结果">
									{`${selectedRow.result || "-"} / ${selectedRow.httpStatus ?? "-"}`}
								</Descriptions.Item>
								<Descriptions.Item label="响应耗时">
									{selectedRow.durationMs != null ? `${selectedRow.durationMs} ms` : "-"}
								</Descriptions.Item>
								<Descriptions.Item label="异常原因" span={2}>
									{resolveText(selectedRow, selectedRow.errorMessage, "errorReason")}
								</Descriptions.Item>
								<Descriptions.Item label="摘要" span={2}>
									{selectedRow.summary || "-"}
								</Descriptions.Item>
							</Descriptions>
						</Card>
					) : null}

					<CompactTable<StructuredAuditLogRow>
						rowKey={(row, idx) => String(row.id ?? `${row.occurredAt}-${idx}`)}
						columns={columns}
						dataSource={rows}
						loading={loading}
						scroll={{ x: 1280 }}
						pagination={{
							current: page,
							pageSize,
							total,
							showSizeChanger: true,
							pageSizeOptions: [10, 20, 50],
							onChange: (nextPage, nextSize) => {
								setPage(nextSize !== pageSize ? 1 : nextPage);
								setPageSize(nextSize);
							},
						}}
					/>
				</Space>
			</Card>
		</Space>
	);
}
