import { Alert, Button, Card, Modal, Input, Select, Space, Spin, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import {
	type DataProductDetail,
	type PublicationCheck,
	checkDataProduct,
	type DataProductSummary,
	deleteDataProduct,
	getDataProduct,
	listDataProducts,
	offlineDataProduct,
	publishDataProduct,
} from "@/api/platformApi";
import { type DeptDto, listDepartments } from "@/api/services/deptService";
import { actionColumn, CompactTable } from "@/components/table";
import { formatDateTime } from "@/utils/format";
import { DataProductDetailDrawer } from "./data-products/DataProductDetailDrawer";
import { DataProductFormModal } from "./data-products/DataProductFormModal";
import { levelText, PRODUCT_STATUS_OPTIONS, productStatusTag } from "./data-products/labels";

const { Text } = Typography;
const DEFAULT_PAGE_SIZE = 10;

/** 数据资产 → 数据产品: products group catalog assets and core indicators. */
export default function DataProductsPage() {
	const [rows, setRows] = useState<DataProductSummary[]>([]);
	const [total, setTotal] = useState(0);
	const [loading, setLoading] = useState(false);
	const [keyword, setKeyword] = useState("");
	const [status, setStatus] = useState<string | undefined>(undefined);
	const [page, setPage] = useState(0);
	const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
	const [departments, setDepartments] = useState<DeptDto[] | null>([]);
	const [formOpen, setFormOpen] = useState(false);
	const [editing, setEditing] = useState<DataProductDetail | null>(null);
	const [report, setReport] = useState<{
		id: string;
		name: string;
		checks: PublicationCheck[];
		loading: boolean;
		error?: string;
	} | null>(null);
	const [detailId, setDetailId] = useState<string | null>(null);
	const [detailVersion, setDetailVersion] = useState(0);

	const load = useCallback(async () => {
		setLoading(true);
		try {
			const result = await listDataProducts({ keyword: keyword.trim() || undefined, status, page, size: pageSize });
			setRows(result?.content ?? []);
			setTotal(result?.total ?? 0);
		} catch {
			// the shared request client shows the error
		} finally {
			setLoading(false);
		}
	}, [keyword, status, page, pageSize]);

	useEffect(() => {
		void load();
	}, [load]);

	useEffect(() => {
		listDepartments(undefined, { strict: true })
			.then(setDepartments)
			// null marks "directory unavailable": names fall back to codes and the select says so
			.catch(() => setDepartments(null));
	}, []);

	const deptNames = useMemo(() => new Map((departments ?? []).map((d) => [d.code, d.nameZh || d.code])), [departments]);
	const deptName = useCallback((code?: string | null) => (code ? (deptNames.get(code) ?? code) : "-"), [deptNames]);

	const changed = () => {
		void load();
		setDetailVersion((v) => v + 1);
	};

	const openCreate = () => {
		setEditing(null);
		setFormOpen(true);
	};

	const openEdit = async (row: DataProductSummary) => {
		try {
			setEditing(await getDataProduct(row.id));
			setFormOpen(true);
		} catch {
			// the shared request client shows the error
		}
	};

	const runAction = async (run: () => Promise<unknown>, message: string) => {
		try {
			await run();
			toast.success(message);
			changed();
		} catch {
			// the shared request client shows the server reason (for example a missing member asset)
		}
	};

	const openReport = async (row: DataProductSummary) => {
		const pending = { id: row.id, name: row.name, checks: [], loading: true };
		setReport(pending);
		try {
			const checks = await checkDataProduct(row.id);
			setReport((current) => (current === pending ? { ...pending, checks, loading: false } : current));
		} catch (error) {
			const message = error instanceof Error ? error.message : "请关闭后重新检查";
			setReport((current) => (current === pending ? { ...pending, loading: false, error: message } : current));
		}
	};

	const columns: ColumnsType<DataProductSummary> = [
		{
			title: "产品名称",
			dataIndex: "name",
			render: (_, row) => (
				<div className="min-w-0">
					<Button type="link" size="small" className="h-auto px-0" onClick={() => setDetailId(row.id)}>
						{row.name}
					</Button>
					{row.code ? (
						<div>
							<Text type="secondary" className="text-xs">
								{row.code}
							</Text>
						</div>
					) : null}
				</div>
			),
		},
		{ title: "状态", dataIndex: "status", width: 90, render: (v) => productStatusTag(v) },
		{ title: "负责部门", dataIndex: "ownerDept", width: 160, render: (v) => deptName(v) },
		{ title: "产品密级", dataIndex: "classification", width: 90, render: (v) => levelText(v) },
		{ title: "成员资产", dataIndex: "assetCount", width: 90 },
		{ title: "核心指标", dataIndex: "indicatorCount", width: 90 },
		{ title: "刷新 SLA", dataIndex: "freshnessSla", width: 130, render: (v) => v || "-" },
		{ title: "更新时间", dataIndex: "lastModifiedDate", width: 160, render: (v) => formatDateTime(v) },
		actionColumn<DataProductSummary>(
			(row) => [
				{ key: "detail", label: "详情", onClick: () => setDetailId(row.id) },
				{ key: "edit", label: "编辑", onClick: () => void openEdit(row) },
				row.status === "PUBLISHED"
					? {
							key: "offline",
							label: "下线",
							danger: true,
							confirm: `下线「${row.name}」？下线后资产目录不再把它列为可用产品，可重新发布。`,
							confirmOkText: "下线",
							onClick: () => void runAction(() => offlineDataProduct(row.id), "已下线"),
						}
					: {
							key: "publish",
							label: "发布",
							disabled: row.assetCount === 0,
							tooltip: row.assetCount === 0 ? "至少需要一个成员资产才能发布" : undefined,
							onClick: () => void openReport(row),
						},
				{
					key: "delete",
					label: "删除",
					danger: true,
					disabled: row.status === "PUBLISHED",
					tooltip: row.status === "PUBLISHED" ? "已发布的数据产品请先下线再删除" : undefined,
					confirm: `删除「${row.name}」？删除后不能恢复。`,
					confirmOkText: "删除",
					onClick: () =>
						void runAction(async () => {
							await deleteDataProduct(row.id);
							if (detailId === row.id) setDetailId(null);
						}, "已删除"),
				},
			],
			{ maxActions: 4 },
		),
	];

	const toolbar = (
		<Space wrap>
			<Input.Search
				allowClear
				placeholder="产品名称或编码"
				style={{ width: 220 }}
				onSearch={(value) => {
					setPage(0);
					setKeyword(value);
				}}
			/>
			<Select
				allowClear
				placeholder="全部状态"
				style={{ width: 120 }}
				value={status}
				options={PRODUCT_STATUS_OPTIONS}
				onChange={(value) => {
					setPage(0);
					setStatus(value);
				}}
			/>
			<Button type="primary" onClick={openCreate}>
				新建数据产品
			</Button>
		</Space>
	);

	return (
		<div className="space-y-4">
			<Card title="数据产品" extra={toolbar}>
				<CompactTable
					rowKey={(row) => row.id}
					columns={columns}
					dataSource={rows}
					loading={loading}
					locale={{ emptyText: keyword || status ? "没有符合条件的数据产品" : "还没有数据产品" }}
					pagination={{
						current: page + 1,
						pageSize,
						total,
						onChange: (next, size) => {
							if (size !== pageSize) {
								setPageSize(size);
								setPage(0);
							} else {
								setPage(next - 1);
							}
						},
					}}
				/>
			</Card>
			<Modal
				title={`发布前检查 · ${report?.name ?? ""}`}
				open={!!report}
				okText="发布"
				cancelText="取消"
				okButtonProps={{ disabled: !report?.checks.length || report.checks.some((r) => !!r.reason) }}
				onCancel={() => setReport(null)}
				onOk={() =>
					report &&
					void runAction(async () => {
						await publishDataProduct(report.id);
						setReport(null);
					}, "已发布")
				}
			>
				{report?.loading && <Spin aria-label="正在检查成员资产" />}
				{report?.error && <Alert type="error" message="发布前检查失败" description={report.error} />}
				{!report?.loading && !report?.error && <p>审批系统未接入，操作直接生效</p>}
				<ul>
					{report?.checks.map((r) => (
						<li key={r.member}>
							{r.memberName ?? r.code ?? "成员资产"}
							{r.memberName && r.code ? `（${r.code}）` : ""} ·{" "}
							{r.reason ?? `可发布，${r.fields.length} 个字段，按 ${r.sortColumn} 翻页`}
						</li>
					))}
				</ul>
			</Modal>
			<DataProductFormModal
				open={formOpen}
				editing={editing}
				departments={departments}
				onClose={() => setFormOpen(false)}
				onSaved={(saved, created) => {
					setFormOpen(false);
					changed();
					if (created) setDetailId(saved.product.id);
				}}
			/>
			<DataProductDetailDrawer
				productId={detailId}
				version={detailVersion}
				deptName={deptName}
				onClose={() => setDetailId(null)}
			/>
		</div>
	);
}
