import { Alert, Breadcrumb, Button, Card, Empty, Input, Modal, Select, Space, Spin, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useMemo, useRef, useState } from "react";
import { Link, useLocation, useNavigate, useParams } from "react-router";
import { toast } from "sonner";
import { PageHeader } from "@/components/page-header";
import { CompactTable } from "@/components/table";
import { useMenuStore } from "@/store/menuStore";
import { useUserRoles } from "@/store/userStore";
import {
	analyticsApi,
	type CardDetail,
	type CardExportFormat,
	type CollectionListItem,
	type SemanticMetaResponse,
	type SemanticModelMeta,
	type SemanticPromoteResult,
	type SemanticQueryBody,
	type SemanticQueryResponse,
	type SemanticVirtualDataset,
} from "../../api/analyticsApi";
import { ChartRenderer, type VisualizationType } from "../../components/charts";
import { ErrorNotice } from "../../components/ErrorNotice";
import { getEffectiveLocale, type Locale } from "../../i18n";
import SemanticFieldExplorer from "./SemanticFieldExplorer";
import SemanticModelCanvas from "./SemanticModelCanvas";
import SemanticModelingEmptyState from "./SemanticModelingEmptyState";
import { canPromoteSemanticModel, hasSemanticModelingMenuAccess } from "./semanticAccess";
import { buildSemanticJoinOptions } from "./semanticCanvas.helpers";

type LoadState<T> = { state: "loading" } | { state: "loaded"; value: T } | { state: "error"; error: unknown };

type QueryFilter = { field: string; op: string; value: string };
type DerivedMetricDraft = { id: string; label: string; expression: string };

const FILTER_OP_OPTIONS = [
	{ label: "=", value: "=" },
	{ label: "!=", value: "!=" },
	{ label: ">", value: ">" },
	{ label: ">=", value: ">=" },
	{ label: "<", value: "<" },
	{ label: "<=", value: "<=" },
	{ label: "IN", value: "in" },
	{ label: "LIKE", value: "like" },
];

const DISPLAY_OPTIONS: Array<{ label: string; value: VisualizationType }> = [
	{ label: "表格", value: "table" },
	{ label: "柱状", value: "bar" },
	{ label: "折线", value: "line" },
	{ label: "饼图", value: "pie" },
	{ label: "数字", value: "scalar" },
];

function toMessage(error: unknown, fallback: string): string {
	if (error instanceof Error && error.message) {
		return error.message;
	}
	return fallback;
}

function asRecord(value: unknown): Record<string, unknown> | null {
	return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
}

function asArray<T = Record<string, unknown>>(value: unknown): T[] {
	return Array.isArray(value) ? (value as T[]) : [];
}

function readId(value: unknown): string {
	if (typeof value === "string") return value;
	if (typeof value === "number") return String(value);
	return "";
}

function readLabel(value: Record<string, unknown>, fallback: string): string {
	return String(value.label ?? value.display_name ?? value.name ?? value.id ?? fallback);
}

function extractSemanticQuery(datasetQuery: unknown): SemanticQueryBody | null {
	const record = asRecord(datasetQuery);
	if (!record) return null;
	const semantic = asRecord(record.semantic_query);
	if (semantic) {
		return semantic as unknown as SemanticQueryBody;
	}
	return String(record.type ?? "").toLowerCase() === "semantic" ? (record as unknown as SemanticQueryBody) : null;
}

function toBaseType(type?: string): string {
	const normalized = String(type ?? "").toLowerCase();
	if (normalized === "number" || normalized === "integer" || normalized === "decimal" || normalized === "float") {
		return "type/Float";
	}
	if (normalized === "date") {
		return "type/Date";
	}
	if (normalized === "datetime" || normalized === "timestamp" || normalized === "time") {
		return "type/DateTime";
	}
	if (normalized === "boolean") {
		return "type/Boolean";
	}
	return "type/Text";
}

function applySemanticDraft(
	state: SemanticQueryBody | null | undefined,
	setBaseModelId: (value: string) => void,
	setSelectedJoinTargets: (value: string[]) => void,
	setSelectedMeasures: (value: string[]) => void,
	setSelectedDimensions: (value: string[]) => void,
	setFilters: (value: QueryFilter[]) => void,
	setDerivedMetrics: (value: DerivedMetricDraft[]) => void,
	setLimit: (value: number) => void,
) {
	if (!state) return;
	setBaseModelId(String(state.base ?? ""));
	setSelectedJoinTargets(
		asArray<Record<string, unknown>>(state.joins)
			.map((item) => readId(item.to))
			.filter(Boolean),
	);
	setSelectedMeasures(asArray<string>(state.measures).map((item) => String(item)));
	setSelectedDimensions(
		asArray<string | Record<string, unknown>>(state.dimensions)
			.map((item) => (typeof item === "string" ? item : readId(item.id)))
			.filter(Boolean),
	);
	setFilters(
		asArray<Record<string, unknown>>(state.filters).map((item) => ({
			field: readId(item.field),
			op: String(item.op ?? "="),
			value: Array.isArray(item.value) ? item.value.join(",") : String(item.value ?? ""),
		})),
	);
	setDerivedMetrics(
		asArray<Record<string, unknown>>(state.derived_metrics).map((item, index) => ({
			id: readId(item.id) || `derived_${index + 1}`,
			label: String(item.label ?? item.id ?? `派生指标 ${index + 1}`),
			expression: String(item.expression ?? ""),
		})),
	);
	setLimit(typeof state.limit === "number" ? state.limit : 200);
}

