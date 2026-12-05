import {PlanningScopeNavigation} from "./PlanningScopeNavigation";
import {scopePlanningRows} from "./planningScope";
import {MartSubjectList} from "./MartSubjectList";
import "./planningScope.css";
import { Pagination } from "antd";
import type { TablePaginationConfig } from "antd/es/table";
import type { FilterValue, SorterResult } from "antd/es/table/interface";
import { Search } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { deleteBusinessProcessApi, type Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import { deleteWarehouseLayer, type WarehouseLayerView } from "@/api/warehouseLayerApi";
import {
	actionColumnWidth,
	type CompactColumns,
	CompactTable,
	compareCell,
	type RowAction,
	RowActions,
} from "@/components/table";
import { useArchitectureDictionaryWriteAccess } from "@/pages/data-architecture/useArchitectureDictionaryWriteAccess";
import { useUserInfo } from "@/store/userStore";
import { confirmDialog } from "@/utils/confirmDialog";
import type { DataModelingRoute } from "../types";
import { CatalogDomainForm } from "./PlanningCatalogEditors";
import {
	asDataMart,
	asWarehouseLayer,
	BusinessProcessForm,
	DataMartForm,
	SubjectDomainForm,
	WarehouseLayerForm,
} from "./PlanningEditors";
import { Button, PageHeader, RequestState, Status, Toast, useTransientMessage } from "./PrototypePrimitives";
import {
	loadPlanningProjection,
	normalizeModelingRequestFailure,
	type PlanningProjectionRow,
} from "./services/planningProjectionService";
import {
	type HierarchicalSubjectDomainView,
	orderSubjectDomainsHierarchically,
	type SubjectDomainNodeType,
	subjectDomainNodeTypeLabel,
} from "./services/subjectDomainHierarchyService";
import { useDataModelingMenuGrant } from "./useDataModelingMenuGrant";

const ownerIdOf = (userInfo: unknown) => {
	if (!userInfo || typeof userInfo !== "object") return "";
	const value = (userInfo as Record<string, unknown>).id;
	return value == null ? "" : String(value).trim();
};

const LAYER_GROUP_LABEL: Record<string, string> = {
	STAGING: "贴源层",
	COMMON: "公共层",
	APPLICATION: "应用层",
};

const CREATABLE_VIEWS = new Set([
	"business-domains",
	"business-categories",
	"domains",
	"layers",
	"processes",
	"marts",
	"subjects",
]);

const PAGE_SIZE = 10;

type ProjectionTableRow = {
	key: string;
	id: string;
	cells: string[];
	group?: string;
	source?: unknown;
};

type PlanningPageProps = {
	route: DataModelingRoute;
	surface?: "modeling" | "architecture";
	activeId?: string;
	onActiveChange?: (id: string | null) => void;
};

export function PlanningPage({ route, surface = "modeling", activeId = "", onActiveChange }: PlanningPageProps) {
	const modelingMenuGrant = useDataModelingMenuGrant();
	const architectureWriteAccess = useArchitectureDictionaryWriteAccess();
	const canMaintain = surface === "architecture" ? architectureWriteAccess : modelingMenuGrant;
	const userInfo = useUserInfo();
	const requestEpoch = useRef(0);
	const [projection, setProjection] = useState<Awaited<ReturnType<typeof loadPlanningProjection>> | null>(null);
	const [loading, setLoading] = useState(true);
	const [failure, setFailure] = useState<{ kind: "permission" | "request"; message: string } | null>(null);
	const [query, setQuery] = useState("");
	const [scopeId,setScopeId]=useState("");
	const [editorDirty,setEditorDirty]=useState(false);
	const [page, setPage] = useState(1);
	const [pageSize, setPageSize] = useState(PAGE_SIZE);
	const [sort, setSort] = useState<{ index: number; order: "ascend" | "descend" } | null>(null);
	const previousView = useRef(route.view);
	const [drawer, setDrawer] = useState<{
		open: boolean;
		editing: unknown;
		catalogView?: "business-categories" | "domains";
	}>({ open: false, editing: null });
	const { message, show } = useTransientMessage();

	const load = useCallback(async () => {
		const epoch = ++requestEpoch.current;
		setLoading(true);
		setFailure(null);
		try {
			const next = await loadPlanningProjection(route.view, {
				includeUncodedDomains: surface === "architecture" && route.view === "business-domains",
			});
			if (requestEpoch.current !== epoch) return;
			setProjection(next);
		} catch (error) {
			if (requestEpoch.current !== epoch) return;
			setProjection(null);
			setFailure(normalizeModelingRequestFailure(error, `${route.title}读取失败，请稍后重新加载。`));
		} finally {
			if (requestEpoch.current === epoch) setLoading(false);
		}
	}, [route.title, route.view, surface]);

	useEffect(() => {
		void load();
		return () => {
			requestEpoch.current += 1;
		};
	}, [load]);

	useEffect(() => {
		if (previousView.current !== route.view) {
			setQuery(""); setScopeId("");
			setPage(1);
			setDrawer({ open: false, editing: null });
			previousView.current = route.view;
		}
	}, [route.view]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: a search change intentionally returns to the first page.
	useEffect(() => setPage(1), [query]);

	const visibleRows = useMemo(() => {
		const normalized = query.trim().toLocaleLowerCase();
		const scoped=scopePlanningRows(route.view,projection?.rows||[],scopeId);
		if (!normalized) return scoped;
		return scoped.filter((row) =>
			row.cells.some((cell) => cell.toLocaleLowerCase().includes(normalized)),
		);
	}, [projection?.rows, query, route.view,scopeId]);

	// 数仓分层按 layerGroup 分组展示，重排会打散分组，因此该视图不开放排序。
	const groupedView = route.view === "layers";
	const sortedRows = useMemo(() => {
		if (groupedView || !sort) return visibleRows;
		const direction = sort.order === "ascend" ? 1 : -1;
		return [...visibleRows].sort((a, b) => direction * compareCell(a.cells[sort.index], b.cells[sort.index]));
	}, [visibleRows, sort, groupedView]);

	const pageCount = Math.max(1, Math.ceil(sortedRows.length / pageSize));
	const currentPage = Math.min(page, pageCount);
	const pageRows = sortedRows.slice((currentPage - 1) * pageSize, currentPage * pageSize);

	useEffect(() => {
		if (page > pageCount) setPage(pageCount);
	}, [page, pageCount]);
	useEffect(() => {
		if (!activeId) return;
		const index = sortedRows.findIndex((row) => row.id === activeId);
		if (index >= 0) setPage(Math.floor(index / pageSize) + 1);
	}, [activeId, sortedRows, pageSize]);

	const creatable = CREATABLE_VIEWS.has(route.view);
	const hasActions = CREATABLE_VIEWS.has(route.view);
	const viewingRetiredMart = route.view === "marts" && asDataMart(drawer.editing)?.status === "RETIRED";

	const handleDone = useCallback(
		async (result: string) => {
			setEditorDirty(false);
			setDrawer({ open: false, editing: null });
			onActiveChange?.(null);
			show(result);
			await load();
		},
		[load, onActiveChange, show],
	);

	const closeDrawer = () => {
		if(editorDirty&&!window.confirm("规划修改尚未保存，确认放弃并关闭？"))return;
		setEditorDirty(false);
		setDrawer({ open: false, editing: null });
		onActiveChange?.(null);
	};

	const openRow = (row: PlanningProjectionRow) => {
		setEditorDirty(false);
		setDrawer({
			open: true,
			editing: row.source,
			catalogView: route.view === "business-domains" ? "domains" : undefined,
		});
		onActiveChange?.(row.id);
	};

	const deleteProcess = async (process: Sprint64BusinessProcess) => {
		if (
			!(await confirmDialog({
				title: "确认停用业务过程",
				content: `确认停用业务过程“${process.name}”？稳定标识和历史引用将继续保留。`,
				okText: "停用",
				danger: true,
			}))
		)
			return;
		try {
			await deleteBusinessProcessApi(process.domainId, process.processId);
			show("业务过程已停用");
			await load();
		} catch (error) {
			show(normalizeModelingRequestFailure(error, "业务过程停用失败。").message);
		}
	};

	const deleteLayer = async (layer: WarehouseLayerView) => {
		if (
			!layer ||
			!(await confirmDialog({
				title: "确认删除自定义分层",
				content: `确认删除自定义分层“${layer.name}（${layer.code}）”？`,
				okText: "删除",
				danger: true,
			}))
		)
			return;
		try {
			await deleteWarehouseLayer(layer.code);
			show("数仓分层已删除");
			await load();
		} catch (error) {
			show(normalizeModelingRequestFailure(error, "数仓分层删除失败。").message);
		}
	};

	const rowActions = useCallback(
		(row: PlanningProjectionRow): RowAction[] => {
			switch (route.view) {
				case "business-domains":
				case "business-categories":
				case "domains":
				case "subjects":
					return [{ key: "open", label: canMaintain ? "编辑" : "查看", onClick: () => openRow(row) }];
				case "marts":
					return [
						{
							key: "open",
							label: canMaintain && asDataMart(row.source)?.status !== "RETIRED" ? "编辑" : "查看",
							onClick: () => openRow(row),
						},
					];
				case "processes": {
					const process = row.source as Sprint64BusinessProcess;
					const retired = String(process.lifecycleStatus || "ACTIVE").toUpperCase() === "RETIRED";
					return [
						{ key: "open", label: canMaintain ? "编辑" : "查看", onClick: () => openRow(row) },
						{
							key: "retire",
							label: retired ? "已停用" : "停用",
							danger: true,
							disabled: !canMaintain || retired,
							onClick: () => void deleteProcess(process),
						},
					];
				}
				case "layers": {
					const layer = asWarehouseLayer(row.source);
					return [
						{ key: "open", label: "查看", onClick: () => openRow(row) },
						{
							key: "delete",
							label: "删除",
							danger: true,
							hidden: !layer?.deletable,
							disabled: !canMaintain,
							onClick: () => void deleteLayer(layer as WarehouseLayerView),
						},
						{
							key: "builtin",
							label: "内置",
							disabled: true,
							hidden: Boolean(layer?.deletable),
							tooltip: "内置分层由平台维护，不可删除",
						},
					];
				}
				default:
					return [];
			}
		},
		[canMaintain, deleteLayer, deleteProcess, openRow, route.view],
	);

	const renderEditor = () => {
		switch (route.view) {
			case "business-domains":
			case "business-categories":
			case "domains":
				return (
					<CatalogDomainForm
						initialParentId={scopeId}
						canMaintain={canMaintain}
						initial={drawer.editing}
						onDone={handleDone}
						view="domains"
					/>
				);
			case "processes":
				return <BusinessProcessForm initialDomainId={scopeId} canMaintain={canMaintain} initial={drawer.editing} onDone={handleDone} />;
			case "layers":
				return <WarehouseLayerForm canMaintain={canMaintain} initial={drawer.editing} onDone={handleDone} />;
			case "marts":
				return (
					<> <DataMartForm
						canMaintain={canMaintain}
						initial={drawer.editing}
						onDone={handleDone}
						ownerId={ownerIdOf(userInfo)}
					/>
					{asDataMart(drawer.editing)?.id?<MartSubjectList key={asDataMart(drawer.editing)!.id} martId={asDataMart(drawer.editing)!.id} canMaintain={canMaintain&&!viewingRetiredMart}/>:null}</>
				);
			case "subjects":
				return <SubjectDomainForm initialMartId={scopeId} canMaintain={canMaintain} initial={drawer.editing} onDone={handleDone} />;
			default:
				return null;
		}
	};

	const projectionTableRows = useMemo<ProjectionTableRow[]>(() => {
		if (route.view !== "layers") {
			return pageRows.map((row) => ({ key: row.id, id: row.id, cells: row.cells, source: row.source }));
		}
		const nodes: ProjectionTableRow[] = [];
		let lastGroup = "";
		for (const row of pageRows) {
			const layer = asWarehouseLayer(row.source);
			const group = layer ? LAYER_GROUP_LABEL[layer.layerGroup] || layer.layerGroup : "";
			if (group !== lastGroup) {
				nodes.push({ key: `group-${group}-${row.id}`, id: "", cells: [], group });
				lastGroup = group;
			}
			nodes.push({ key: row.id, id: row.id, cells: row.cells, source: row.source });
		}
		return nodes;
	}, [pageRows, route.view]);

	const onTableChange = useCallback(
		(
			nextPagination: TablePaginationConfig,
			_filters: Record<string, FilterValue | null>,
			sorter: SorterResult<ProjectionTableRow> | SorterResult<ProjectionTableRow>[],
		) => {
			const first = Array.isArray(sorter) ? sorter.find((entry) => entry.order) : sorter;
			const nextSort =
				first?.order && first.columnKey != null ? { index: Number(first.columnKey), order: first.order } : null;
			const nextSize = nextPagination.pageSize ?? PAGE_SIZE;
			const sortChanged = nextSort?.index !== sort?.index || nextSort?.order !== sort?.order;
			setSort(nextSort);
			setPageSize(nextSize);
			// 换每页条数或换排序都回到第一页，否则会停在一个不存在的页码上。
			setPage(nextSize !== pageSize || sortChanged ? 1 : (nextPagination.current ?? 1));
		},
		[pageSize, sort],
	);

	const headerNames = projection?.headers || [];
	const subjectHierarchyById = useMemo(() => {
		const map = new Map<string, { depth: number; parentName: string | null; nodeType: SubjectDomainNodeType }>();
		if (route.view !== "subjects" || !projection?.rows?.length) return map;
		const items = projection.rows
			.map((row) => row.source as HierarchicalSubjectDomainView | undefined)
			.filter((item): item is HierarchicalSubjectDomainView => Boolean(item && typeof item.id === "string"));
		for (const entry of orderSubjectDomainsHierarchically(items)) {
			map.set(entry.item.id, {
				depth: entry.depth,
				parentName: entry.parentName,
				nodeType: entry.nodeType,
			});
		}
		return map;
	}, [projection?.rows, route.view]);

	const columns = useMemo<CompactColumns<ProjectionTableRow>>(() => {
		const total = headerNames.length + (hasActions ? 1 : 0);
		return [
			...headerNames.map((header, index) => ({
				title: header,
				dataIndex: index,
				key: String(index),
				// 受控分页：排序在 sortedRows 上做，交给 onChange 回传列下标。
				sorter: !groupedView,
				sortOrder: sort?.index === index ? sort.order : null,
				onCell: (record: ProjectionTableRow) => (record.group ? { colSpan: index === 0 ? total : 0 } : {}),
				render: (_: unknown, record: ProjectionTableRow) => {
					if (record.group) return index === 0 ? record.group : null;
					const cell = record.cells[index];
					if (route.view === "subjects" && index === 1) {
						const meta = subjectHierarchyById.get(record.id);
						const indent = !sort && !query.trim() && meta ? meta.depth * 18 : 0;
						const nodeType = meta?.nodeType ?? "ANALYSIS_SUBJECT";
						return (
							<div
								data-depth={meta?.depth ?? 0}
								style={{ display: "inline-flex", alignItems: "center", gap: 6, paddingLeft: indent, flexWrap: "wrap" }}
							>
								{indent > 0 ? (
									<span aria-hidden="true" style={{ color: "#6b7280", fontSize: 12 }}>
										└
									</span>
								) : null}
								<span>{cell}</span>
								<span
									data-node-type={nodeType}
									style={{
										padding: "0 6px",
										borderRadius: 4,
										background:
											nodeType === "SUBJECT_DOMAIN"
												? "#eef4ff"
												: nodeType === "BUSINESS_OBJECT"
													? "#f3effe"
													: "#eef2f7",
										color:
											nodeType === "SUBJECT_DOMAIN"
												? "#2557c7"
												: nodeType === "BUSINESS_OBJECT"
													? "#6236b8"
													: "#4b5563",
										fontSize: 11,
										lineHeight: "18px",
									}}
								>
									{subjectDomainNodeTypeLabel(nodeType)}
								</span>
								{meta?.parentName ? (
									<span style={{ color: "#6b7280", fontSize: 12 }}>上级：{meta.parentName}</span>
								) : null}
							</div>
						);
					}
					return ["已发布", "已确认", "启用"].includes(cell) ? (
						<Status tone="success">{cell}</Status>
					) : ["草稿", "未确认"].includes(cell) ? (
						<Status tone="warning">{cell}</Status>
					) : (
						cell
					);
				},
			})),
			...(hasActions
				? [
						{
							title: "操作",
							dataIndex: "actions",
							fixed: "right" as const,
							width: actionColumnWidth(groupedView ? 2 : 1),
							onCell: (record: ProjectionTableRow) => (record.group ? { colSpan: 0 } : {}),
							render: (_: unknown, row: ProjectionTableRow) =>
								row.group ? null : <RowActions items={rowActions(row as PlanningProjectionRow)} emptyText="内置" />,
						},
					]
				: []),
		];
	}, [headerNames, hasActions, rowActions, groupedView, sort, route.view, subjectHierarchyById, query]);
	return (
		<main className="dmx-page">
			<section className="dmx-planning-content">
				<PageHeader
					actions={
						<>
							<Button disabled={loading} onClick={() => void load()}>
								刷新
							</Button>
							{creatable && (route.view === "business-domains" || route.view === "business-categories" || route.view === "domains") ? (
								<Button
									disabled={!canMaintain}
									onClick={() => setDrawer({ open: true, editing: null, catalogView: "domains" })}
									primary
								>
									新建数据域
								</Button>
							) : creatable ? (
								<Button disabled={!canMaintain} primary onClick={() => setDrawer({ open: true, editing: null })}>
									新建{route.title}
								</Button>
							) : null}
						</>
					}
					title={route.title}
					trail={surface === "architecture" ? "数仓规划 / 平台规划" : "数据建模"}
				/>
				{drawer.open ? (
					<section className="dmx-catalog-panel" data-testid="planning-editor-page" style={{ display: "block", padding: 20 }}>
						<div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 12, marginBottom: 16 }}>
							<h2 style={{ margin: 0, fontSize: 16, fontWeight: 600 }}>
								{`${drawer.editing ? (canMaintain && !viewingRetiredMart && route.view !== "layers" ? "编辑" : "查看") : "新建"}${
									route.view === "business-domains" || route.view === "business-categories" || route.view === "domains"
										? "数据域"
										: route.title
								}`}
							</h2>
							<Button onClick={closeDrawer}>关闭</Button>
						</div>
						<div onChange={() => setEditorDirty(true)}>{renderEditor()}</div>
					</section>
				) : loading ? (
					<RequestState kind="loading" title="正在加载" />
				) : failure ? (
					<RequestState
						description={failure.message}
						kind={failure.kind === "permission" ? "permission" : "error"}
						onRetry={failure.kind === "request" ? () => void load() : undefined}
						title={failure.kind === "permission" ? "无权访问" : "读取失败"}
					/>
				) : projection ? (
					<section className="dmx-catalog-panel">
                        <PlanningScopeNavigation view={route.view} rows={projection.rows} value={scopeId} onChange={id=>{setScopeId(id);setPage(1);}} onEditCategory={openRow} canMaintain={canMaintain}/>
                        <div className="dmx-planning-table-area">
						{projection.headers.length ? (
							<>
								<div className="dmx-list-toolbar">
									<label>
										<Search size={15} />
										<input
											onChange={(event) => setQuery(event.target.value)}
											placeholder="搜索名称、编码或说明"
											value={query}
										/>
									</label>
								</div>
								<div className="dmx-table-scroll">
									<CompactTable<ProjectionTableRow>
										columns={columns}
										dataSource={projectionTableRows}
										pagination={
											groupedView
												? false
												: {
														current: currentPage,
														pageSize,
														total: sortedRows.length,
													}
										}
										onChange={onTableChange}
										rowClassName={(record) =>
											record.group ? "dmx-table-group" : record.id === activeId ? "selected" : ""
										}
										rowKey="key"
									/>
								</div>
								{groupedView ? (
									<Pagination
										current={currentPage}
										pageSize={pageSize}
										total={sortedRows.length}
										showSizeChanger
										pageSizeOptions={[10, 20, 50, 100]}
										showTotal={(total) => `共 ${total} 条`}
										size="small"
										onChange={(nextPage, nextSize) => {
											setPage(nextSize !== pageSize ? 1 : nextPage);
											setPageSize(nextSize);
										}}
									/>
								) : null}
								{!visibleRows.length ? (
									<RequestState description="当前目录暂无记录。" kind="empty" title={`暂无${route.title}`} />
								) : null}
							</>
						) : (
							<RequestState
								description={projection.readOnlyReason || "当前目录暂无可展示记录。"}
								kind="empty"
								title={`暂无${route.title}`}
							/>
						)}
					</div>
					</section>
				) : null}
			</section>
			<Toast message={message} />
		</main>
	);
}
