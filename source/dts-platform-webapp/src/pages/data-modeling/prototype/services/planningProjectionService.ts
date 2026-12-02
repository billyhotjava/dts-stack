import { listDataMarts } from "@/api/dataMartApi";
import type { ModelCurrentProgress } from "@/api/modelCurrentProgress";
import { getModelWorkbenchSummaries } from "@/api/modelDeliveryStatusApi";
import { listModelSpecs } from "@/api/modelSpecApi";
import {
	listIndicatorsForModelingOverview,
	listStandardsForModelingOverview,
} from "@/api/services/modelingOverviewFactService";
import { resolveDirectoryUser } from "@/api/services/userDirectoryService";
import type { Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import { listBusinessProcessesApi } from "@/api/sprint64GovernanceApi";
import { listSubjectDomains } from "@/api/subjectDomainApi";
import { listWarehouseLayers } from "@/api/warehouseLayerApi";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { listPlanningCatalogDomains, type PlanningCatalogDomain } from "./planningCatalogDomainService";
import {
	type HierarchicalSubjectDomainView,
	orderSubjectDomainsHierarchically,
} from "./subjectDomainHierarchyService";

export type SuggestedIngestionAction = {
	actionType: string;
	label: string;
	sourceDataSourceId?: string | null;
	schemaName?: string | null;
	tableName?: string | null;
	targetDataSourceId?: string | null;
	recommendedRoute: string;
};

export type ModelingRequestFailure = {
	kind: "permission" | "request";
	message: string;
	code?: string | null;
	suggestedIngestionAction?: SuggestedIngestionAction | null;
};

export type ModelingOverviewProjection = {
	stats: Array<{ label: string; value: number; meta: string; target: string }>;
	scopeNote?: string;
	recentModels: Array<{
		id: string;
		name: string;
		type: string;
		domain: string;
		version: string;
		progress: ModelCurrentProgress | null;
		updatedAt: string;
	}>;
	delivery: Array<{ label: string; count: number; total: number; percent: number }>;
	tasks: Array<{ id: string; task: string; object: string; stage: string; next: string; target?: string }>;
};

export type PlanningProjectionRow = {
	id: string;
	cells: string[];
	source?: Sprint64BusinessProcess | DataMartView | PlanningCatalogDomain | Record<string, unknown>;
};

export type PlanningProjection = {
	headers: string[];
	rows: PlanningProjectionRow[];
	readOnlyReason: string | null;
};

const SAFE_ERROR_CODE = /^[A-Z][A-Z0-9_]{2,79}$/;
const SAFE_CORRELATION_ID = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/;
const UNSAFE_MESSAGE_CONTROL = /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/;
const SAFE_DEPENDENCY_ID = /^[a-z0-9_]{1,127}(?:\.[a-z0-9_]{1,127})+$/;
const SAFE_DBT_DRAFT_MESSAGE_CODES = new Set([
	"DBT_DRAFT_SCHEMA_INVALID",
	"DBT_DRAFT_MANAGED_DEPENDENCY_IMMUTABLE",
	"DBT_DRAFT_BASE_MODEL_CONFLICT",
	"DBT_DRAFT_VALIDATION_REQUIRED",
]);
const SAFE_INGESTION_ROUTE_PREFIX = "/foundation/data-sources";
const EMBEDDED_INGESTION_ROUTE_PATTERN = /(\/foundation\/data-sources(?:\/access(?:\/new)?)?\?[^\s）)]+)/;

const safeString = (value: unknown, pattern: RegExp): string | null =>
	typeof value === "string" && pattern.test(value.trim()) ? value.trim() : null;

const safeServerMessage = (value: unknown): string | null => {
	if (typeof value !== "string") return null;
	const message = value.trim();
	return message && message.length <= 500 && !UNSAFE_MESSAGE_CONTROL.test(message) ? message : null;
};

const safeIngestionRoute = (value: unknown): string | null => {
	const text = safeServerMessage(value);
	if (!text) return null;
	if (!text.startsWith(SAFE_INGESTION_ROUTE_PREFIX) || text.startsWith("//") || /\s/.test(text)) return null;
	return text;
};

/**
 * Resolves a backend-emitted ingestion route (such as `/foundation/data-sources/access?prefillSourceId=...`)
 * into a live SPA route accepted by the platform router, preserving prefill query params cleanly.
 */
