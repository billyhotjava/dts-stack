import type { IngestionTaskDTO, ManagedApiConnectionTestRequestDTO, ManagedFileUploadResult } from "@/api/ingestion";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import {
	buildManagedFileAdmissionFields,
	buildManagedFileSourceConfig,
	extractFileLandingFromTask,
	extractManagedFileFromTask,
} from "./accessManagedFile";
import type {
	AccessKind,
	AccessPlanApiResourceDTO,
	AccessPlanApiSourceConfigDTO,
	AccessPlanCreateRequest,
	AccessPlanFormValues,
	AccessPlanPayloadContext,
} from "./accessPlan.types";
import { extractOdsTemplateRef } from "./accessTargetSummary";
import type { RealtimeTaskDefaults } from "./multiSourceIngestionApi";
import {
	FILE_APPEND_RECREATE_CONFLICT,
	type FileLandingSpec,
	validateFileTargetColumns,
} from "./shared/fileTargetSchemaMapping";
import {
	applyPrefixToTables,
	applyReaderTypeToConfig,
	buildApiOdsTableName,
	buildApiReaderConfig,
	buildFileTableBaseName,
	buildReaderConfig,
	buildSyncConfigFromValues,
	buildSyncScheduleSpec,
	buildSyncScheduleText,
	checkedOpmBodySignature,
	mapTaskToForm,
	normalizeIdentifier,
	normalizeTableName,
	normalizeText,
	resolveFileTypeFromName,
	resolveReaderTypeFromDataSource,
} from "./shared/ingestionFormHelpers";
import { parseTableEntries } from "./shared/transformTableSelection.helpers";

const FILE_READER_TYPES = new Set([
	"txtfilereader",
	"excelreader",
	"jsonfilereader",
	"logfilereader",
	"jsonreader",
	"logreader",
	"csv",
	"excel",
	"json",
	"log",
	"file",
]);
const KAFKA_SOURCE_TYPES = new Set(["kafka", "mq", "mq_kafka", "kafka_stream", "kafkareader"]);

export const normalizeAccessKind = (value?: string | null): AccessKind => {
	const normalized = normalizeText(value).toLowerCase();
	if (normalized === "api" || normalized === "file" || normalized === "kafka") return normalized;
	if (normalized === "mq" || normalized === "mq_kafka" || normalized === "kafka_stream") return "kafka";
	return "database";
};

export const inferAccessKind = (task: Pick<IngestionTaskDTO, "sourceType" | "sourceConfig">): AccessKind => {
	const sourceType = normalizeText(task.sourceType).toLowerCase();
	const sourceConfig = task.sourceConfig || {};
	const marker = normalizeText(sourceConfig.connectorType || sourceConfig.sourceCategory).toLowerCase();
	if (sourceType === "httpreader" || sourceType === "api" || marker === "api") return "api";
	if (KAFKA_SOURCE_TYPES.has(sourceType) || marker === "kafka") return "kafka";
	if (FILE_READER_TYPES.has(sourceType)) return "file";
	return "database";
};

export const resolveFileSourceType = (file: Pick<ManagedFileUploadResult, "fileType" | "originalName">): string => {
	const resolved = normalizeText(file.fileType || resolveFileTypeFromName(file.originalName)).toLowerCase();
	if (resolved === "json" || resolved === "jsonl" || resolved === "ndjson" || resolved === "jsonfilereader") {
		return "jsonfilereader";
	}
	if (resolved === "log" || resolved === "txt" || resolved === "logfilereader") {
		return "logfilereader";
	}
	return "txtfilereader";
};

const resolveWriterType = (target?: DataSourceSelectionItem | null, fallback?: string) => {
	const marker =
		`${target?.type || ""} ${target?.connectorKey || ""} ${target?.connectorName || ""} ${target?.defaultEngine || ""}`.toLowerCase();
	if (marker.includes("postgres")) return "postgresqlwriter";
	if (marker.includes("mysql") || marker.includes("mariadb")) return "mysqlwriter";
	if (marker.includes("oracle")) return "oraclewriter";
	if (marker.includes("sqlserver") || marker.includes("mssql")) return "sqlserverwriter";
	if (marker.includes("clickhouse")) return "clickhousewriter";
	if (marker.includes("hive")) return "hivewriter";
	if (marker.includes("dameng") || marker.includes("jdbc:dm:")) return "rdbmswriter";
	return normalizeText(fallback) || "postgresqlwriter";
};

