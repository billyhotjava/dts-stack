import api from "@/api/apiClient";

const MODEL_SPEC_IMPORT_RESOURCE = "/modeling/model-spec-imports";

export type ModelPackageJson = {
	schemaVersion: string;
	packageId: string;
	packageChecksum: string;
	dbt: {
		projectName: string;
		projectVersion?: string | null;
		manifestVersion?: string | null;
		adapterType?: string | null;
	};
	defaults?: { planRef?: string | null; domainRef?: string | null } | null;
	sources: Array<{
		dbtUniqueId: string;
		name: string;
		resourcePath?: string | null;
		/** Platform asset id from the offline kit's sources.yml; matched exactly (S106 F3-T01). */
		assetKey?: string | null;
		columns?: Array<{ name: string }> | null;
	}>;
	technicalNodes?: Array<{ dbtUniqueId: string; name: string; resourceType?: string | null }>;
	models: Array<{
		dbtUniqueId: string;
		name: string;
		description?: string | null;
		columns?: Array<{
			name: string;
			description?: string | null;
			dataType?: string | null;
			role?: string | null;
		}>;
		dependencies?: string[];
		semantics?: {
			modelType?: string | null;
			layer?: string | null;
			domainCode?: string | null;
			/** Package-local grouping keys (S106 F2-T01); mapped to target objects explicitly per key. */
			groupKeys?: {
				businessProcessKey?: string | null;
				dataMartKey?: string | null;
				subjectDomainKey?: string | null;
			} | null;
			grain?: { statement?: string | null; keys?: string[] } | null;
			sourceRefs?: Array<{ kind?: string | null; ref?: string | null; layer?: string | null }>;
			fieldRoles?: Record<string, string>;
			consumptionScenarios?: string[];
		} | null;
		conversion?: { mode?: string | null; reasonCodes?: string[] } | null;
	}>;
	issues?: ModelSpecImportIssue[];
	[key: string]: unknown;
};

export type ModelSpecImportSeverity = "ERROR" | "WARNING" | "INFO";
export type ModelSpecImportAction = "CREATE" | "UPDATE" | "SKIP" | "CONFLICT" | "BLOCKED";
export type ModelSpecImportConversionMode = "DESIGNER_GENERATED" | "DBT_BACKED" | "BLOCKED";
export type ModelSpecImportResultStatus = "CREATED" | "UPDATED" | "SKIPPED" | "FAILED" | "BLOCKED";

export type DbtCompatibilityIssue = {
	code: string;
	stage: string;
	category: string;
	message: string;
	retryable: boolean;
	recoveryAction: string;
	correlationId: string;
};

export type DbtPackageProfile = "ARTIFACT_RICH" | "SOURCE_ONLY" | "LEGACY_TSV";
export type DbtImportCandidateEligibility = "ELIGIBLE" | "REQUIRES_MAPPING" | "BLOCKED";

export type DbtInspectionReport = {
	packageProfile: DbtPackageProfile;
	summary: {
		discovered: number;
		technicalOnly: number;
		eligible: number;
		requiresMapping: number;
		blocked: number;
	};
	candidates: Array<{
		dbtUniqueId: string;
		eligibility: DbtImportCandidateEligibility;
		diagnosticCodes: string[];
	}>;
	diagnostics: Array<{
		code: string;
		severity: ModelSpecImportSeverity;
		axis: "INSPECTION" | "IMPORT_PROJECTION" | "MATERIALIZATION";
		blocksImport: boolean;
		modelUniqueId?: string | null;
		affectedUniqueIds: string[];
		message: string;
		recoveryAction?: string | null;
		retryable: boolean;
		correlationId?: string | null;
	}>;
};

export type DbtArchiveInspection = {
	package: ModelPackageJson;
	compatibility: {
		inspection: "SUPPORTED" | "UNSUPPORTED" | "UNKNOWN";
		importProjection: "IMPORTABLE" | "STRUCTURE_VIEW_ONLY" | "BLOCKED";
		materialization: "CERTIFIED" | "NOT_CERTIFIED" | "UNSUPPORTED" | "UNKNOWN";
		dbtCoreVersion?: string | null;
		manifestSchemaVersion?: string | null;
		adapterType?: string | null;
		adapterPackageVersion?: string | null;
		certificationProfileId?: string | null;
		issues: DbtCompatibilityIssue[];
	};
	report?: DbtInspectionReport;
	inspectionProof: string;
	proofExpiresAt: string;
	/** Server-staged copy of the inspected package; previews reference it instead of re-sending the package. */
	stagedPackageId?: string | null;
};