export function resolveSuggestedIngestionNavigationTarget(rawRoute?: string | null): string | null {
	const route = safeIngestionRoute(rawRoute);
	if (!route) return null;
	const queryIndex = route.indexOf("?");
	const pathname = queryIndex >= 0 ? route.slice(0, queryIndex) : route;
	const search = queryIndex >= 0 ? route.slice(queryIndex + 1) : "";
	const params = new URLSearchParams(search);
	if (pathname === "/foundation/data-sources/access" || pathname === "/foundation/data-sources/access/new") {
		if (!params.get("kind")) params.set("kind", "database");
		const nextQuery = params.toString();
		return `/foundation/data-sources/access/new${nextQuery ? `?${nextQuery}` : ""}`;
	}
	if (pathname === "/foundation/data-sources" || pathname === "/foundation/data-sources/database") {
		const nextQuery = params.toString();
		return `${pathname}${nextQuery ? `?${nextQuery}` : ""}`;
	}
	return null;
}

export function extractSuggestedIngestionRouteFromText(text?: string | null): string | null {
	if (typeof text !== "string" || !text.trim()) return null;
	const matched = text.match(EMBEDDED_INGESTION_ROUTE_PATTERN);
	return matched ? safeIngestionRoute(matched[1]) : null;
}

export function extractSuggestedIngestionAction(
	code: string | null,
	payload: unknown,
): SuggestedIngestionAction | null {
	const data = recordValue(payload, "data");
	const nested = recordValue(data, "suggestedIngestionAction") ?? recordValue(payload, "suggestedIngestionAction");
	const recommendedRoute =
		safeIngestionRoute(recordValue(nested, "recommendedRoute")) ??
		safeIngestionRoute(recordValue(data, "recommendedRoute")) ??
		safeIngestionRoute(recordValue(payload, "recommendedRoute"));
	if (!recommendedRoute) return null;
	if (code !== "MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET" && !nested) return null;
	return {
		actionType: safeServerMessage(recordValue(nested, "actionType")) || "INGEST_TO_EXECUTION_TARGET",
		label: safeServerMessage(recordValue(nested, "label")) || "前往数据接入前置入湖 (ODS)",
		sourceDataSourceId:
			safeServerMessage(recordValue(nested, "sourceDataSourceId")) ??
			safeServerMessage(recordValue(data, "sourceDataSourceId")) ??
			safeServerMessage(recordValue(data, "dataSourceId")),
		schemaName: safeServerMessage(recordValue(nested, "schemaName")) ?? safeServerMessage(recordValue(data, "schemaName")),
		tableName: safeServerMessage(recordValue(nested, "tableName")) ?? safeServerMessage(recordValue(data, "tableName")),
		targetDataSourceId:
			safeServerMessage(recordValue(nested, "targetDataSourceId")) ??
			safeServerMessage(recordValue(data, "targetDataSourceId")),
		recommendedRoute,
	};
}

const safeDependencyIds = (value: unknown): string[] => {
	if (!Array.isArray(value)) return [];
	const ids: string[] = [];
	for (const item of value) {
		if (typeof item !== "string") continue;
		const trimmed = item.trim();
		if (!SAFE_DEPENDENCY_ID.test(trimmed)) continue;
		ids.push(trimmed);
		if (ids.length >= 10) break;
	}
	return ids;
};

const dependencyGuidance = (code: string | null, payload: unknown): string | null => {
	if (code !== "DBT_DRAFT_DEPENDENCY_UNDECLARED" && code !== "DBT_DRAFT_DEPENDENCY_MISSING") return null;
	const ids = safeDependencyIds(recordValue(recordValue(payload, "data"), "dependencies"));
	if (ids.length === 0) return null;
	return code === "DBT_DRAFT_DEPENDENCY_UNDECLARED"
		? `SQL 引用了未在模型依赖中声明的对象：${ids.join("、")}`
		: `模型依赖中已声明但 SQL 未使用的对象：${ids.join("、")}`;
};

const recordValue = (value: unknown, key: string): unknown =>
	value && typeof value === "object" ? (value as Record<string, unknown>)[key] : undefined;

const headerValue = (headers: unknown, name: string): unknown => {
	if (!headers || typeof headers !== "object") return undefined;
	const getter = (headers as { get?: (key: string) => unknown }).get;
	if (typeof getter === "function") return getter.call(headers, name);
	const record = headers as Record<string, unknown>;
	return record[name] ?? record[name.toLowerCase()];
};

const arrayPayload = <T>(raw: unknown): T[] => {
	if (Array.isArray(raw)) return raw as T[];
	if (!raw || typeof raw !== "object") return [];
	const record = raw as Record<string, unknown>;
	if (Array.isArray(record.content)) return record.content as T[];
	if (Array.isArray(record.data)) return record.data as T[];
	if (record.data && typeof record.data === "object") {
		const nested = record.data as Record<string, unknown>;
		if (Array.isArray(nested.content)) return nested.content as T[];
	}
	return [];
};