const requireText = (value: unknown, message: string) => {
	const normalized = normalizeText(value == null ? undefined : String(value));
	if (!normalized) throw new Error(message);
	return normalized;
};

const isUnknownRecord = (value: unknown): value is Record<string, unknown> =>
	Boolean(value) && typeof value === "object" && !Array.isArray(value);

const SENSITIVE_QUERY_KEY = /pass(?:word|wd)?|secret|token|authorization|credential|api[-_]?key|access[-_]?key/i;

export const requireSafeApiResourcePath = (value: unknown) => {
	const path = requireText(value, "缺少 API 资源路径");
	if (!path.startsWith("/") || path.startsWith("//") || path.includes("#") || path.includes("://")) {
		throw new Error("API 资源路径必须是站内相对路径");
	}
	let parsed: URL;
	try {
		parsed = new URL(path, "https://dts.invalid");
	} catch {
		throw new Error("API 资源路径格式无效");
	}
	for (const key of parsed.searchParams.keys()) {
		if (SENSITIVE_QUERY_KEY.test(key)) {
			throw new Error("API 资源路径不能包含凭据参数，请在托管连接中配置认证信息");
		}
	}
	return `${parsed.pathname}${parsed.search}`;
};

const requireApiResource = (value: unknown): AccessPlanApiResourceDTO => {
	if (!isUnknownRecord(value)) throw new Error("API 资源配置无效");
	return {
		...value,
		resourceId: requireText(value.resourceId, "缺少 API 资源标识"),
		path: requireSafeApiResourcePath(value.path),
		method: requireText(value.method, "缺少 API 请求方法"),
		targetTable: requireText(value.targetTable, "缺少 API 目标表"),
	};
};

const buildDestination = (context: AccessPlanPayloadContext) => {
	const targetDataSourceId = requireText(context.values.targetDataSourceId, "请选择目标数据源");
	if (!context.defaultDestination?.available) throw new Error("平台默认数据湖不可用");
	if (!context.defaultDestination.writerTypeReady || !context.defaultDestination.writerConfigReady) {
		throw new Error("平台默认数据湖配置不完整");
	}
	const odsTemplateRef = context.values.odsTemplateRef;
	return {
		usePlatformDefault: true as const,
		type: resolveWriterType(context.selectedTarget, context.defaultDestination.writerType),
		config: {
			targetDataSourceId,
			...(odsTemplateRef
				? {
						odsTemplateRef: {
							templateId: odsTemplateRef.templateId,
							templateCode: odsTemplateRef.templateCode,
							tableName: odsTemplateRef.tableName,
							revision: odsTemplateRef.revision,
						},
					}
				: {}),
		},
	};
};

const buildApiPagination = (values: AccessPlanFormValues) => {
	const pageParam = normalizeText(values.apiPageParam);
	const sizeParam = normalizeText(values.apiSizeParam);
	const opmBudgetQuery =
		values.apiMethod === "POST" && normalizeText(values.apiResourcePath) === "/nccloud/api/pim/bi/queryData";
	// The wizard pre-fills a page size. This endpoint needs confirmed parameter names before enabling pagination.
	if (!pageParam && !sizeParam && (opmBudgetQuery || values.apiLandingWriteMode === "replace_snapshot" || !values.apiPageSize)) {
		return undefined;
	}
	return {
		type: "page" as const,
		pageParam: pageParam || "page",
		sizeParam: sizeParam || "pageSize",
		pageSize: Number(values.apiPageSize) > 0 ? Number(values.apiPageSize) : 100,
	};
};

const buildApiResponsePolicy = (values: AccessPlanFormValues) => {
	const policy = values.apiResponsePolicy;
	const successPath = normalizeText(policy?.successPath);
	const successValue = normalizeText(policy?.successValue);
	const codePath = normalizeText(policy?.codePath);
	const successCode = normalizeText(policy?.successCode);
	const totalPath = normalizeText(policy?.totalPath);
	if (Boolean(successPath) !== Boolean(successValue) || Boolean(codePath) !== Boolean(successCode)) {
		throw new Error("请同时填写响应字段路径和对应的成功值");
	}
	if (values.apiLandingWriteMode === "replace_snapshot"
		&& (!successPath || !codePath || !totalPath || !normalizeText(values.apiRecordPath))) {
		throw new Error("快照替换需要填写业务成功条件、记录路径和记录总数路径");
	}
	if (!successPath && !codePath && !totalPath) return undefined;
	const expectedSuccess = successValue === "true" ? true : successValue === "false" ? false : successValue;
	return {
		...(successPath ? { successPath, successValue: expectedSuccess } : {}),
		...(codePath ? { codePath, successCode } : {}),
		...(totalPath ? { totalPath } : {}),
	};
};