export type ModelSpecImportIssue = {
	code: string;
	severity: ModelSpecImportSeverity | string;
	stage?: string | null;
	category?: string | null;
	retryable?: boolean;
	fieldPath?: string | null;
	modelUniqueId?: string | null;
	dependencyUniqueId?: string | null;
	message: string;
	recoveryAction?: string | null;
	correlationId?: string | null;
};

export type ModelSpecImportPreviewSummary = {
	total: number;
	ready: number;
	blocked: number;
	create: number;
	update: number;
	skip: number;
	conflict: number;
	/** Models this dbt project imported into the plan earlier that the package no longer contains (S106 F5-T01). */
	notIncluded?: string[];
	/** Previously imported models the package declares in dts_retire.yml; retired only by a separate confirmation. */
	retireDeclared?: string[];
};

/** Attribute and field changes of a re-imported model against its current revision; never contains SQL. */
export type ModelSpecImportChangeSummary = {
	attributes: string[];
	fieldsAdded: string[];
	fieldsRemoved: string[];
	fieldTypesChanged: Array<{ name: string; from?: string | null; to?: string | null }>;
	fieldsOtherwiseChanged: string[];
	implementationChanged: boolean;
	/** S106 F5-T02: governance values both the platform and the package changed since the last accepted import. */
	governanceConflicts?: ModelSpecImportGovernanceConflict[];
	/** S106 F5-T01: dependants of a model whose fields were removed or retyped (names only within the plan). */
	downstream?: {
		models: Array<{ modelSpecId: string; name: string; status: string }>;
		total: number;
		otherPlans: number;
	};
};

export type ModelSpecImportSqlComparison = {
	dbtUniqueId: string;
	currentSql?: string | null;
	incomingSql?: string | null;
	incomingAvailable: boolean;
};