export function normalizeModelingRequestFailure(error: unknown, fallback: string): ModelingRequestFailure {
	const response = (error as { response?: { status?: unknown; data?: unknown; headers?: unknown } } | null)?.response;
	const status = Number(response?.status ?? 0);
	if (status === 401 || status === 403) {
		return { kind: "permission", message: "当前账号无权访问该建模数据，请联系管理员授权。" };
	}
	if (response) {
		const code =
			safeString(recordValue(response.data, "errorCode"), SAFE_ERROR_CODE) ??
			safeString(recordValue(response.data, "code"), SAFE_ERROR_CODE) ??
			safeString(recordValue(response.data, "error"), SAFE_ERROR_CODE);
		const correlationId =
			safeString(recordValue(response.data, "correlationId"), SAFE_CORRELATION_ID) ??
			safeString(recordValue(response.data, "traceId"), SAFE_CORRELATION_ID) ??
			safeString(recordValue(response.data, "requestId"), SAFE_CORRELATION_ID) ??
			safeString(headerValue(response.headers, "x-correlation-id"), SAFE_CORRELATION_ID) ??
			safeString(headerValue(response.headers, "x-request-id"), SAFE_CORRELATION_ID);
		const dependencyDetail = dependencyGuidance(code, response.data);
		const suggestedIngestionAction = extractSuggestedIngestionAction(code, response.data);
		const serverMessage =
			code === "MODEL_LIFECYCLE_GATE_BLOCKED"
				? (() => {
						const blockers = recordValue(recordValue(response.data, "data"), "blockers");
						const messages = Array.isArray(blockers)
							? blockers
									.slice(0, 6)
									.map((blocker) =>
										recordValue(blocker, "code") === "MODEL_SPEC_BUSINESS_PROCESS_REQUIRED"
											? "明细事实模型尚未选择业务过程。请回到“模型设计”选择业务过程并保存模型，再保存加工配置后重试；若无可选项，请先在数仓规划中创建并确认本数据域的业务过程。"
											: safeServerMessage(recordValue(blocker, "message")),
									)
									.filter(Boolean)
							: [];
						return messages.length
							? `模型前置校验未通过：${Array.from(new Set(messages)).join("；")}`
							: "模型前置校验未通过，请查看模型校验中的具体阻断项。";
					})()
				: code === "MODEL_SPEC_SOURCE_BINDING_INVALID"
					? "所选数据来源尚未确认，或来源版本已更新。请在数仓规划中确认来源，再重新选择该来源后保存。"
					: dependencyDetail
						? null
						: code &&
								(code.startsWith("MODEL_") ||
									code.startsWith("IMPLEMENTATION_") ||
									SAFE_DBT_DRAFT_MESSAGE_CODES.has(code))
							? safeServerMessage(recordValue(response.data, "message"))
							: null;
		const evidence = [code ? `错误码 ${code}` : null, correlationId ? `关联 ID ${correlationId}` : null].filter(
			Boolean,
		);
		const summary = serverMessage
			? `${fallback} ${serverMessage}`
			: dependencyDetail
				? `${fallback} ${dependencyDetail}`
				: fallback;
		return {
			kind: "request",
			message: evidence.length ? `${summary}（${evidence.join("；")}）` : summary,
			code,
			...(suggestedIngestionAction ? { suggestedIngestionAction } : {}),
		};
	}
	const detail = error instanceof Error ? error.message.trim() : "";
	return { kind: "request", message: detail || fallback };
}

const modelTypeLabel = (model: ModelSpecView): string =>
	({ SOURCE: "贴源表", DIMENSION: "维度表", FACT: "明细表", SUMMARY: "汇总表", APPLICATION: "应用表" })[
		model.modelType
	];

const LAYER_GROUP_LABEL: Record<string, string> = {
	STAGING: "贴源层",
	COMMON: "公共层",
	APPLICATION: "应用层",
};

const LAYER_MODEL_TYPE_LABEL: Record<string, string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
};

