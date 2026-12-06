import type {
	ApiConnectionTestResultDTO,
	ClassificationSealReference,
	DefaultDestinationStatus,
	IngestionTaskDTO,
	ManagedFileUploadResult,
	TableInfo,
} from "@/api/ingestion";
import type { ModelIngestionTarget } from "@/api/modelIngestionTargetApi";
import type { OdsTemplateRef } from "@/api/odsTemplateApi";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import type { ClassificationLevel } from "@/utils/classification";
import type { FileLandingMode, FileLoadMode, FileStructureMode } from "./shared/fileTargetSchemaMapping";

export type AccessKind = "database" | "api" | "file" | "kafka";
export type AccessPlanStep = 0 | 1 | 2;
export type AccessScheduleType = "manual" | "interval" | "cron";
export type AccessSyncMode = "full_refresh" | "incremental";

export type AccessPlanFormValues = {
	/** Informational reference to an ODS template used when creating or aligning the target table (never binds execution to modeling). */
	odsTemplateRef?: OdsTemplateRef;
	/** Legacy read-only field kept for type compatibility with historical tasks; new/edited tasks never save modelTarget. */
	modelTarget?: ModelIngestionTarget;
	modelTargetUnavailable?: boolean;
	fileAppendToModel?: boolean;
	name: string;
	description?: string;
	sourceSystem?: string;
	sourceDataSourceId?: string;
	targetDataSourceId: string;
	readerType?: string;
	readerSchema?: string;
	readerTablePattern?: string;
	tableSelectionMode: "all" | "manual";
	selectedTables: string[];
	syncPrefix?: string;
	syncMode: AccessSyncMode;
	scheduleType: AccessScheduleType;
	scheduleCron?: string;
	scheduleIntervalMinutes?: number;
	incrementalColumn?: string;
	incrementalType?: "datetime" | "timestamptz" | "date" | "number" | "string";
	sourceTimeZone?: string;
	incrementalStrategy?: "append_only" | "bounded_replay";
	incrementalKeyColumns?: string;
	replayLookbackSeconds?: number;
	replayNumericLookback?: string;
	incrementalSourceContractConfirmed?: boolean;
	initialWatermark?: string;
	airflowEnabled: boolean;
	runNow: boolean;
	apiResourceId?: string;
	apiResourceDisplayName?: string;
	apiResourcePath?: string;
	apiTargetTable?: string;
	apiMethod: "GET" | "POST" | "PUT" | "PATCH";
	apiRecordPath?: string;
	apiBodyTemplateJson?: string;
	apiOpmBodySignature?: string;
	apiOpmSignedBody?: string;
	apiOpmSignedSourceId?: string;
	apiSavedBodyTemplate?: string;
	apiResponsePolicy?: {
		successPath?: string;
		successValue?: string;
		codePath?: string;
		successCode?: string;
		totalPath?: string;
	};
	apiLandingWriteMode?: "append_dedup" | "upsert" | "replace_snapshot";
	businessKeyFields?: string;
	apiAllowEmptySnapshot?: boolean;
	apiPageParam?: string;
	apiSizeParam?: string;
	apiPageSize?: number;
	apiCursorField?: string;
	apiCursorParam?: string;
	apiCursorType?: "datetime" | "numeric" | "field";
	apiCursorLookbackSeconds?: number;
	apiCursorInitialValue?: string;
	fileClassification: ClassificationLevel;
	fileTargetTable?: string;
	fileStructureMode?: FileStructureMode;
	fileLandingMode?: FileLandingMode;
	fileLoadMode?: FileLoadMode;
	fileScopedAppend?: boolean;
	fileScopeCode?: string;
	filePeriodCode?: string;
	fileScopeConfirmed?: boolean;
	fileExpectedBatchId?: string | null;
	fileExpectedObjectId?: number | null;
	fileReferenceTable?: string;
	fileVerifiedReferenceKey?: string;
	fileRecreateConfirmed?: boolean;
	fileAutoId: boolean;
};

export type AccessPlanSourceSpec = {
	dataSourceId?: string;
	type: string;
	config: Record<string, unknown>;
};

export type AccessPlanApiResourceDTO = Record<string, unknown> & {
	resourceId: string;
	path: string;
	method: string;
	targetTable: string;
};

export type AccessPlanApiSourceConfigDTO = Record<string, unknown> & {
	readerType: string;
	connectorType: "api";
	sourceCategory: "api";
	resource: AccessPlanApiResourceDTO;
	resources: AccessPlanApiResourceDTO[];
};

export type AccessPlanCreateRequest = {
	name: string;
	description?: string;
	owner?: string;
	source: AccessPlanSourceSpec;
	destination: {
		usePlatformDefault: true;
		type: string;
		config: { targetDataSourceId: string; odsTemplateRef?: OdsTemplateRef; schema?: string; table?: string[] };
	};
	sync: Record<string, unknown>;
	streams: {
		selection: "all" | "manual";
		include?: string[];
		exclude?: string[];
		schema?: string;
		tablePattern?: string;
	};
	airflow: { enabled: boolean };
	runNow: boolean;
	draft: boolean;
	classificationSeal?: ClassificationSealReference;
	fieldClassifications?: Record<string, ClassificationLevel | string>;
};

export type IndependentFileTarget = {
	targetDataSourceId: string;
	targetTable: string;
};

export type AccessPlanPayloadContext = {
	kind: AccessKind;
	values: AccessPlanFormValues;
	owner?: string;
	defaultDestination: DefaultDestinationStatus | null;
	selectedSource?: DataSourceSelectionItem | null;
	selectedTarget?: DataSourceSelectionItem | null;
	fileUploadResult?: ManagedFileUploadResult | null;
	confirmedIndependentFileTarget?: IndependentFileTarget;
};

export type AccessPlanBootstrap = {
	dataSources: DataSourceSelectionItem[];
	targetDataSources: DataSourceSelectionItem[];
	defaultDestination: DefaultDestinationStatus | null;
	loading: boolean;
	error: string;
};

export type AccessPlanRuntimeState = AccessPlanBootstrap & {
	loadedContextKey: string | null;
	existingTask: IngestionTaskDTO | null;
	fileUploadResult: ManagedFileUploadResult | null;
	discoveredTables: TableInfo[];
	discoveryFingerprint: string | null;
	discoveringTables: boolean;
	discoverError: string;
	apiPreview: ApiConnectionTestResultDTO | null;
	apiPreviewFingerprint: string | null;
	apiPreviewing: boolean;
	uploadingFile: boolean;
	saving: boolean;
	editError: string;
};

export const ACCESS_KIND_LABELS: Record<AccessKind, string> = {
	database: "数据库接入",
	api: "API 接入",
	file: "离线文件接入",
	kafka: "Kafka 消息队列接入",
};