/** S106 F5-T01: current and incoming SQL of one preview item, loaded when its comparison is opened. */
export const getModelSpecImportPreviewSql = (runId: string, dbtUniqueId: string) =>
	api.get<ModelSpecImportSqlComparison>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/${encodeURIComponent(runId)}/sql`,
			params: { dbtUniqueId },
			_skipErrorToast: true,
		}),
	);

export type ModelSpecImportFieldResolution = "KEEP_CURRENT" | "ACCEPT_INCOMING";

export type ModelSpecImportGovernanceConflict = {
	path: string;
	current?: unknown;
	incoming?: unknown;
	resolution: ModelSpecImportFieldResolution;
};

export type ModelSpecImportPreviewItem = {
	dbtUniqueId: string;
	action: ModelSpecImportAction;
	conversionMode: ModelSpecImportConversionMode;
	proposedModelSpec?: Record<string, unknown> | null;
	proposedImplementation?: Record<string, unknown> | null;
	issues: ModelSpecImportIssue[];
	changeSummary?: ModelSpecImportChangeSummary | null;
};

export type ModelSpecImportPreview = {
	runId: string;
	planId?: string;
	previewHash: string;
	applyPayloadChecksum?: string;
	status?: "PREVIEWED" | "BLOCKED" | "EXPIRED";
	expiresAt?: string;
	summary: ModelSpecImportPreviewSummary;
	items: ModelSpecImportPreviewItem[];
};

/** Exactly one of the staged reference (preferred) or the inline package is sent. */
export type ModelSpecImportPackageReference = { stagedPackageId: string; package?: never } | { package: ModelPackageJson; stagedPackageId?: never };

export const previewPackageReference = (inspection: DbtArchiveInspection): ModelSpecImportPackageReference =>
	inspection.stagedPackageId ? { stagedPackageId: inspection.stagedPackageId } : { package: inspection.package };

export type ModelSpecImportPreviewRequest = ModelSpecImportPackageReference & {
	inspectionProof: string;
	context: {
		planId: string;
		domainMappings: Record<string, string>;
		sourceMappings: Record<string, string>;
		keyMappings?: Record<string, Record<string, string>>;
	};
	selectedUniqueIds: string[];
	semanticOverrides: ModelSpecImportSemanticOverride[];
	renameMappings: Array<{ oldUniqueId: string; newUniqueId: string }>;
	fieldResolutions?: Array<{ dbtUniqueId: string; path: string; resolution: ModelSpecImportFieldResolution }>;
};

export type ModelSpecImportSemanticOverride = {
	modelUniqueId: string;
	businessProcessId?: string;
	dataMartId?: string;
	subjectDomainId?: string;
	modelType?: string;
	layer?: string;
	businessName?: string;
	businessDefinition?: string;
	grain?: { statement?: string; keys: string[] };
	fieldRoles?: Record<string, string>;
	businessKeys?: string[];
	standardBindings?: Array<{
		fieldName: string;
		standardElementId?: string;
		standardElementVersion?: number;
		referenceCode?: string;
		referenceCodeVersion?: number;
		measurementUnitId?: string;
		measurementUnitVersion?: number;
		securityLevel?: string;
	}>;
	consumptionScenarios?: string[];
};

export type ModelSpecImportApplySummary = {
	selected: number;
	pending: number;
	succeeded: number;
	created: number;
	updated: number;
	skipped: number;
	failed: number;
	blocked: number;
};

export type ModelSpecImportResultItem = {
	resultId?: string;
	sequence?: number;
	dbtUniqueId: string;
	status: ModelSpecImportResultStatus;
	modelSpecId?: string | null;
	revision?: number | null;
	modelChecksum?: string | null;
	implementationRevision?: number | null;
	implementationChecksum?: string | null;
	appliedAction?: string | null;
	artifactCount: number;
	issues: ModelSpecImportIssue[];
	recordedAt?: string;
};

export type ModelSpecImportRunResult = {
	rootAttemptId: string;
	status: "RUNNING" | "SUCCESS" | "PARTIAL" | "FAILED" | "BLOCKED";
	summary: ModelSpecImportApplySummary;
	items: ModelSpecImportResultItem[];
};

export type ModelSpecImportApplyResult = {
	attemptId: string;
	runId: string;
	disposition?: "STARTED" | "REPLAY" | "RUNNING";
	status: "RUNNING" | "SUCCESS" | "PARTIAL" | "FAILED" | "BLOCKED";
	summary: ModelSpecImportApplySummary;
	items: ModelSpecImportResultItem[];
	overallRun: ModelSpecImportRunResult;
};

export type ModelSpecImportConflictResolution = "KEEP_CURRENT" | "ACCEPT_INCOMING" | "CANCEL";

export type ModelSpecImportRevisionPins = {
	modelRevision: number;
	modelChecksum: string;
	implementationRevision: number;
	implementationChecksum: string;
};

type QuietAxiosRequestConfig = {
	url: string;
	data?: unknown;
	params?: Record<string, unknown>;
	headers?: Record<string, string>;
	_skipErrorToast: true;
};

const quietRequest = <T extends QuietAxiosRequestConfig>(config: T): T => config;

export const inspectDbtModelArchive = (archive: File) => {
	const data = new FormData();
	data.append("archive", archive);
	return api.post<DbtArchiveInspection>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/archive/inspect`,
			data,
			_skipErrorToast: true,
		}),
	);
};

export const previewModelSpecImport = (data: ModelSpecImportPreviewRequest) =>
	api.post<ModelSpecImportPreview>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview`,
			data,
			_skipErrorToast: true,
		}),
	);

export const applyModelSpecImport = (data: {
	runId: string;
	previewHash: string;
	selectedUniqueIds: string[];
	idempotencyKey: string;
	conflictResolutions: Record<string, ModelSpecImportConflictResolution>;
}) =>
	api.post<ModelSpecImportApplyResult>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/apply`,
			data,
			_skipErrorToast: true,
		}),
	);

export type ModelSpecImportPreviewJob = {
	jobId: string;
	planId: string;
	status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED" | "CANCELLED";
	runId?: string | null;
	done: number;
	total: number;
	errorCode?: string | null;
	errorMessage?: string | null;
	createdAt: string;
	updatedAt: string;
};