export async function loadModelingOverviewProjection(): Promise<ModelingOverviewProjection> {
	const [catalogDomains, models, standardsRaw, indicatorsRaw] = await Promise.all([
		listPlanningCatalogDomains(),
		listModelSpecs(),
		listStandardsForModelingOverview(),
		listIndicatorsForModelingOverview(),
	]);
	const standards = arrayPayload<Record<string, unknown>>(standardsRaw);
	const indicators = arrayPayload<Record<string, unknown>>(indicatorsRaw);
	const topLevelDomains = catalogDomains.filter((item) => !item.parentId);
	const childDomains = catalogDomains.filter((item) => Boolean(item.parentId));
	const domainLabels = new Map(catalogDomains.map((item) => [item.id, item.name]));
	const reportedCount = (raw: unknown, rows: unknown[]) => {
		const total = recordValue(raw, "totalElements") ?? recordValue(recordValue(raw, "data"), "totalElements");
		return typeof total === "number" && Number.isSafeInteger(total) && total >= rows.length ? total : rows.length;
	};
	const standardsCount = reportedCount(standardsRaw, standards),
		indicatorsCount = reportedCount(indicatorsRaw, indicators);

	const recentSpecs = [...models]
		.filter((model) => Boolean(model.updatedAt))
		.sort((left, right) => right.updatedAt.localeCompare(left.updatedAt))
		.slice(0, 8);
	const summaries = await getModelWorkbenchSummaries(recentSpecs.map((model) => model.id));
	const progressById = new Map(summaries.map((row) => [row.modelSpecId, row.progress]));
	const recentModels = recentSpecs.map((model) => ({
		id: model.id,
		name: model.name,
		type: modelTypeLabel(model),
		domain: model.domainId ? domainLabels.get(model.domainId) || "数据域未在当前目录中" : "未归属",
		version: `r${model.revision}`,
		progress: progressById.get(model.id) || null,
		updatedAt: model.updatedAt,
	}));
	const tasks = models
		.filter((model) => model.status !== "PUBLISHED")
		.slice(0, 8)
		.map((model) => ({
			id: model.id,
			task:
				(!model.domainId
					? "完善数据域："
					: model.modelType === "FACT" && !model.businessProcessId
						? "完善业务过程："
						: "完善并发布模型：") + model.name,
			object: model.name,
			stage: model.status,
			next: "打开模型设计",
			target:
				"/data-modeling/dimensions/workbench?" +
				new URLSearchParams({ modelSpecId: model.id, revision: String(model.revision) }),
		}));
	const publishedModels = models.filter((model) => model.status === "PUBLISHED").length;
	const delivery = [
		{ label: "规划目录", count: catalogDomains.length, total: catalogDomains.length },
		{ label: "数据标准", count: standardsCount, total: standardsCount },
		{ label: "逻辑模型", count: publishedModels, total: models.length },
		{ label: "数据指标", count: indicatorsCount, total: indicatorsCount },
	].map((item) => ({
		...item,
		percent: item.total ? Math.round((item.count / item.total) * 100) : 0,
	}));
	return {
		stats: [
			{
				label: "数据域",
				value: catalogDomains.length,
				meta: childDomains.length
					? `${topLevelDomains.length} 个一级域 · ${childDomains.length} 个子域`
					: `${topLevelDomains.length} 个一级数据域`,
				target: "planning/domains",
			},
			{
				label: "逻辑模型",
				value: models.length,
				meta: `${models.filter((model) => model.status === "PUBLISHED").length} 个已发布`,
				target: "dimensions/workbench",
			},
			{ label: "数据标准", value: standardsCount, meta: "当前有权标准目录", target: "standards/fields" },
			{ label: "数据指标", value: indicatorsCount, meta: "当前有权指标目录", target: "metrics/atomic" },
		],
		scopeNote: "",
		recentModels,
		delivery,
		tasks,
	};
}

/** 数据集市 / 主题域发布状态（DataMartStatus / SubjectDomainStatus）的中文展示（S10DC-172）。 */
export const PLANNING_RELEASE_STATUS_LABEL: Record<string, string> = {
	DRAFT: "草稿",
	CURRENT: "已确认",
	RETIRED: "已退役",
};

const releaseStatusText = (status: unknown) => {
	const key = String(status ?? "")
		.trim()
		.toUpperCase();
	return PLANNING_RELEASE_STATUS_LABEL[key] || (key ? `未知（${key}）` : "—");
};

/**
 * 负责人以人员 ID 保存；台账展示时按人员目录解析为"姓名（账号）"。
 * 目录不可用或人员已不存在时不阻断台账加载，退化为"未识别人员"并保留 ID 片段便于排查。
 */
async function resolveOwnerLabels(ownerIds: string[]): Promise<Map<string, string>> {
	const unique = Array.from(new Set(ownerIds.map((id) => id.trim()).filter(Boolean)));
	const entries = await Promise.all(
		unique.map(async (id): Promise<[string, string]> => {
			try {
				const user = await resolveDirectoryUser(id);
				const name = String(user?.displayName || user?.fullName || "").trim();
				const username = String(user?.username || "").trim();
				if (name && username && name !== username) return [id, `${name}（${username}）`];
				if (name || username) return [id, name || username];
			} catch {
				// 目录查询失败按未识别处理
			}
			return [id, `未识别人员（${id.slice(0, 8)}）`];
		}),
	);
	return new Map(entries);
}