export const buildAccessPlanApiSourceConfig = (values: AccessPlanFormValues): AccessPlanApiSourceConfigDTO => {
	const replaceSnapshot = values.apiLandingWriteMode === "replace_snapshot";
	const pagination = buildApiPagination(values);
	const cursorField = normalizeText(values.apiCursorField);
	if (values.syncMode === "incremental" && !cursorField) {
		throw new Error("API 增量采集需要配置响应游标字段");
	}
	if (replaceSnapshot && values.syncMode === "incremental") {
		throw new Error("快照替换仅支持全量采集");
	}
	const responsePolicy = buildApiResponsePolicy(values);
	const cursorType: "datetime" | "numeric" | "field" =
		values.apiCursorType === "datetime" || values.apiCursorType === "numeric" ? values.apiCursorType : "field";
	const cursorInitialValue = normalizeText(values.apiCursorInitialValue);
	const cursorLookbackSeconds =
		cursorType === "datetime" &&
		typeof values.apiCursorLookbackSeconds === "number" &&
		Number.isFinite(values.apiCursorLookbackSeconds) &&
		values.apiCursorLookbackSeconds >= 0
			? Math.min(2_592_000, Math.floor(values.apiCursorLookbackSeconds))
			: undefined;
	const cursor =
		values.syncMode === "incremental"
			? {
					type: cursorType,
					field: cursorField,
					injectInto: "query",
					parameterName: normalizeText(values.apiCursorParam) || cursorField,
					...(cursorInitialValue ? { initialValue: cursorInitialValue } : {}),
					...(cursorLookbackSeconds !== undefined ? { lookbackSeconds: cursorLookbackSeconds } : {}),
				}
			: undefined;
	const rawConfig: unknown = buildApiReaderConfig({
		...values,
		apiPaginationJson: pagination ? JSON.stringify(pagination) : undefined,
		apiCursorJson: cursor ? JSON.stringify(cursor) : undefined,
	});
	if (!isUnknownRecord(rawConfig)) throw new Error("API 来源配置无效");
	const resource = requireApiResource(rawConfig.resource);
	if (responsePolicy) resource.responsePolicy = responsePolicy;
	if (replaceSnapshot && isUnknownRecord(resource.landing)) {
		resource.landing = {
			...resource.landing,
			writeMode: "replace_snapshot",
			allowEmptySnapshot: values.apiAllowEmptySnapshot === true,
		};
	} else if (values.apiLandingWriteMode === "upsert" && isUnknownRecord(resource.landing)) {
		const keys = normalizeText(values.businessKeyFields)
			.split(/[,;]+/)
			.map((item) => item.trim())
			.filter(Boolean);
		if (!keys.length) {
			throw new Error("Upsert 写入方式需要填写业务主键字段");
		}
		resource.landing = {
			...resource.landing,
			writeMode: "upsert",
			businessKeyFields: keys,
		};
	}
	return {
		...rawConfig,
		readerType: requireText(rawConfig.readerType, "缺少 API Reader 类型"),
		connectorType: "api",
		sourceCategory: "api",
		resource,
		resources: [resource],
	};
};

export const buildManagedApiConnectionTestRequest = (
	values: AccessPlanFormValues,
): ManagedApiConnectionTestRequestDTO => {
	const rawMethod = normalizeText(values.apiMethod).toUpperCase() || "GET";
	if (rawMethod !== "GET" && rawMethod !== "POST") {
		throw new Error("样本预览仅支持 GET 或 POST 请求");
	}
	const replaceSnapshot = values.apiLandingWriteMode === "replace_snapshot";
	const pagination = buildApiPagination(values);
	if (replaceSnapshot && values.syncMode === "incremental") {
		throw new Error("快照替换仅支持全量采集");
	}
	const responsePolicy = buildApiResponsePolicy(values);
	const rawBody = values.apiBodyTemplateJson;
	const bodyTemplate =
		rawMethod === "POST" && typeof rawBody === "string" && normalizeText(rawBody) ? rawBody : undefined;
	const opmBodySignature = checkedOpmBodySignature(values);
	return {
		dataSourceId: requireText(values.sourceDataSourceId, "请选择 API 连接"),
		resource: {
			path: requireSafeApiResourcePath(values.apiResourcePath),
			method: rawMethod,
			resourceId: normalizeText(values.apiResourceId) || undefined,
			displayName: normalizeText(values.apiResourceDisplayName) || undefined,
			recordPath: normalizeText(values.apiRecordPath) || undefined,
			...(opmBodySignature ? { opmBodySignature } : {}),
			...(replaceSnapshot
				? { landing: { writeMode: "replace_snapshot", allowEmptySnapshot: values.apiAllowEmptySnapshot === true } }
				: {}),
			...(pagination ? { pagination } : {}),
			...(bodyTemplate !== undefined ? { bodyTemplate } : {}),
			...(responsePolicy ? { responsePolicy } : {}),
		},
	};
};

