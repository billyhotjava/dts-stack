import api from "@/api/apiClient";
import type { ManagedFileColumn } from "@/api/ingestion";

export type LogParseTemplate = "AUTO" | "NGINX" | "APP_LOG" | "KEY_VALUE" | "CUSTOM_REGEX" | "RAW_LINE";

export const LOG_PARSE_TEMPLATE_OPTIONS: Array<{ value: LogParseTemplate; label: string }> = [
	{ value: "AUTO", label: "自动识别 (AUTO)" },
	{ value: "NGINX", label: "Nginx 访问日志 (NGINX)" },
	{ value: "APP_LOG", label: "应用日志 (APP_LOG)" },
	{ value: "KEY_VALUE", label: "键值对日志 (KEY_VALUE)" },
	{ value: "CUSTOM_REGEX", label: "自定义正则 (CUSTOM_REGEX)" },
	{ value: "RAW_LINE", label: "按原始行 (RAW_LINE)" },
];

export type FileParseByIdRequest = {
	fileId: string;
	previewLimit?: number;
	sheetIndex?: number;
	sheetName?: string;
	originalName?: string;
	logTemplate?: string;
	logRegex?: string;
};

export type FileParseResponse = {
	hostPath?: string;
	containerPath?: string;
	fileType?: string;
	columns: ManagedFileColumn[];
	originalName?: string;
	fileId: string;
	batchCode?: string;
	sheetName?: string;
	sheetIndex?: number;
	sheets?: Array<{ index: number; name: string; rowCount?: number }>;
	fileHash?: string;
	fileSize?: number;
	rowCount?: number;
	errorCount?: number;
	preview?: string[][];
	delimiter?: string;
	suggestedTableName?: string;
	parseErrorSummary?: string | null;
	malformedLines?: number[];
	logTemplate?: string | null;
};

export type MqTestRequest = {
	sourceDataSourceId?: string;
	bootstrapServers?: string;
	topic?: string;
	securityProtocol?: string;
	saslMechanism?: string;
	saslUsername?: string;
	saslPassword?: string;
	timeoutMs?: number;
	sslTruststoreLocation?: string;
	sslTruststorePassword?: string;
	sslKeystoreLocation?: string;
	sslKeystorePassword?: string;
	sslKeyPassword?: string;
	sslEndpointIdentificationAlgorithm?: string;
};

export type MqTestResult = {
	connected: boolean;
	bootstrapServers?: string;
	topics?: string[];
	topicExists?: boolean;
	partitionCount?: number | null;
	elapsedMs?: number;
	message?: string;
	errorCode?: string | null;
};

export type MqPreviewRequest = {
	sourceDataSourceId?: string;
	bootstrapServers?: string;
	topic: string;
	consumerGroup?: string;
	securityProtocol?: string;
	saslMechanism?: string;
	saslUsername?: string;
	saslPassword?: string;
	autoOffsetReset?: string;
	limit?: number;
	timeoutMs?: number;
	sslTruststoreLocation?: string;
	sslTruststorePassword?: string;
	sslKeystoreLocation?: string;
	sslKeystorePassword?: string;
	sslKeyPassword?: string;
	sslEndpointIdentificationAlgorithm?: string;
};

export type MqPreviewMessage = {
	topic: string;
	partition: number;
	offset: number;
	timestamp: number;
	key?: string | null;
	parsedPayload?: unknown;
	rawValue?: string | null;
	validJson: boolean;
};

export type MqPreviewResult = {
	success: boolean;
	topic?: string;
	partitionCount?: number;
	messageCount?: number;
	inferredColumns?: string[];
	messages?: MqPreviewMessage[];
	elapsedMs?: number;
	message?: string;
	errorCode?: string | null;
};

export type MqPullRequest = {
	taskId?: number;
	sourceDataSourceId?: string;
	bootstrapServers?: string;
	topic: string;
	consumerGroup?: string;
	securityProtocol?: string;
	saslMechanism?: string;
	saslUsername?: string;
	saslPassword?: string;
	autoOffsetReset?: string;
	targetTable: string;
	targetDataSourceId?: string;
	maxBatchSize?: number;
	pollTimeoutMs?: number;
	dataFormat?: string;
	primaryKeyColumns?: string[];
	sslTruststoreLocation?: string;
	sslTruststorePassword?: string;
	sslKeystoreLocation?: string;
	sslKeystorePassword?: string;
	sslKeyPassword?: string;
	sslEndpointIdentificationAlgorithm?: string;
};

export type MqPullResult = {
	success: boolean;
	taskId?: number | null;
	topic?: string;
	targetTable?: string;
	fetchedRows: number;
	writtenRows: number;
	errorRows: number;
	committedOffsets?: Record<string, number>;
	elapsedMs?: number;
	errorSummary?: string | null;
	errorCode?: string | null;
};

export type RealtimeSyncMode = "KAFKA_STREAM" | "DB_MICRO_BATCH";

export type RealtimeTaskDefaults = {
	mode?: RealtimeSyncMode;
	targetTable?: string;
	watermarkColumn?: string;
	primaryKeyColumn?: string;
	lookbackSeconds?: number;
	numericLookback?: string;
	topic?: string;
};

export type RealtimeStartRequest = {
	mode: RealtimeSyncMode;
	intervalSeconds?: number;
	initialCheckpoint?: string;
	config?: Record<string, unknown>;
};

export type RealtimeTaskState = {
	id?: number | null;
	taskId: number;
	taskName?: string | null;
	mode?: RealtimeSyncMode | string | null;
	status: "RUNNING" | "STOPPED" | "ERROR" | "IDLE" | string;
	intervalSeconds?: number | null;
	checkpointValue?: string | null;
	processedRows?: number | null;
	lastSyncAt?: string | null;
	lastError?: string | null;
	config?: Record<string, unknown> | null;
	updatedAt?: string | null;
};

export const parseUploadedFileWithLog = (payload: FileParseByIdRequest) =>
	api.post<FileParseResponse>({
		url: "/ingestion/files/reparse-log",
		data: payload,
	});

export const testKafkaConnection = (payload: MqTestRequest) =>
	api.post<MqTestResult>({
		url: "/ingestion/mq/test",
		data: payload,
		_skipErrorToast: true,
	} as any);

export const previewKafkaMessages = (payload: MqPreviewRequest) =>
	api.post<MqPreviewResult>({
		url: "/ingestion/mq/preview",
		data: payload,
		_skipErrorToast: true,
	} as any);

export const pullKafkaBatch = (payload: MqPullRequest) =>
	api.post<MqPullResult>({
		url: "/ingestion/mq/pull",
		data: payload,
		_skipErrorToast: true,
	} as any);

export const getRealtimeTaskStatus = (taskId: number) =>
	api.get<RealtimeTaskState>({
		url: `/ingestion/realtime/tasks/${taskId}/status`,
		_skipErrorToast: true,
	} as any);

export const startRealtimeTask = (taskId: number, payload: RealtimeStartRequest) =>
	api.post<RealtimeTaskState>({
		url: `/ingestion/realtime/tasks/${taskId}/start`,
		data: payload,
		_skipErrorToast: true,
	} as any);

export const stopRealtimeTask = (taskId: number) =>
	api.post<RealtimeTaskState>({
		url: `/ingestion/realtime/tasks/${taskId}/stop`,
		_skipErrorToast: true,
	} as any);

export const triggerRealtimeTaskOnce = (taskId: number) =>
	api.post<RealtimeTaskState>({
		url: `/ingestion/realtime/tasks/${taskId}/trigger-once`,
		_skipErrorToast: true,
	} as any);