const emptyProjection = (readOnlyReason: string | null = null): PlanningProjection => ({
	headers: [],
	rows: [],
	readOnlyReason,
});

export async function loadPlanningProjection(
	view: string,
	{ includeUncodedDomains = false }: { includeUncodedDomains?: boolean } = {},
): Promise<PlanningProjection> {
	if (view === "spaces") {
		return emptyProjection("暂未配置建模空间。");
	}
	if (view === "business-domains" || view === "domains" || view === "business-categories") {
		const domains = await listPlanningCatalogDomains({ includeUncoded: includeUncodedDomains });
		const names = new Map(domains.map((domain) => [domain.id, domain.name]));
		return {
			...emptyProjection(),
			headers: ["数据域编码", "名称", "上级数据域", "负责人", "说明"],
			rows: domains.map((domain) => ({
				id: domain.id,
				cells: [
					domain.code || "未设置",
					domain.name,
					(domain.parentId && names.get(domain.parentId)) || domain.parentName || domain.parentCode || "—",
					domain.owner || "—",
					domain.description || "—",
				],
				source: domain,
			})),
		};
	}
	if (view === "processes") {
		const domains = await listPlanningCatalogDomains();
		const entries = await Promise.all(
			domains.map(async (domain) => ({ domain, processes: await listBusinessProcessesApi(domain.id) })),
		);
		return {
			...emptyProjection(),
			headers: ["过程编码", "过程名称", "数据域", "状态", "业务定义"],
			rows: entries.flatMap(({ domain, processes }) =>
				processes.map((item) => ({
					id: `${domain.id}:${item.processId}`,
					cells: [
						item.processId,
						item.name,
						domain.name,
						String(item.lifecycleStatus || "ACTIVE").toUpperCase() === "RETIRED"
							? "已停用"
							: item.confirmed
								? "已确认"
								: "未确认",
						item.description || "—",
					],
					source: item,
				})),
			),
		};
	}
	if (view === "layers") {
		const layers = await listWarehouseLayers();
		return {
			...emptyProjection(),
			headers: ["分层编码", "分层名称", "分层归属", "所属系统类型", "模型类型", "加工责任", "命名前缀", "来源"],
			rows: layers.map((item) => ({
				id: item.code,
				cells: [
					item.code,
					item.name,
					LAYER_GROUP_LABEL[item.layerGroup] || item.layerGroup,
					item.systemLayerCode,
					item.modelTypes.map((type) => LAYER_MODEL_TYPE_LABEL[type] || type).join("、") || "—",
					item.responsibility,
					item.namingPrefixes.join("、") || "—",
					item.builtin ? "系统" : "自定义",
				],
				source: item,
			})),
		};
	}
	if (view === "marts") {
		const marts = await listDataMarts({ limit: 100 });
		const domains = await listPlanningCatalogDomains();
		const domainNames = new Map(domains.map((item) => [item.id, item.name]));
		const ownerLabels = await resolveOwnerLabels(marts.map((mart) => String(mart.ownerId || "")));
		return {
			...emptyProjection(),
			headers: ["集市编码", "集市名称", "关联数据域", "负责人", "状态"],
			rows: marts.map((mart) => ({
				id: mart.id,
				cells: [
					mart.code,
					mart.name,
					mart.businessCategoryIds.map((id) => domainNames.get(id) || id).join("、") || "—",
					mart.ownerId ? ownerLabels.get(String(mart.ownerId).trim()) || "—" : "—",
					releaseStatusText(mart.status),
				],
				source: mart,
			})),
		};
	}
	if (view === "subjects") {
		const [subjects, marts] = await Promise.all([listSubjectDomains({ limit: 100 }), listDataMarts({ limit: 100 })]);
		const martNames = new Map(marts.map((mart) => [mart.id, mart.name]));
		const ordered = orderSubjectDomainsHierarchically(subjects as HierarchicalSubjectDomainView[]);
		return {
			...emptyProjection(),
			headers: ["主题域编码", "主题域名称", "数据集市", "用途说明", "状态"],
			rows: ordered.map(({ item }) => ({
				id: item.id,
				cells: [
					item.code,
					item.name,
					martNames.get(item.martId) || item.martId,
					item.purpose || "—",
					releaseStatusText(item.status),
				],
				source: item,
			})),
		};
	}
	return emptyProjection("当前目录暂无可展示记录。");
}