/** S106 F4-T02: the same preview as previewModelSpecImport, run as a background job. */
export const submitModelSpecImportPreviewJob = (data: ModelSpecImportPreviewRequest) =>
	api.post<ModelSpecImportPreviewJob>(
		quietRequest({ url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview-jobs`, data, _skipErrorToast: true }),
	);

/** Reuse a server-held, authorized preview context; clients cannot override its package or mappings. */
export type ModelSpecImportRepreviewRequest = {
	repreviewRunId: string;
	fieldResolutions?: ModelSpecImportPreviewRequest["fieldResolutions"];
};

export const submitModelSpecImportRepreviewJob = (data: ModelSpecImportRepreviewRequest) =>
	api.post<ModelSpecImportPreviewJob>(
		quietRequest({ url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview-jobs`, data, _skipErrorToast: true }),
	);

export const getModelSpecImportPreviewJob = (jobId: string) =>
	api.get<ModelSpecImportPreviewJob>(
		quietRequest({ url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview-jobs/${encodeURIComponent(jobId)}`, _skipErrorToast: true }),
	);

export const listMyModelSpecImportPreviewJobs = () =>
	api.get<ModelSpecImportPreviewJob[]>(
		quietRequest({ url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview-jobs`, _skipErrorToast: true }),
	);

export const cancelModelSpecImportPreviewJob = (jobId: string) =>
	api.post<ModelSpecImportPreviewJob>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/preview-jobs/${encodeURIComponent(jobId)}/cancel`,
			_skipErrorToast: true,
		}),
	);

/** S106 F4-T03: stop a running apply; candidates already applied are kept and the rest can be retried. */
export const cancelModelSpecImportApply = (runId: string) =>
	api.post<ModelSpecImportApplyResult>(
		quietRequest({ url: `${MODEL_SPEC_IMPORT_RESOURCE}/${encodeURIComponent(runId)}/apply/cancel`, _skipErrorToast: true }),
	);

export const getModelSpecImportPreviewRun = (runId: string) =>
	api.get<ModelSpecImportPreview>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/${encodeURIComponent(runId)}`,
			_skipErrorToast: true,
		}),
	);

/**
 * A large apply can outlive the HTTP request (proxy or client timeout) while the server keeps applying.
 * Such failures are worth replaying with the same idempotency key, which returns the RUNNING attempt.
 */
export const isApplyOutcomeUnknown = (error: unknown): boolean => {
	const failure = error as { code?: string; response?: { status?: number } } | null;
	if (!failure || typeof failure !== "object") return false;
	if (failure.code === "ECONNABORTED" || failure.code === "ETIMEDOUT" || failure.code === "ERR_NETWORK") return true;
	const status = failure.response?.status;
	return status === 502 || status === 503 || status === 504;
};

/** Key mappings confirmed for this plan and dbt project in earlier imports (S106 F2-T01). */
export const getModelSpecImportKeyMappings = (planId: string, projectKey: string) =>
	api.get<Partial<Record<"DOMAIN" | "BUSINESS_PROCESS" | "DATA_MART" | "SUBJECT_DOMAIN", Record<string, string>>>>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/key-mappings`,
			params: { planId, projectKey },
			_skipErrorToast: true,
		}),
	);

/** S106 F1-T01: offline development kit of a plan (confirmed ODS sources in landed structure, templates, schemas). */
export const downloadModelImportOfflineKit = (planId: string) =>
	api.get<Blob>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/offline-kit`,
			params: { planId },
			responseType: "blob" as const,
			_skipErrorToast: true,
		}),
	);

export type ImportSourceCandidateStatus = "CONFIRMED" | "MATCHED" | "AMBIGUOUS" | "NOT_FOUND";

export type ImportSourceCandidate = { tableId: string; namespace?: string | null; tableName?: string | null; displayName?: string | null };

export type ImportSourceCandidates = {
	sources: Array<{
		dbtUniqueId: string;
		status: ImportSourceCandidateStatus;
		bindingId?: string | null;
		candidates: ImportSourceCandidate[];
	}>;
	notFound: Array<{ sourceName: string; sources: number; tables: string[] }>;
	counts: Partial<Record<ImportSourceCandidateStatus, number>>;
};