const buildSync = (values: AccessPlanFormValues, kind: AccessKind) => {
	const incremental = kind === "database" && values.syncMode === "incremental";
	if (incremental && !normalizeText(values.incrementalColumn)) {
		throw new Error("数据库增量采集需要配置增量列");
	}
	const config = incremental ? buildSyncConfigFromValues(values, false) : undefined;
	if (incremental && (!values.incrementalStrategy || !values.incrementalSourceContractConfirmed))
		throw new Error("请选择增量策略并确认源数据条件");
	const keys = (values.incrementalKeyColumns || "")
		.split(",")
		.map((key) => key.trim())
		.filter(Boolean);
	if (incremental && values.incrementalStrategy === "bounded_replay") {
		if (!keys.length || keys.some((key) => !/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)))
			throw new Error("请填写源表真实主键字段，多个字段用逗号分隔");
		if (values.incrementalType === "number" ? !values.replayNumericLookback : !values.replayLookbackSeconds)
			throw new Error("请填写回看范围");
	}
	return {
		mode: kind === "file" ? "full_refresh" : values.syncMode || "full_refresh",
		schedule: buildSyncScheduleSpec(values),
		prefix: normalizeText(values.syncPrefix) || undefined,
		...(incremental
			? {
					incrementalColumn: config?.incrementalColumn,
					incrementalType: config?.incrementalType,
					sourceTimeZone: normalizeText(values.sourceTimeZone) || undefined,
					incrementalPolicy: {
						strategy: values.incrementalStrategy,
						sourceContractConfirmed: values.incrementalSourceContractConfirmed === true,
						...(values.incrementalStrategy === "bounded_replay"
							? {
									keyColumns: keys,
									...(values.incrementalType === "number"
										? { numericLookback: values.replayNumericLookback }
										: { lookbackSeconds: values.replayLookbackSeconds }),
								}
							: {}),
					},
					initialWatermark: config?.initialWatermark,
				}
			: {}),
	};
};

const buildDatabaseRequest = (context: AccessPlanPayloadContext): AccessPlanCreateRequest => {
	const { values } = context;
	const sourceDataSourceId = requireText(values.sourceDataSourceId, "请选择数据库连接");
	const selectedTables = values.selectedTables.map(normalizeText).filter(Boolean);
	if (values.tableSelectionMode === "manual" && !selectedTables.length) throw new Error("请选择需要接入的表");
	if (selectedTables.length > 1000) throw new Error("单个任务最多接入 1000 张表，请分批配置");
	const targetNames = selectedTables.map((table) => (table.split(".").pop() || table).toLowerCase());
	if (new Set(targetNames).size !== targetNames.length) {
		throw new Error("目标表名称重复或未确定，请调整表映射或分开接入");
	}
	const readerType =
		normalizeText(values.readerType) || resolveReaderTypeFromDataSource(context.selectedSource) || "rdbmsreader";
	const readerConfig = buildReaderConfig({
		readerTables: values.tableSelectionMode === "manual" ? selectedTables.join("\n") : "",
		readerColumns: "*",
		sourceSystem: values.sourceSystem,
	});
	applyReaderTypeToConfig(readerConfig, readerType);
	return {
		name: requireText(values.name, "请输入任务名称"),
		description: normalizeText(values.description) || undefined,
		owner: context.owner,
		source: { dataSourceId: sourceDataSourceId, type: readerType, config: readerConfig },
		destination: buildDestination(context),
		sync: buildSync(values, "database"),
		streams: {
			selection: values.tableSelectionMode,
			include: values.tableSelectionMode === "manual" ? selectedTables : undefined,
			schema: normalizeText(values.readerSchema) || undefined,
			tablePattern: normalizeText(values.readerTablePattern) || undefined,
		},
		airflow: { enabled: values.airflowEnabled },
		runNow: false,
		draft: true,
	};
};

