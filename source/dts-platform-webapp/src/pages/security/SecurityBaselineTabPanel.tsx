import { useCallback, useEffect, useMemo, useState } from "react";
import { Alert, Button, Card, Col, Descriptions, Input, Row, Select, Space, Statistic, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { toast } from "sonner";
import apiClient from "@/api/apiClient";
import { actionColumn, CompactTable } from "@/components/table";
import { formatTime } from "@/utils/textUtils";

const { Text } = Typography;

type SecurityBaselineCheck = {
	checkKey: string;
	title?: string;
	category?: string;
	severity?: string;
	type?: string;
	description?: string;
	expected?: string;
	remediationStatus?: string;
	remediationNotes?: string;
	lastUpdatedAt?: string;
	lastUpdatedBy?: string;
};

const REMEDIATION_STATUS_OPTIONS = [
	{ label: "待整改 (OPEN)", value: "OPEN" },
	{ label: "整改中 (IN_PROGRESS)", value: "IN_PROGRESS" },
	{ label: "已合规 (COMPLIANT)", value: "COMPLIANT" },
	{ label: "已豁免 (WAIVED)", value: "WAIVED" },
];

const REMEDIATION_META: Record<string, { label: string; color: string }> = {
	COMPLIANT: { label: "已合规", color: "success" },
	PASS: { label: "已合规", color: "success" },
	PASSED: { label: "已合规", color: "success" },
	IN_PROGRESS: { label: "整改中", color: "processing" },
	OPEN: { label: "待整改", color: "warning" },
	WAIVED: { label: "已豁免", color: "default" },
	FAILED: { label: "未通过", color: "error" },
};

const SEVERITY_COLORS: Record<string, string> = {
	CRITICAL: "red",
	HIGH: "volcano",
	MEDIUM: "orange",
	LOW: "blue",
};

export function SecurityBaselineTabPanel() {
	const [checks, setChecks] = useState<SecurityBaselineCheck[]>([]);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const [categoryFilter, setCategoryFilter] = useState<string>("");
	const [statusFilter, setStatusFilter] = useState<string>("");
	const [editingCheck, setEditingCheck] = useState<SecurityBaselineCheck | null>(null);
	const [editStatus, setEditStatus] = useState<string>("IN_PROGRESS");
	const [editNotes, setEditNotes] = useState<string>("");
	const [saving, setSaving] = useState(false);
	const [exporting, setExporting] = useState(false);

	const loadChecks = useCallback(async () => {
		setLoading(true);
		setError(null);
		try {
			const res = await apiClient.get<SecurityBaselineCheck[]>({ url: "/security/baseline/checks" });
			setChecks(Array.isArray(res) ? res : []);
		} catch (err: unknown) {
			const status = Number((err as { response?: { status?: unknown } })?.response?.status ?? 0);
			if (status === 403) {
				setError("当前账号无权查看安全保密基线检查（需所级安全管理员 / 特权角色）。");
			} else {
				setError(err instanceof Error ? err.message : "安全保密基线检查读取失败");
			}
			setChecks([]);
		} finally {
			setLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadChecks();
	}, [loadChecks]);

	const categories = useMemo(() => {
		const set = new Set<string>();
		for (const item of checks) {
			if (item.category) set.add(item.category);
		}
		return Array.from(set).map((c) => ({ label: c, value: c }));
	}, [checks]);

	const filteredChecks = useMemo(
		() =>
			checks.filter((item) => {
				if (categoryFilter && item.category !== categoryFilter) return false;
				if (statusFilter && String(item.remediationStatus || "OPEN").toUpperCase() !== statusFilter) return false;
				return true;
			}),
		[categoryFilter, checks, statusFilter],
	);

	const compliantCount = checks.filter((c) =>
		["COMPLIANT", "PASS", "PASSED"].includes(String(c.remediationStatus || "").toUpperCase()),
	).length;
	const inProgressCount = checks.filter((c) => String(c.remediationStatus || "").toUpperCase() === "IN_PROGRESS").length;
	const openCount = checks.length - compliantCount - inProgressCount;

	const openEditor = (row: SecurityBaselineCheck) => {
		setEditingCheck(row);
		setEditStatus(String(row.remediationStatus || "IN_PROGRESS").toUpperCase());
		setEditNotes(row.remediationNotes || "");
	};

	const saveRemediation = async () => {
		if (!editingCheck) return;
		setSaving(true);
		try {
			await apiClient.put({
				url: `/security/baseline/checks/${encodeURIComponent(editingCheck.checkKey)}`,
				data: {
					status: editStatus,
					notes: editNotes.trim() || undefined,
				},
			});
			toast.success("安全保密基线整改记录已保存");
			setEditingCheck(null);
			await loadChecks();
		} catch (err: unknown) {
			toast.error(err instanceof Error ? err.message : "保存整改记录失败");
		} finally {
			setSaving(false);
		}
	};

	const handleExportReport = async () => {
		setExporting(true);
		try {
			const report = await apiClient.get<Record<string, unknown>>({ url: "/security/baseline/report" });
			const blob = new Blob([JSON.stringify(report ?? {}, null, 2)], { type: "application/json;charset=utf-8" });
			const url = URL.createObjectURL(blob);
			try {
				const link = document.createElement("a");
				link.href = url;
				link.download = `security-baseline-report-${new Date().toISOString().slice(0, 10)}.json`;
				document.body.appendChild(link);
				link.click();
				link.remove();
			} finally {
				URL.revokeObjectURL(url);
			}
			toast.success("安全基线合规报告已导出");
		} catch (err: unknown) {
			toast.error(err instanceof Error ? err.message : "导出安全基线报告失败");
		} finally {
			setExporting(false);
		}
	};

	const columns: ColumnsType<SecurityBaselineCheck> = [
		{
			title: "检查项",
			dataIndex: "title",
			minWidth: 220,
			render: (v: string, row) => (
				<div>
					<div className="font-medium">{v || row.checkKey}</div>
					<Text type="secondary" style={{ fontSize: 12 }}>
						{row.checkKey}
					</Text>
				</div>
			),
		},
		{ title: "分类", dataIndex: "category", width: 130, render: (v?: string) => (v ? <Tag>{v}</Tag> : "-") },
		{
			title: "级别",
			dataIndex: "severity",
			width: 90,
			render: (v?: string) => (
				<Tag color={SEVERITY_COLORS[String(v || "").toUpperCase()] || "default"}>{v || "-"}</Tag>
			),
		},
		{ title: "期望基线要求", dataIndex: "expected", minWidth: 220, ellipsis: true, render: (v?: string) => v || "-" },
		{
			title: "整改状态",
			dataIndex: "remediationStatus",
			width: 110,
			render: (v?: string) => {
				const meta = REMEDIATION_META[String(v || "OPEN").toUpperCase()] || { label: v || "待整改", color: "default" };
				return <Tag color={meta.color}>{meta.label}</Tag>;
			},
		},
		{ title: "整改说明", dataIndex: "remediationNotes", minWidth: 180, ellipsis: true, render: (v?: string) => v || "-" },
		{
			title: "最近更新",
			dataIndex: "lastUpdatedAt",
			width: 170,
			render: (v: string | undefined, row) =>
				v ? `${formatTime(v)}${row.lastUpdatedBy ? ` · ${row.lastUpdatedBy}` : ""}` : "-",
		},
		actionColumn<SecurityBaselineCheck>(
			(row) => [
				{
					key: "remediate",
					label: editingCheck?.checkKey === row.checkKey ? "编辑中" : "登记整改",
					onClick: () => openEditor(row),
				},
			],
			{ width: 110, fixed: false },
		),
	];

	return (
		<Space direction="vertical" size={16} className="w-full" data-testid="security-baseline-panel">
			<Alert
				showIcon
				type="info"
				message="涉密信息系统分级保护（BMB17.1-2024 / BMB17.2-2024）机密级安全保密基线检查"
				description="支持按检查项核对口令复杂度、历史口令限制、登录锁定、PKI/USBKey 认证及审计保护要求，在线维护整改状态并导出合规基线报告。"
			/>

			<Row gutter={[16, 16]}>
				<Col xs={12} sm={6}>
					<Card size="small">
						<Statistic title="检查项总数" value={checks.length} />
					</Card>
				</Col>
				<Col xs={12} sm={6}>
					<Card size="small">
						<Statistic title="已合规" value={compliantCount} valueStyle={{ color: "#3f8600" }} />
					</Card>
				</Col>
				<Col xs={12} sm={6}>
					<Card size="small">
						<Statistic title="整改中" value={inProgressCount} valueStyle={{ color: "#1677ff" }} />
					</Card>
				</Col>
				<Col xs={12} sm={6}>
					<Card size="small">
						<Statistic title="待整改 / 其他" value={Math.max(0, openCount)} valueStyle={{ color: openCount > 0 ? "#cf1322" : undefined }} />
					</Card>
				</Col>
			</Row>

			{error ? <Alert type="warning" showIcon message={error} /> : null}

			{editingCheck ? (
				<Card
					size="small"
					title={`维护安全基线整改记录：${editingCheck.title || editingCheck.checkKey}`}
					extra={
						<Space>
							<Button onClick={() => setEditingCheck(null)}>取消</Button>
							<Button type="primary" loading={saving} onClick={() => void saveRemediation()}>
								保存整改记录
							</Button>
						</Space>
					}
				>
					<Space direction="vertical" size={12} className="w-full">
						<Descriptions bordered size="small" column={{ xs: 1, md: 2 }}>
							<Descriptions.Item label="检查项标识">{editingCheck.checkKey}</Descriptions.Item>
							<Descriptions.Item label="分类 / 级别">
								{`${editingCheck.category || "-"} / ${editingCheck.severity || "-"}`}
							</Descriptions.Item>
							<Descriptions.Item label="检查说明" span={2}>
								{editingCheck.description || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="期望基线" span={2}>
								{editingCheck.expected || "-"}
							</Descriptions.Item>
						</Descriptions>
						<Space wrap align="center">
							<Text>整改状态：</Text>
							<Select
								value={editStatus}
								options={REMEDIATION_STATUS_OPTIONS}
								style={{ width: 200 }}
								onChange={setEditStatus}
							/>
						</Space>
						<div>
							<div className="mb-1 text-xs text-slate-600">整改说明与测评证据</div>
							<Input.TextArea
								rows={3}
								value={editNotes}
								onChange={(e) => setEditNotes(e.target.value)}
								placeholder="填写整改措施、验证结论或测评报告编号"
								maxLength={1000}
							/>
						</div>
					</Space>
				</Card>
			) : null}

			<Card
				title="安全基线检查清单"
				extra={
					<Space wrap>
						<Select
							allowClear
							placeholder="按分类筛选"
							value={categoryFilter || undefined}
							options={categories}
							style={{ width: 160 }}
							onChange={(val) => setCategoryFilter(val || "")}
						/>
						<Select
							allowClear
							placeholder="按整改状态筛选"
							value={statusFilter || undefined}
							options={REMEDIATION_STATUS_OPTIONS}
							style={{ width: 160 }}
							onChange={(val) => setStatusFilter(val || "")}
						/>
						<Button loading={exporting} onClick={() => void handleExportReport()}>
							导出基线报告
						</Button>
						<Button loading={loading} onClick={() => void loadChecks()}>
							刷新
						</Button>
					</Space>
				}
			>
				<CompactTable<SecurityBaselineCheck>
					rowKey="checkKey"
					columns={columns}
					dataSource={filteredChecks}
					loading={loading}
					scroll={{ x: 1120 }}
					pagination={{ pageSize: 15 }}
				/>
			</Card>
		</Space>
	);
}