/** S106 F3-T01/T02: platform catalog tables matching the dbt sources an import needs. */
export const resolveImportSourceCandidates = (
	planId: string,
	sources: Array<{ dbtUniqueId: string; sourceName: string; tableName: string; assetKey?: string | null }>,
) =>
	api.post<ImportSourceCandidates>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/source-candidates`,
			params: { planId },
			data: sources,
			_skipErrorToast: true,
		}),
	);

export type OfflineKitFreshnessFinding = {
	severity: "WARNING" | "INFO";
	code: string;
	source: string;
	columns: string[];
	message: string;
};

export type OfflineKitFreshness = { checkedSources: number; findings: OfflineKitFreshnessFinding[] };

/** S106: compares the package's offline-kit sources with the plan's current confirmed sources (advisory only). */
export const checkOfflineKitFreshness = (
	planId: string,
	sources: Array<{ assetKey: string; name: string; columns: string[] }>,
) =>
	api.post<OfflineKitFreshness>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/offline-kit/freshness`,
			params: { planId },
			data: sources,
			_skipErrorToast: true,
		}),
	);

/** S106 F5-T03: retire selected imported models through the import reset (same blockers, order and audit). */
export type ModelSpecImportRetirementPreview = {
	planId: string;
	projectKey: string;
	scopeChecksum: string;
	items: Array<{ modelSpecId: string; name: string; dbtUniqueId: string; status: string; revision: number }>;
	blockers: Array<{ code: string; modelSpecId?: string | null; modelName?: string | null; detail?: string | null }>;
};

export const previewModelSpecImportRetirement = (data: { planId: string; projectKey: string; dbtUniqueIds: string[] }) =>
	api.post<ModelSpecImportRetirementPreview>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/resets/preview`,
			data,
			_skipErrorToast: true,
		}),
	);

export const retireModelSpecImportModels = (
	data: { planId: string; projectKey: string; dbtUniqueIds: string[]; scopeChecksum: string; reason: string },
	idempotencyKey: string,
) =>
	api.post<{ resetId: string; modelCount: number; replayed: boolean }>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/resets`,
			data,
			headers: { "Idempotency-Key": idempotencyKey },
			_skipErrorToast: true,
		}),
	);

export const getModelSpecImportApplyResult = (runId: string) =>
	api.get<ModelSpecImportApplyResult>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/${encodeURIComponent(runId)}/apply`,
			_skipErrorToast: true,
		}),
	);

export const retryModelSpecImport = (runId: string, data: { previewHash: string; idempotencyKey: string }) =>
	api.post<ModelSpecImportApplyResult>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/${encodeURIComponent(runId)}/retry`,
			data,
			_skipErrorToast: true,
		}),
	);

export const forwardUndoModelSpecImport = (data: {
	targetAttemptId: string;
	selectedItemIds: string[];
	expectedCurrentRevisions: Record<string, ModelSpecImportRevisionPins>;
	idempotencyKey: string;
}) =>
	api.post<ModelSpecImportApplyResult>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/dbt/forward-undo`,
			data,
			_skipErrorToast: true,
		}),
	);

export type ModelSpecImportResetPreview = {
	planId: string;
	projectKey: string;
	scopeChecksum: string;
	items: Array<{ modelSpecId: string; name: string; dbtUniqueId: string; status: string; revision: number }>;
	blockers: Array<{
		code: string;
		modelSpecId: string;
		modelName: string;
		detail: string;
		candidateId?: string | null;
	}>;
};
export const previewModelSpecImportReset = (planId: string, projectKey: string) =>
	api.post<ModelSpecImportResetPreview>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/resets/preview`,
			data: { planId, projectKey },
			_skipErrorToast: true,
		}),
	);
export const resetModelSpecImport = (
	data: { planId: string; projectKey: string; scopeChecksum: string; reason: string },
	idempotencyKey: string,
) =>
	api.post<{ resetId: string; modelCount: number; replayed: boolean }>(
		quietRequest({
			url: `${MODEL_SPEC_IMPORT_RESOURCE}/resets`,
			data,
			headers: { "Idempotency-Key": idempotencyKey },
			_skipErrorToast: true,
		}),
	);