const buildApiRequest = (context: AccessPlanPayloadContext): AccessPlanCreateRequest => {
	const { values } = context;
	const sourceDataSourceId = requireText(values.sourceDataSourceId, "请选择 API 连接");
	const config = buildAccessPlanApiSourceConfig(values);
	const resource = config.resource;
	return {
		name: requireText(values.name, "请输入任务名称"),
		description: normalizeText(values.description) || undefined,
		owner: context.owner,
		source: { dataSourceId: sourceDataSourceId, type: "httpreader", config },
		destination: buildDestination(context),
		sync: buildSync(values, "api"),
		streams: { selection: "manual", include: [resource.resourceId] },
		airflow: { enabled: values.airflowEnabled },
		runNow: false,
		draft: true,
	};
};

export const resolveApiTargetTable = (values: Pick<AccessPlanFormValues, "apiTargetTable" | "sourceSystem" | "apiResourceId" | "apiResourcePath">) => {
	const explicit = normalizeText(values.apiTargetTable);
	if (explicit) {
		const normalized = normalizeTableName(explicit);
		if (!normalized) throw new Error("目标表名格式不合法");
		return normalized;
	}
	const path = normalizeText(values.apiResourcePath);
	const resourceId =
		normalizeText(values.apiResourceId) ||
		normalizeIdentifier(path.replace(/^\//, "").replace(/[?#].*$/, "")) ||
		"api_resource";
	return buildApiOdsTableName(normalizeText(values.sourceSystem), resourceId);
};

export const resolveFileTable = (values: AccessPlanFormValues, file: ManagedFileUploadResult) => {
	const normalizeQualifiedTableName = (value: unknown) => {
		const text = normalizeText(value == null ? undefined : String(value));
		if (!text) return "";
		const parts = text.split(".");
		if (parts.length > 2 || parts.some((part) => normalizeTableName(part) !== part)) return "";
		return parts.join(".");
	};
	const requested = normalizeQualifiedTableName(values.fileTargetTable);
	if (normalizeText(values.fileTargetTable) && !requested) throw new Error("目标表名格式不合法");
	const generated = normalizeTableName(`${normalizeText(values.syncPrefix)}${buildFileTableBaseName(file)}`);
	return requested || generated || "ods_file_import";
};

export const resolveAccessPlanInspectTargets = (
	kind: AccessKind,
	values: AccessPlanFormValues,
	options?: { fileUploadResult?: ManagedFileUploadResult | null; discoveredTables?: string[] },
): string[] => {
	if (kind === "file") {
		if (options?.fileUploadResult) {
			return [resolveFileTable(values, options.fileUploadResult)];
		}
		const explicit = normalizeText(values.fileTargetTable);
		return explicit ? [explicit] : [];
	}
	if (kind === "api") {
		return [resolveApiTargetTable(values)];
	}
	const sourceTables =
		values.tableSelectionMode === "manual"
			? (values.selectedTables || []).map(normalizeText).filter(Boolean)
			: (options?.discoveredTables || []).map(normalizeText).filter(Boolean);
	return applyPrefixToTables(sourceTables, values.syncPrefix);
};

const buildFileLandingSpec = (
	values: AccessPlanFormValues,
	file: ManagedFileUploadResult,
	targetTable: string,
): FileLandingSpec => {
	const structureMode = values.fileStructureMode === "reference_existing" ? "reference_existing" : "manual";
	const landingMode = values.fileLandingMode === "recreate_existing" ? "recreate_existing" : "create_new";
	const loadMode =
		values.fileLoadMode === "replace_scope" ? "replace_scope" : values.fileLoadMode === "append" ? "append" : "replace";
	const scoped = loadMode === "replace_scope" || (loadMode === "append" && values.fileScopedAppend === true);
	if (scoped) {
		if (landingMode === "recreate_existing") throw new Error("按范围写入不能重建整张表");
		if (
			!/^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/.test(values.fileScopeCode?.trim() || "") ||
			!/^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/.test(values.filePeriodCode?.trim() || "")
		)
			throw new Error("请填写有效的业务范围和期次编码");
		if (!values.fileScopeConfirmed || values.fileExpectedBatchId === undefined)
			throw new Error("请预览并确认业务范围与期次");
	}
	const referenceTable = normalizeText(values.fileReferenceTable) || undefined;
	const columnIssue = validateFileTargetColumns(file.columns)[0];
	if (columnIssue) throw new Error(columnIssue.message);
	if (structureMode === "reference_existing" && !referenceTable) throw new Error("请选择已有表结构");
	if (loadMode === "append" && landingMode === "recreate_existing") throw new Error(FILE_APPEND_RECREATE_CONFLICT);
	if (landingMode === "recreate_existing") {
		if (!referenceTable || targetTable !== referenceTable) throw new Error("全量重建必须使用已选择的原表名");
		if (!values.fileRecreateConfirmed) throw new Error("请确认全量重建原表");
	}
	return {
		version: 1,
		structureMode,
		landingMode,
		loadMode,
		...(scoped
			? {
					scopeCode: values.fileScopeCode?.trim(),
					periodCode: values.filePeriodCode?.trim(),
					expectedBatchId: values.fileExpectedBatchId,
					expectedObjectId: values.fileExpectedObjectId,
					scopeConfirmed: true,
				}
			: {}),
		referenceDataSourceId: normalizeText(values.targetDataSourceId) || undefined,
		referenceTable,
		targetTable,
		recreateConfirmed: landingMode === "recreate_existing" && values.fileRecreateConfirmed === true,
		columns: file.columns,
	};
};

const buildFileRequest = (context: AccessPlanPayloadContext): AccessPlanCreateRequest => {
	const { values, fileUploadResult } = context;
	if (!fileUploadResult) throw new Error("请先上传并解析文件");
	const table = resolveFileTable(values, fileUploadResult);
	const landing = buildFileLandingSpec(values, fileUploadResult, table);
	const admission = buildManagedFileAdmissionFields(fileUploadResult);
	const destination = buildDestination(context);
	const confirmedTarget = context.confirmedIndependentFileTarget;
	if (
		confirmedTarget &&
		landing.landingMode === "create_new" &&
		landing.loadMode === "replace" &&
		confirmedTarget.targetDataSourceId === destination.config.targetDataSourceId &&
		confirmedTarget.targetTable === table
	) {
		landing.independentSourceConfirmed = true;
	}
	return {
		name: requireText(values.name, "请输入任务名称"),
		description: normalizeText(values.description) || undefined,
		owner: context.owner,
		source: {
			type: resolveFileSourceType(fileUploadResult),
			config: buildManagedFileSourceConfig(fileUploadResult, values.fileAutoId, landing),
		},
		destination: {
			...destination,
			config: { ...destination.config, table: [table] },
		},
		sync: buildSync(values, "file"),
		streams: { selection: "manual", include: [table] },
		airflow: { enabled: values.airflowEnabled },
		runNow: false,
		draft: true,
		classificationSeal: admission.classificationSeal,
		fieldClassifications: admission.fieldClassifications,
	};
};

export const buildAccessPlanCreateRequest = (context: AccessPlanPayloadContext): AccessPlanCreateRequest => {
	const request =
		context.kind === "api"
			? buildApiRequest(context)
			: context.kind === "file"
				? buildFileRequest(context)
				: buildDatabaseRequest(context);
	return request;
};

export const buildAccessPlanUpdateDTO = (
	existing: IngestionTaskDTO,
	context: AccessPlanPayloadContext,
): IngestionTaskDTO => {
	if (!existing.id) throw new Error("编辑任务缺少 ID");
	const previousLanding = context.kind === "file" ? extractFileLandingFromTask(existing) : null;
	const previousConfirmation =
		previousLanding?.independentSourceConfirmed &&
		previousLanding.landingMode === "create_new" &&
		previousLanding.loadMode === "replace"
			? {
					targetDataSourceId: normalizeText(existing.destinationConfig?.targetDataSourceId),
					targetTable: previousLanding.targetTable,
				}
			: undefined;
	const request = buildAccessPlanCreateRequest({
		...context,
		confirmedIndependentFileTarget: context.confirmedIndependentFileTarget ?? previousConfirmation,
	});
	const resource = context.kind === "api" ? requireApiResource(request.source.config.resource) : undefined;
	const sourceTables = request.streams.include || [];
	const targetTables =
		context.kind === "api"
			? [normalizeText(resource?.targetTable) || `ods_api_${sourceTables[0] || "resource"}`]
			: context.kind === "file"
				? sourceTables
				: sourceTables.map((table) => `${normalizeText(context.values.syncPrefix)}${table.split(".").pop() || table}`);
	// API cursors live on the resource; keep governance without JDBC-only options.
	const syncConfig = buildSyncConfigFromValues(
		context.kind === "api" ? { ...context.values, syncMode: "full_refresh" } : context.values,
		context.kind === "file",
	);
	const sourceChanged =
		context.kind !== "file" &&
		normalizeText(existing.sourceDataSourceId) !== normalizeText(request.source.dataSourceId);
	return {
		...existing,
		id: existing.id,
		name: request.name,
		description: request.description,
		// Editing always creates a new draft plan.  A published task must be
		// admitted again before the revised execution configuration can run.
		status: "draft",
		sourceType: request.source.type,
		sourceDataSourceId: context.kind === "file" ? undefined : request.source.dataSourceId,
		sourceConfig: request.source.config,
		destinationType: request.destination.type,
		destinationConfig: request.destination.config,
		syncMode: String(request.sync.mode || "full_refresh"),
		syncSchedule: buildSyncScheduleText(context.values) || "manual",
		syncConfig:
			context.kind === "database" && request.sync.mode === "incremental"
				? {
						...syncConfig,
						incrementalPolicy: request.sync.incrementalPolicy,
						...(request.sync.sourceTimeZone ? { sourceTimeZone: request.sync.sourceTimeZone } : {}),
					}
				: syncConfig,
		syncPrefix: normalizeText(context.values.syncPrefix) || undefined,
		tableMapping: sourceTables.map((source, index) => ({ source, target: targetTables[index] || source })),
		// A seal is bound to its source identity.  Omitting the old evidence on a
		// source switch lets the platform issue evidence for the newly selected
		// managed connection; retaining it would admit the wrong source.
		classificationSeal:
			context.kind === "file" ? request.classificationSeal : sourceChanged ? undefined : existing.classificationSeal,
		fieldClassifications:
			context.kind === "file"
				? request.fieldClassifications
				: sourceChanged
					? undefined
					: existing.fieldClassifications,
		airflowEnabled: context.values.airflowEnabled,
		addaxJobPath: context.kind === "api" ? undefined : existing.addaxJobPath,
		addaxConfig: context.kind === "api" ? undefined : existing.addaxConfig,
		dbtModelSelector: context.kind === "api" ? undefined : existing.dbtModelSelector,
		dbtDagSelector: context.kind === "api" ? undefined : existing.dbtDagSelector,
	};
};

const parseObject = (value?: string): Record<string, unknown> => {
	try {
		const parsed = value ? JSON.parse(value) : null;
		return isUnknownRecord(parsed) ? parsed : {};
	} catch {
		return {};
	}
};

const optionalText = (value: unknown) => normalizeText(typeof value === "string" ? value : undefined) || undefined;

export const toAccessPlanFormValues = (task: IngestionTaskDTO): Partial<AccessPlanFormValues> => {
	const legacy = mapTaskToForm(task);
	const legacyModelTarget = task.destinationConfig?.modelTarget as AccessPlanFormValues["modelTarget"];
	const odsTemplateRef = extractOdsTemplateRef(task) || undefined;
	const fileLanding = extractFileLandingFromTask(task);
	const pagination = parseObject(legacy.apiPaginationJson);
	const cursor = parseObject(legacy.apiCursorJson);
	return {
		...(legacy as Omit<Partial<AccessPlanFormValues>, "tableSelectionMode" | "selectedTables">),
		odsTemplateRef,
		sourceTimeZone: optionalText(task.syncConfig?.sourceTimeZone),
		incrementalStrategy: task.syncConfig?.incrementalPolicy?.strategy,
		incrementalKeyColumns: Array.isArray(task.syncConfig?.incrementalPolicy?.keyColumns)
			? task.syncConfig.incrementalPolicy.keyColumns.join(",")
			: undefined,
		replayLookbackSeconds: task.syncConfig?.incrementalPolicy?.lookbackSeconds,
		replayNumericLookback: task.syncConfig?.incrementalPolicy?.numericLookback,
		incrementalSourceContractConfirmed: false,
		fileAutoId: legacyModelTarget ? false : legacy.fileAutoId,
		tableSelectionMode: legacy.tableSelectionMode === "manual" ? "manual" : "all",
		selectedTables: parseTableEntries(legacy.selectedTables || legacy.readerTables),
		apiTargetTable:
			legacy.apiTargetTable ||
			(legacyModelTarget ? `${legacyModelTarget.schemaName}.${legacyModelTarget.tableName}` : undefined),
		apiResponsePolicy: legacy.apiResponsePolicy,
		apiLandingWriteMode: legacy.apiLandingWriteMode,
		businessKeyFields: legacy.businessKeyFields,
		apiAllowEmptySnapshot: legacy.apiAllowEmptySnapshot,
		apiPageParam: optionalText(pagination.pageParam),
		apiSizeParam: optionalText(pagination.sizeParam),
		apiPageSize: Number(pagination.pageSize) > 0 ? Number(pagination.pageSize) : undefined,
		apiCursorField: optionalText(cursor.field),
		apiCursorParam: optionalText(cursor.parameterName),
		apiCursorType: (() => {
			const rawType = optionalText(cursor.type)?.toLowerCase();
			return rawType === "datetime" || rawType === "numeric" || rawType === "field" ? rawType : undefined;
		})(),
		apiCursorLookbackSeconds:
			cursor.lookbackSeconds != null &&
			Number.isFinite(Number(cursor.lookbackSeconds)) &&
			Number(cursor.lookbackSeconds) >= 0
				? Math.floor(Number(cursor.lookbackSeconds))
				: undefined,
		apiCursorInitialValue:
			cursor.initialValue != null ? optionalText(String(cursor.initialValue)) : undefined,
		fileTargetTable:
			fileLanding?.targetTable ||
			(legacyModelTarget ? `${legacyModelTarget.schemaName}.${legacyModelTarget.tableName}` : undefined) ||
			normalizeText(legacy.fileTableName) ||
			undefined,
		fileStructureMode: fileLanding?.structureMode || "manual",
		fileLandingMode: fileLanding?.landingMode || "create_new",
		fileLoadMode: fileLanding?.loadMode || "replace",
		fileScopedAppend: fileLanding?.loadMode === "append" && Boolean(fileLanding.scopeCode),
		fileScopeCode: fileLanding?.scopeCode,
		filePeriodCode: fileLanding?.periodCode,
		fileExpectedBatchId: undefined,
		fileScopeConfirmed: false,
		fileReferenceTable: fileLanding?.referenceTable,
		fileRecreateConfirmed: false,
		fileClassification: extractManagedFileFromTask(task)?.classification || "INTERNAL",
	};
};

export const extractRealtimeTaskDefaults = (task?: IngestionTaskDTO | null): RealtimeTaskDefaults => {
	if (!task) {
		return { mode: "DB_MICRO_BATCH" };
	}
	const kind = inferAccessKind(task);
	const mode = kind === "kafka" ? "KAFKA_STREAM" : "DB_MICRO_BATCH";
	const destTable = Array.isArray(task.destinationConfig?.table)
		? optionalText(task.destinationConfig?.table[0])
		: optionalText(task.destinationConfig?.table);
	const targetTable = optionalText(task.tableMapping?.[0]?.target) || destTable;
	const syncCfg = task.syncConfig;
	const policy = isUnknownRecord(syncCfg?.incrementalPolicy) ? syncCfg.incrementalPolicy : undefined;
	const rawKeys = Array.isArray(policy?.keyColumns)
		? policy.keyColumns.map((item) => normalizeText(typeof item === "string" ? item : String(item ?? ""))).filter(Boolean)
		: [];
	const primaryKeyColumn =
		mode === "KAFKA_STREAM"
			? rawKeys.join(",") || optionalText(syncCfg?.primaryKeyColumn) || undefined
			: (rawKeys.length === 1 ? rawKeys[0] : optionalText(syncCfg?.primaryKeyColumn)) || undefined;
	const rawLookback = policy?.lookbackSeconds ?? syncCfg?.lookbackSeconds;
	const lookbackSeconds =
		rawLookback != null && Number.isFinite(Number(rawLookback)) && Number(rawLookback) >= 0
			? Math.floor(Number(rawLookback))
			: undefined;
	const numericLookback =
		optionalText(typeof policy?.numericLookback === "string" ? policy.numericLookback : policy?.numericLookback != null ? String(policy.numericLookback) : undefined) ||
		optionalText(typeof syncCfg?.numericLookback === "string" ? syncCfg.numericLookback : syncCfg?.numericLookback != null ? String(syncCfg.numericLookback) : undefined);
	return {
		mode,
		targetTable,
		watermarkColumn: optionalText(syncCfg?.incrementalColumn),
		primaryKeyColumn,
		lookbackSeconds,
		numericLookback,
		topic: optionalText(task.sourceConfig?.topic) || optionalText(task.sourceConfig?.topicName),
	};
};