export default function SemanticCardEditorPage() {
	const locale: Locale = useMemo(() => getEffectiveLocale(), []);
	const navigate = useNavigate();
	const location = useLocation();
	const appliedMetricLink = useRef("");
	const params = useParams();
	const menus = useMenuStore((state) => state.menus);
	const roles = useUserRoles();
	const canModel = useMemo(() => hasSemanticModelingMenuAccess(menus), [menus]);
	const canPromote = canPromoteSemanticModel(roles || []);
	const isVirtualDatasetMode = location.pathname.includes("/virtual-datasets");
	const recordId = params.id ? String(params.id) : null;
	const vdsFromSearch = new URLSearchParams(location.search).get("vds");

	const [metaState, setMetaState] = useState<LoadState<SemanticMetaResponse>>({ state: "loading" });
	const [collectionsState, setCollectionsState] = useState<LoadState<CollectionListItem[]>>({ state: "loading" });
	const [recordState, setRecordState] = useState<LoadState<CardDetail | SemanticVirtualDataset> | null>(
		recordId || vdsFromSearch ? { state: "loading" } : null,
	);
	const [queryState, setQueryState] = useState<LoadState<SemanticQueryResponse> | null>(null);
	const [previewState, setPreviewState] = useState<LoadState<SemanticQueryResponse> | null>(null);
	const [promoteState, setPromoteState] = useState<LoadState<SemanticPromoteResult> | null>(null);
	const [saving, setSaving] = useState(false);
	const [savingVds, setSavingVds] = useState(false);
	const [exportingFormat, setExportingFormat] = useState<CardExportFormat | null>(null);
	const [vdsModalOpen, setVdsModalOpen] = useState(false);

	const [name, setName] = useState("");
	const [description, setDescription] = useState("");
	const [collectionId, setCollectionId] = useState<number | null>(null);
	const [baseModelId, setBaseModelId] = useState("");
	const [selectedJoinTargets, setSelectedJoinTargets] = useState<string[]>([]);
	const [selectedMeasures, setSelectedMeasures] = useState<string[]>([]);
	const [selectedDimensions, setSelectedDimensions] = useState<string[]>([]);
	const [filters, setFilters] = useState<QueryFilter[]>([]);
	const [derivedMetrics, setDerivedMetrics] = useState<DerivedMetricDraft[]>([]);
	const [limit, setLimit] = useState(200);
	const [timeRange, setTimeRange] = useState<SemanticQueryBody["timeRange"]>();
	const [displayType, setDisplayType] = useState<VisualizationType>("table");

	useEffect(() => {
		let cancelled = false;
		analyticsApi
			.getSemanticMeta({ exposedToModeler: true })
			.then((value) => {
				if (cancelled) return;
				setMetaState({ state: "loaded", value });
			})
			.catch((error) => {
				if (cancelled) return;
				setMetaState({ state: "error", error });
			});
		return () => {
			cancelled = true;
		};
	}, []);

	useEffect(() => {
		let cancelled = false;
		if (isVirtualDatasetMode) {
			setCollectionsState({ state: "loaded", value: [] });
			return () => {
				cancelled = true;
			};
		}
		analyticsApi
			.listCollections()
			.then((value) => {
				if (cancelled) return;
				setCollectionsState({ state: "loaded", value });
			})
			.catch((error) => {
				if (cancelled) return;
				setCollectionsState({ state: "error", error });
			});
		return () => {
			cancelled = true;
		};
	}, [isVirtualDatasetMode]);

	useEffect(() => {
		let cancelled = false;
		if (!recordId && !vdsFromSearch) {
			setRecordState(null);
			return () => {
				cancelled = true;
			};
		}

		const load = async () => {
			try {
				if (isVirtualDatasetMode && recordId) {
					const value = await analyticsApi.getSemanticVirtualDataset(recordId);
					if (cancelled) return;
					setRecordState({ state: "loaded", value });
					return;
				}
				if (!isVirtualDatasetMode && recordId) {
					const value = await analyticsApi.getCard(recordId);
					if (cancelled) return;
					setRecordState({ state: "loaded", value });
					return;
				}
				if (!isVirtualDatasetMode && vdsFromSearch) {
					const value = await analyticsApi.getSemanticVirtualDataset(vdsFromSearch);
					if (cancelled) return;
					setRecordState({ state: "loaded", value });
				}
			} catch (error) {
				if (cancelled) return;
				setRecordState({ state: "error", error });
			}
		};

		setRecordState({ state: "loading" });
		void load();
		return () => {
			cancelled = true;
		};
	}, [isVirtualDatasetMode, recordId, vdsFromSearch]);

	const models = metaState.state === "loaded" ? (metaState.value.models ?? []) : [];
	const noSemanticModels = metaState.state === "loaded" && models.length === 0;
	const modelMap = useMemo(() => {
		const map = new Map<string, SemanticModelMeta>();
		for (const model of models) {
			const key = readId(model.id);
			if (key) {
				map.set(key, model);
			}
		}
		return map;
	}, [models]);

	const baseModel = modelMap.get(baseModelId);
	const joinOptions = useMemo(
		() => buildSemanticJoinOptions(models, baseModelId, selectedJoinTargets),
		[baseModelId, models, selectedJoinTargets],
	);
	const joinOptionMap = useMemo(() => new Map(joinOptions.map((option) => [option.targetId, option])), [joinOptions]);

	const selectedModelIds = [baseModelId, ...selectedJoinTargets].filter(Boolean);
	const availableModels = models.filter((model) => selectedModelIds.includes(readId(model.id)));
	const metricOptions = availableModels.flatMap((model) =>
		asArray<Record<string, unknown>>(model.metrics).map((metric) => ({
			value: readId(metric.id),
			label: `${model.label || model.id} / ${readLabel(metric, readId(metric.id))}`,
			raw: metric,
		})),
	);
	const dimensionOptions = availableModels.flatMap((model) =>
		asArray<Record<string, unknown>>(model.dimensions).map((dimension) => ({
			value: readId(dimension.id),
			label: `${model.label || model.id} / ${readLabel(dimension, readId(dimension.id))}`,
			raw: dimension,
		})),
	);
	const governedMetrics = metricOptions.filter(
		(option) => selectedMeasures.includes(option.value) && option.raw.indicatorId,
	);
	const metricTime = asRecord(asRecord(governedMetrics[0]?.raw.analysisConfig)?.timeBinding);
	const metricOptionMap = useMemo(() => new Map(metricOptions.map((item) => [item.value, item])), [metricOptions]);
	const dimensionOptionMap = useMemo(
		() => new Map(dimensionOptions.map((item) => [item.value, item])),
		[dimensionOptions],
	);

	useEffect(() => {
		if (metaState.state !== "loaded") return;
		if (baseModelId) return;
		const searchBase = new URLSearchParams(location.search).get("base");
		if (searchBase && modelMap.has(searchBase)) {
			setBaseModelId(searchBase);
			return;
		}
		const first = models[0];
		if (first?.id) {
			setBaseModelId(readId(first.id));
		}
	}, [baseModelId, location.search, metaState.state, modelMap, models]);

	useEffect(() => {
		const joinSet = new Set(joinOptions.map((item) => item.targetId));
		setSelectedJoinTargets((current) =>
			current.every((item) => joinSet.has(item)) ? current : current.filter((item) => joinSet.has(item)),
		);
	}, [joinOptions]);

	useEffect(() => {
		const metricSet = new Set(metricOptions.map((item) => item.value));
		if (metaState.state !== "loaded" || !baseModelId) return;
		const metric = new URLSearchParams(location.search).get("metric");
		if (!recordId && metric && metricSet.has(metric) && appliedMetricLink.current !== location.search) {
			appliedMetricLink.current = location.search;
			setSelectedMeasures([metric]);
			return;
		}
		setSelectedMeasures((current) =>
			current.every((item) => metricSet.has(item)) ? current : current.filter((item) => metricSet.has(item)),
		);
	}, [metricOptions, metaState.state, baseModelId, location.search, recordId]);

	useEffect(() => {
		const dimensionSet = new Set(dimensionOptions.map((item) => item.value));
		if (metaState.state !== "loaded" || !baseModelId) return;
		setSelectedDimensions((current) =>
			current.every((item) => dimensionSet.has(item)) ? current : current.filter((item) => dimensionSet.has(item)),
		);
		setFilters((current) => {
			const next = current.filter(
				(item) =>
					!item.field || dimensionSet.has(item.field) || metricOptions.some((metric) => metric.value === item.field),
			);
			return next.length === current.length ? current : next;
		});
	}, [dimensionOptions, metricOptions, metaState.state, baseModelId]);

	useEffect(() => {
		if (recordState?.state !== "loaded") return;
		const loaded = recordState.value;
		if (isVirtualDatasetMode || "state" in loaded) {
			const vds = loaded as SemanticVirtualDataset;
			const state = asRecord(vds.state) as unknown as SemanticQueryBody | null;
			setName(String(vds.name ?? ""));
			setDescription(String(vds.description ?? ""));
			setCollectionId(null);
			setDisplayType("table");
			applySemanticDraft(
				state,
				setBaseModelId,
				setSelectedJoinTargets,
				setSelectedMeasures,
				setSelectedDimensions,
				setFilters,
				setDerivedMetrics,
				setLimit,
			);
			return;
		}

		const card = loaded as CardDetail;
		const semanticQuery = extractSemanticQuery(card.dataset_query);
		setName(String(card.name ?? ""));
		setDescription(String(card.description ?? ""));
		setCollectionId(typeof card.collection_id === "number" ? card.collection_id : null);
		setDisplayType((card.display as VisualizationType) || "table");
		if (semanticQuery) {
			setTimeRange(semanticQuery.timeRange);
			applySemanticDraft(
				semanticQuery,
				setBaseModelId,
				setSelectedJoinTargets,
				setSelectedMeasures,
				setSelectedDimensions,
				setFilters,
				setDerivedMetrics,
				setLimit,
			);
		}
	}, [isVirtualDatasetMode, recordState]);

	const buildSemanticQuery = (): SemanticQueryBody => ({
		indicatorRefs: governedMetrics.length
			? governedMetrics.map((item) => ({
					id: String(item.raw.indicatorId),
					version: String(item.raw.indicatorVersion),
				}))
			: undefined,
		timeRange,
		base: baseModelId || undefined,
		joins: selectedJoinTargets.map((target) => {
			const matched = joinOptionMap.get(target);
			return {
				to: target,
				via: matched?.path,
				type: matched?.joinType,
			};
		}),
		measures: selectedMeasures,
		dimensions: selectedDimensions,
		filters: filters
			.filter((item) => item.field && item.op)
			.map((item) => ({
				field: item.field,
				op: item.op,
				value:
					item.op === "in"
						? item.value
								.split(",")
								.map((value) => value.trim())
								.filter(Boolean)
						: item.value,
			})),
		derived_metrics: derivedMetrics
			.filter((item) => item.expression.trim())
			.map((item) => ({ id: item.id, label: item.label.trim() || item.id, expression: item.expression.trim() })),
		limit,
		format: "json",
	});

	const toggleJoinTarget = (targetId: string) => {
		setSelectedJoinTargets((current) => {
			if (current.includes(targetId)) {
				return current.filter((item) => item !== targetId);
			}
			return [...current, targetId];
		});
	};

	const toggleMeasure = (measureId: string) => {
		setSelectedMeasures((current) => {
			if (current.includes(measureId)) {
				return current.filter((item) => item !== measureId);
			}
			return [...current, measureId];
		});
	};

	const toggleDimension = (dimensionId: string) => {
		setSelectedDimensions((current) => {
			if (current.includes(dimensionId)) {
				return current.filter((item) => item !== dimensionId);
			}
			return [...current, dimensionId];
		});
	};

	const currentQuery = buildSemanticQuery();
	const currentDatabaseId = typeof baseModel?.database_id === "number" ? baseModel.database_id : null;
	const currentChartData =
		queryState?.state === "loaded"
			? {
					rows: queryState.value.rows ?? [],
					cols: (queryState.value.columns ?? []).map((column) => ({
						name: column.id ?? column.label ?? "col",
						display_name: column.label ?? column.id ?? "col",
						base_type: toBaseType(column.type),
					})),
				}
			: null;

	const fieldFilterOptions = [...metricOptions, ...dimensionOptions];
	const resultColumns: ColumnsType<Record<string, unknown>> = (
		queryState?.state === "loaded" ? (queryState.value.columns ?? []) : []
	).map((column, index) => ({
		title: column.label ?? column.id ?? `列${index + 1}`,
		dataIndex: String(index),
		key: String(column.id ?? index),
		render: (_: unknown, record) => record[String(index)] ?? "-",
	}));
	const resultRows =
		queryState?.state === "loaded"
			? (queryState.value.rows ?? []).map((row, rowIndex) => {
					const record: Record<string, unknown> = { key: rowIndex };
					(row ?? []).forEach((value, colIndex) => {
						record[String(colIndex)] = value;
					});
					return record;
				})
			: [];

	const runQuery = async () => {
		if (!currentQuery.base) {
			toast.error("请先选择基础模型");
			return;
		}
		setQueryState({ state: "loading" });
		try {
			const value = await analyticsApi.runSemanticQuery(currentQuery);
			setQueryState({ state: "loaded", value });
		} catch (error) {
			setQueryState({ state: "error", error });
		}
	};

	const previewSql = async () => {
		if (!currentQuery.base) {
			toast.error("请先选择基础模型");
			return;
		}
		setPreviewState({ state: "loading" });
		try {
			const value = await analyticsApi.previewSemanticSql(currentQuery);
			setPreviewState({ state: "loaded", value });
		} catch (error) {
			setPreviewState({ state: "error", error });
		}
	};

	const saveCard = async () => {
		if (!canModel) {
			toast.error("当前账号未分配语义建模菜单权限");
			return;
		}
		if (!name.trim() || !currentDatabaseId || !currentQuery.base) {
			toast.error("请补全名称和基础模型");
			return;
		}
		if (recordId && recordState?.state === "loaded" && !isVirtualDatasetMode) {
			const previous = extractSemanticQuery((recordState.value as CardDetail).dataset_query);
			const oldRefs = previous?.indicatorRefs || [];
			const changed = oldRefs.filter((old) =>
				governedMetrics.some((item) => item.raw.indicatorId === old.id && item.raw.indicatorVersion !== old.version),
			);
			if (
				changed.length &&
				!window.confirm(
					`本次将升级 ${changed.length} 个公共指标版本。保存后，所有引用这张卡片的看板将使用新口径；其他卡片保持原版本。确认保存？`,
				)
			)
				return;
		}
		setSaving(true);
		try {
			const body = {
				name: name.trim(),
				description: description.trim() || null,
				collection_id: collectionId,
				display: displayType,
				dataset_query: {
					database: currentDatabaseId,
					type: "semantic",
					semantic_query: currentQuery,
				},
				visualization_settings: {
					semantic: {
						measures: selectedMeasures,
						dimensions: selectedDimensions,
					},
				},
			};
			const saved =
				recordId && !isVirtualDatasetMode
					? await analyticsApi.updateCard(recordId, body)
					: await analyticsApi.createCard(body);
			toast.success("语义卡片已保存");
			navigate(`/bi/questions/${encodeURIComponent(String(saved.id))}`);
		} catch (error) {
			toast.error(toMessage(error, "保存卡片失败"));
		} finally {
			setSaving(false);
		}
	};

	const saveVirtualDataset = async () => {
		if (!canModel) {
			toast.error("当前账号未分配语义建模菜单权限");
			return;
		}
		if (!currentQuery.base) {
			toast.error("请先选择基础模型");
			return;
		}
		if (!name.trim()) {
			toast.error("请先填写名称");
			return;
		}
		setSavingVds(true);
		try {
			const body = {
				name: name.trim(),
				description: description.trim() || null,
				state: currentQuery,
			};
			const saved =
				isVirtualDatasetMode && recordId
					? await analyticsApi.updateSemanticVirtualDataset(recordId, body)
					: await analyticsApi.createSemanticVirtualDataset(body);
			toast.success("虚拟数据集已保存");
			setVdsModalOpen(false);
			if (!isVirtualDatasetMode) {
				navigate(`/bi/virtual-datasets/${encodeURIComponent(String(saved.id))}`);
			}
		} catch (error) {
			toast.error(toMessage(error, "保存虚拟数据集失败"));
		} finally {
			setSavingVds(false);
		}
	};

	const promoteVirtualDataset = async () => {
		if (!recordId || !canPromote) {
			return;
		}
		setPromoteState({ state: "loading" });
		try {
			const value = await analyticsApi.promoteSemanticVirtualDataset(recordId);
			setPromoteState({ state: "loaded", value });
			toast.success("已生成提升到 dbt 的草案");
		} catch (error) {
			setPromoteState({ state: "error", error });
			toast.error(toMessage(error, "生成提升草案失败"));
		}
	};

	const exportSavedCard = async (format: "csv" | "xlsx" | "docx" | "pdf") => {
		if (isVirtualDatasetMode || !recordId) return;
		setExportingFormat(format);
		try {
			const exported = format === "pdf"
				? await analyticsApi.exportCardPdf(recordId)
				: await analyticsApi.exportCard(recordId, format);
			const url = URL.createObjectURL(exported.blob);
			const anchor = document.createElement("a");
			anchor.href = url;
			anchor.download = exported.filename;
			document.body.appendChild(anchor);
			anchor.click();
			anchor.remove();
			window.setTimeout(() => URL.revokeObjectURL(url), 0);
			toast.success(`已导出 ${exported.filename}`);
		} catch (error) {
			toast.error(toMessage(error, "导出卡片结果失败"));
		} finally {
			setExportingFormat(null);
		}
	};

	const semanticRecord =
		!isVirtualDatasetMode && recordState?.state === "loaded" && "dataset_query" in recordState.value
			? extractSemanticQuery(recordState.value.dataset_query)
			: null;
	const legacyCardDetected =
		!isVirtualDatasetMode &&
		recordId &&
		recordState?.state === "loaded" &&
		"dataset_query" in recordState.value &&
		!semanticRecord;

	return (
		<div className="space-y-4">
			{governedMetrics.length > 0 && (
				<Card size="small" title="公共指标固定版本">
					<Space wrap>
						{governedMetrics.map((item) => (
							<Tag key={item.value}>
								<Link to={`/data-modeling/metrics/atomic?indicatorId=${item.raw.indicatorId}`}>{item.label}</Link>
							</Tag>
						))}
					</Space>
					<p>保存后保持所选版本；升级版本会影响所有复用此卡片的看板。</p>
					{metricTime && (
						<Space wrap>
							<span>时间范围（{String(metricTime.timezone)}）</span>
							<Input
								aria-label="分析起始时刻"
								placeholder="2026-01-01T00:00:00+08:00"
								value={timeRange?.start || ""}
								onChange={(e) =>
									setTimeRange({
										fieldRef: String(metricTime.fieldRef),
										timezone: String(metricTime.timezone),
										start: e.target.value,
										endExclusive: timeRange?.endExclusive || "",
									})
								}
							/>
							<Input
								aria-label="分析截止时刻（不含）"
								placeholder="2027-01-01T00:00:00+08:00"
								value={timeRange?.endExclusive || ""}
								onChange={(e) =>
									setTimeRange({
										fieldRef: String(metricTime.fieldRef),
										timezone: String(metricTime.timezone),
										start: timeRange?.start || "",
										endExclusive: e.target.value,
									})
								}
							/>
						</Space>
					)}
				</Card>
			)}
			<Breadcrumb
				items={[
					{ title: <Link to="/bi">BI</Link> },
					{
						title: isVirtualDatasetMode ? (
							<Link to="/bi/virtual-datasets">虚拟数据集</Link>
						) : (
							<Link to="/bi/explore">语义探索</Link>
						),
					},
					{
						title: isVirtualDatasetMode
							? recordId
								? `VDS #${recordId}`
								: "新建虚拟数据集"
							: recordId
								? `Card #${recordId}`
								: "新建卡片",
					},
				]}
			/>

			<PageHeader
				title={
					isVirtualDatasetMode
						? recordId
							? "编辑虚拟数据集"
							: "新建虚拟数据集"
						: recordId
							? "编辑语义卡片"
							: "新建语义卡片"
				}
				actions={
					<Space wrap>
						{!isVirtualDatasetMode && (
							<Button onClick={() => setVdsModalOpen(true)} disabled={!canModel || noSemanticModels}>
								保存为 VDS
							</Button>
						)}
						{isVirtualDatasetMode && (
							<Button loading={savingVds} onClick={saveVirtualDataset} disabled={!canModel || noSemanticModels}>
								保存 VDS
							</Button>
						)}
						{isVirtualDatasetMode && recordId && canPromote && (
							<Button onClick={promoteVirtualDataset}>提升到 dbt</Button>
						)}
						{!isVirtualDatasetMode && (
							<Button type="primary" loading={saving} onClick={saveCard} disabled={!canModel || noSemanticModels}>
								保存卡片
							</Button>
						)}
					</Space>
				}
			/>

			{!canModel && (
				<Alert
					type="warning"
					showIcon
					message="当前账号没有建模权限"
					description="当前账号未分配语义探索、分析卡片或虚拟数据集相关菜单；只要所在角色具备对应菜单入口，就可以创建和编辑语义卡片。"
				/>
			)}

			{metaState.state === "loading" && (
				<div className="loading-container" style={{ padding: 48 }}>
					<Spin size="large" />
				</div>
			)}
			{metaState.state === "error" && <ErrorNotice locale={locale} error={metaState.error} />}
			{recordState?.state === "error" && <ErrorNotice locale={locale} error={recordState.error} />}

			{legacyCardDetected && (
				<Alert
					type="info"
					showIcon
					message="这张卡片仍然使用旧 SQL / Notebook 编辑器"
					description={<Link to={`/bi/questions/${encodeURIComponent(String(recordId))}/edit`}>跳回旧版编辑器</Link>}
				/>
			)}

			{metaState.state === "loaded" && !legacyCardDetected && noSemanticModels && <SemanticModelingEmptyState />}

			{metaState.state === "loaded" && !legacyCardDetected && !noSemanticModels && (
				<>
					<div className="grid gap-4 xl:grid-cols-[300px_minmax(0,1fr)_340px]">
						<Space direction="vertical" size={16} style={{ width: "100%" }}>
							<Card
								title="基础设置"
								extra={baseModel ? <Tag color="blue">{baseModel.security_level || "INTERNAL"}</Tag> : null}
							>
								<Space direction="vertical" size={12} style={{ width: "100%" }}>
									<div>
										<div className="mb-1 text-xs text-secondary">名称</div>
										<Input
											value={name}
											onChange={(event) => setName(event.target.value)}
											placeholder={isVirtualDatasetMode ? "输入虚拟数据集名称" : "输入卡片名称"}
										/>
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">描述</div>
										<Input.TextArea
											value={description}
											onChange={(event) => setDescription(event.target.value)}
											autoSize={{ minRows: 2, maxRows: 4 }}
										/>
									</div>
									{!isVirtualDatasetMode && collectionsState.state === "loaded" && (
										<div>
											<div className="mb-1 text-xs text-secondary">集合</div>
											<Select
												allowClear
												style={{ width: "100%" }}
												value={collectionId ?? undefined}
												onChange={(value) => setCollectionId(typeof value === "number" ? value : null)}
												options={collectionsState.value
													.filter((item) => item.id !== "root")
													.map((item) => ({
														value: item.id,
														label: item.name || `集合 ${item.id}`,
													}))}
											/>
										</div>
									)}
									<div>
										<div className="mb-1 text-xs text-secondary">基础模型</div>
										<Select
											showSearch
											optionFilterProp="label"
											style={{ width: "100%" }}
											value={baseModelId || undefined}
											onChange={(value) => {
												setBaseModelId(String(value));
												setSelectedJoinTargets([]);
											}}
											options={models.map((model) => ({
												value: readId(model.id),
												label: `${model.label || model.id} · ${model.subject_area || "未分域"}`,
											}))}
										/>
									</div>
									{baseModel && (
										<Alert
											type="info"
											showIcon
											message={`${baseModel.label || baseModel.id} · ${baseModel.subject_area || "未分域"}`}
											description={
												baseModel.description ||
												`粒度：${baseModel.grain || "未声明"}，底表：${baseModel.schema_name || "public"}.${baseModel.table_name || baseModel.id}`
											}
										/>
									)}
								</Space>
							</Card>

							<Card title="指标树与维度树" extra={<Tag>{selectedModelIds.length} 个模型</Tag>}>
								<SemanticFieldExplorer
									models={models}
									baseModelId={baseModelId}
									selectedModelIds={selectedModelIds}
									selectedMeasures={selectedMeasures}
									selectedDimensions={selectedDimensions}
									canEdit={canModel}
									onToggleMeasure={toggleMeasure}
									onToggleDimension={toggleDimension}
								/>
							</Card>
						</Space>

						<Space direction="vertical" size={16} style={{ width: "100%" }}>
							<Card
								title="模型画布"
								extra={
									selectedJoinTargets.length > 0 ? <Tag color="green">{selectedJoinTargets.length} 条 Join</Tag> : null
								}
							>
								<SemanticModelCanvas
									models={models}
									baseModelId={baseModelId}
									selectedJoinTargets={selectedJoinTargets}
									canEdit={canModel}
									onToggleJoin={toggleJoinTarget}
								/>
							</Card>

							<Card
								title="查询预览"
								extra={
									<Space>
										<Button onClick={previewSql} disabled={noSemanticModels}>
											预览 SQL
										</Button>
										<Button type="primary" onClick={runQuery} disabled={noSemanticModels}>
											运行查询
										</Button>
									</Space>
								}
							>
								{previewState?.state === "error" && <ErrorNotice locale={locale} error={previewState.error} />}
								{previewState?.state === "loading" && <Spin />}
								<Input.TextArea
									readOnly
									autoSize={{ minRows: 10, maxRows: 18 }}
									value={
										previewState?.state === "loaded"
											? String(previewState.value.meta?.sql_preview ?? "")
											: queryState?.state === "loaded"
												? String(queryState.value.meta?.sql_preview ?? "")
												: ""
									}
									placeholder="点击“预览 SQL”后在这里查看编译结果"
								/>
								{(previewState?.state === "loaded" || queryState?.state === "loaded") && (
									<div className="mt-3 flex flex-wrap gap-2">
										{(previewState?.state === "loaded"
											? previewState.value.meta?.security_applied
											: queryState?.state === "loaded"
												? queryState.value.meta?.security_applied
												: []
										)?.map((item) => (
											<Tag key={item} color="processing">
												{item}
											</Tag>
										))}
										{(previewState?.state === "loaded"
											? previewState.value.meta?.warnings
											: queryState?.state === "loaded"
												? queryState.value.meta?.warnings
												: []
										)?.map((item) => (
											<Tag key={item} color="warning">
												{item}
											</Tag>
										))}
									</div>
								)}
							</Card>

							<Card
								title="结果渲染"
								extra={
									<Space wrap size="small">
										{queryState?.state === "loaded" ? (
											<Tag color="green">{queryState.value.meta?.row_count ?? 0} 行</Tag>
										) : null}
										{!isVirtualDatasetMode && recordId ? (
											<>
												<Button
													size="small"
													loading={exportingFormat === "csv"}
													disabled={exportingFormat !== null}
													onClick={() => void exportSavedCard("csv")}
												>
													导出 CSV
												</Button>
												<Button
													size="small"
													loading={exportingFormat === "xlsx"}
													disabled={exportingFormat !== null}
													onClick={() => void exportSavedCard("xlsx")}
												>
													导出 Excel
												</Button>
												<Button
													size="small"
													loading={exportingFormat === "docx"}
													disabled={exportingFormat !== null}
													onClick={() => void exportSavedCard("docx")}
												>
													导出 Word
												</Button>
												<Button
													size="small"
													loading={exportingFormat === "pdf"}
													disabled={exportingFormat !== null}
													onClick={() => void exportSavedCard("pdf")}
												>
													导出 PDF
												</Button>
											</>
										) : null}
									</Space>
								}
							>
								{queryState?.state === "error" && <ErrorNotice locale={locale} error={queryState.error} />}
								{queryState?.state === "loading" && (
									<div className="loading-container" style={{ padding: 32 }}>
										<Spin size="large" />
									</div>
								)}
								{queryState == null && <Empty description="运行查询后显示结果" />}
								{queryState?.state === "loaded" && currentChartData && (
									<Space direction="vertical" size={16} style={{ width: "100%" }}>
										<ChartRenderer display={displayType} data={currentChartData} />
										<CompactTable
											size="small"
											pagination={resultRows.length > 20 ? { pageSize: 20 } : false}
											columns={resultColumns}
											dataSource={resultRows}
											scroll={{ x: true }}
										/>
									</Space>
								)}
							</Card>

							{promoteState?.state === "loaded" && (
								<Card title="提升草案">
									<Typography.Paragraph>
										<Typography.Text strong>模型名：</Typography.Text>
										{promoteState.value.model_name || "-"}
									</Typography.Paragraph>
									<Typography.Paragraph>
										<Typography.Text strong>SQL：</Typography.Text>
									</Typography.Paragraph>
									<Input.TextArea
										readOnly
										autoSize={{ minRows: 8, maxRows: 16 }}
										value={String(promoteState.value.sql ?? "")}
									/>
									<Typography.Paragraph style={{ marginTop: 12 }}>
										<Typography.Text strong>schema.yml：</Typography.Text>
									</Typography.Paragraph>
									<Input.TextArea
										readOnly
										autoSize={{ minRows: 8, maxRows: 16 }}
										value={String(promoteState.value.schema_yml ?? "")}
									/>
								</Card>
							)}
							{promoteState?.state === "error" && <ErrorNotice locale={locale} error={promoteState.error} />}
						</Space>

						<Space direction="vertical" size={16} style={{ width: "100%" }}>
							<Card title="属性面板">
								<Space direction="vertical" size={16} style={{ width: "100%" }}>
									<div>
										<div className="mb-1 text-xs text-secondary">图形</div>
										<Select
											style={{ width: "100%" }}
											value={displayType}
											onChange={(value) => setDisplayType(value)}
											options={DISPLAY_OPTIONS}
										/>
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">已选指标</div>
										{selectedMeasures.length > 0 ? (
											<Space wrap>
												{selectedMeasures.map((measureId) => (
													<Tag
														key={measureId}
														color="processing"
														closable={canModel}
														onClose={(event) => {
															event.preventDefault();
															toggleMeasure(measureId);
														}}
													>
														{metricOptionMap.get(measureId)?.label ?? measureId}
													</Tag>
												))}
											</Space>
										) : (
											<Typography.Text type="secondary">从左侧指标树选择需要聚合的字段</Typography.Text>
										)}
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">已选维度</div>
										{selectedDimensions.length > 0 ? (
											<Space wrap>
												{selectedDimensions.map((dimensionId) => (
													<Tag
														key={dimensionId}
														color="geekblue"
														closable={canModel}
														onClose={(event) => {
															event.preventDefault();
															toggleDimension(dimensionId);
														}}
													>
														{dimensionOptionMap.get(dimensionId)?.label ?? dimensionId}
													</Tag>
												))}
											</Space>
										) : (
											<Typography.Text type="secondary">从左侧维度树选择切片字段</Typography.Text>
										)}
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">筛选器</div>
										<Space direction="vertical" style={{ width: "100%" }}>
											{filters.map((item, index) => (
												<Space key={`${item.field}-${index}`} style={{ width: "100%" }} align="start">
													<Select
														showSearch
														style={{ width: 160 }}
														value={item.field || undefined}
														onChange={(value) =>
															setFilters((current) =>
																current.map((row, rowIndex) =>
																	rowIndex === index ? { ...row, field: String(value) } : row,
																),
															)
														}
														options={fieldFilterOptions}
													/>
													<Select
														style={{ width: 90 }}
														value={item.op}
														onChange={(value) =>
															setFilters((current) =>
																current.map((row, rowIndex) =>
																	rowIndex === index ? { ...row, op: String(value) } : row,
																),
															)
														}
														options={FILTER_OP_OPTIONS}
													/>
													<Input
														style={{ flex: 1 }}
														value={item.value}
														onChange={(event) =>
															setFilters((current) =>
																current.map((row, rowIndex) =>
																	rowIndex === index ? { ...row, value: event.target.value } : row,
																),
															)
														}
														placeholder={item.op === "in" ? "多个值用逗号分隔" : "输入筛选值"}
													/>
													<Button
														danger
														onClick={() => setFilters((current) => current.filter((_, rowIndex) => rowIndex !== index))}
													>
														删除
													</Button>
												</Space>
											))}
											<Button onClick={() => setFilters((current) => [...current, { field: "", op: "=", value: "" }])}>
												新增筛选
											</Button>
										</Space>
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">派生指标</div>
										<Space direction="vertical" style={{ width: "100%" }}>
											{derivedMetrics.map((item, index) => (
												<Card key={item.id} size="small">
													<Space direction="vertical" style={{ width: "100%" }}>
														<Input
															value={item.label}
															onChange={(event) =>
																setDerivedMetrics((current) =>
																	current.map((row, rowIndex) =>
																		rowIndex === index ? { ...row, label: event.target.value } : row,
																	),
																)
															}
															placeholder="指标名称"
														/>
														<Input.TextArea
															autoSize={{ minRows: 2, maxRows: 4 }}
															value={item.expression}
															onChange={(event) =>
																setDerivedMetrics((current) =>
																	current.map((row, rowIndex) =>
																		rowIndex === index ? { ...row, expression: event.target.value } : row,
																	),
																)
															}
															placeholder="例如: [ads_sales_daily.revenue] / [ads_sales_daily.order_count]"
														/>
														<Button
															danger
															onClick={() =>
																setDerivedMetrics((current) => current.filter((_, rowIndex) => rowIndex !== index))
															}
														>
															删除派生指标
														</Button>
													</Space>
												</Card>
											))}
											<Button
												onClick={() =>
													setDerivedMetrics((current) => [
														...current,
														{
															id: `derived_${current.length + 1}`,
															label: `派生指标 ${current.length + 1}`,
															expression: "",
														},
													])
												}
											>
												新增派生指标
											</Button>
										</Space>
									</div>
									<div>
										<div className="mb-1 text-xs text-secondary">结果限制</div>
										<Input
											type="number"
											min={1}
											max={5000}
											value={limit}
											onChange={(event) => setLimit(Number.parseInt(event.target.value || "200", 10) || 200)}
										/>
									</div>
								</Space>
							</Card>
						</Space>
					</div>

					<Modal
						open={vdsModalOpen}
						title="保存为虚拟数据集"
						onCancel={() => setVdsModalOpen(false)}
						onOk={saveVirtualDataset}
						confirmLoading={savingVds}
					>
						<Space direction="vertical" style={{ width: "100%" }}>
							<Input value={name} onChange={(event) => setName(event.target.value)} placeholder="虚拟数据集名称" />
							<Input.TextArea
								value={description}
								onChange={(event) => setDescription(event.target.value)}
								autoSize={{ minRows: 2, maxRows: 4 }}
							/>
						</Space>
					</Modal>
				</>
			)}
		</div>
	);
}
