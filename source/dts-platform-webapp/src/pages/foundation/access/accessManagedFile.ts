import type { FileUploadResult, IngestionTaskDTO, ManagedFileUploadResult } from "@/api/ingestion";
import { normalizeClassification } from "@/utils/classification";
import type { AccessPlanFormValues } from "./accessPlan.types";
import {
	mergeFileClassificationAdmission,
	resolveFileAdmissionState,
	restoreFileAdmissionFromTask,
} from "./shared/fileClassificationAdmission.helpers";
import type { FileLandingSpec } from "./shared/fileTargetSchemaMapping";
import { resolveFileTypeFromName } from "./shared/ingestionFormHelpers";

const asRecord = (value: unknown): Record<string, unknown> => {
	if (value && typeof value === "object" && !Array.isArray(value)) return value as Record<string, unknown>;
	if (typeof value !== "string" || !value.trim()) return {};
	try {
		const parsed = JSON.parse(value);
		return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : {};
	} catch {
		return {};
	}
};

const savedColumnSize = (value: unknown) => {
	if (typeof value === "number") return value;
	return typeof value === "string" && /^[+-]?\d+$/.test(value.trim()) ? Number(value) : undefined;
};

/** Legacy admission helpers only inspect metadata. Empty paths never leave this adapter. */
export const toAdmissionFile = (file: ManagedFileUploadResult): FileUploadResult => ({
	...file,
	hostPath: "",
	containerPath: "",
});

export const toManagedFile = (file: ManagedFileUploadResult | FileUploadResult): ManagedFileUploadResult => {
	if (!file.fileId || !file.fileType || !file.originalName || !Array.isArray(file.columns)) {
		throw new Error("文件上传响应无效");
	}
	return {
		fileId: file.fileId,
		fileType: file.fileType,
		originalName: file.originalName,
		columns: file.columns,
		batchCode: file.batchCode,
		sheetName: file.sheetName,
		sheetIndex: file.sheetIndex,
		fileHash: file.fileHash,
		fileSize: file.fileSize,
		keyVersion: file.keyVersion,
		encrypted: file.encrypted,
		delimiter: file.delimiter,
		preview: file.preview,
		resProfile: file.resProfile,
		rowCount: file.rowCount,
		errorCount: file.errorCount,
		sourceFileType: file.sourceFileType,
		sheets: file.sheets,
		classification: file.classification,
		classificationSeal: file.classificationSeal,
		fieldClassifications: file.fieldClassifications,
		suggestedTableName: file.suggestedTableName,
		logTemplate: file.logTemplate,
		logRegex: file.logRegex,
		jsonPath: file.jsonPath,
		parseErrorSummary: file.parseErrorSummary,
		malformedLines: Array.isArray(file.malformedLines) ? file.malformedLines : undefined,
	};
};

export const mergeManagedFileAdmission = (
	next: ManagedFileUploadResult,
	previous?: ManagedFileUploadResult | null,
): ManagedFileUploadResult =>
	toManagedFile(
		mergeFileClassificationAdmission(toAdmissionFile(next), previous ? toAdmissionFile(previous) : undefined),
	);

export const resolveManagedFileAdmissionState = (file: ManagedFileUploadResult | null) => {
	const state = resolveFileAdmissionState(file ? toAdmissionFile(file) : null);
	if (state.ready && file?.fileType === "res") {
		return { ...state, ready: false, reason: "请从“设计仿真 RES”入口核对并确认入库" };
	}
	return state;
};

export const restoreManagedFileAdmissionFromTask = (
	file: ManagedFileUploadResult | null,
	task: IngestionTaskDTO,
): ManagedFileUploadResult | null => {
	if (!file) return null;
	const restored = restoreFileAdmissionFromTask(toAdmissionFile(file), task);
	return restored ? toManagedFile(restored) : null;
};

export const extractManagedFileFromTask = (task: IngestionTaskDTO): ManagedFileUploadResult | null => {
	const sourceConfig = asRecord(task.sourceConfig);
	const seal = asRecord(sourceConfig.classificationSeal);
	const taskSeal = asRecord(task.classificationSeal);
	const fileId = sourceConfig._fileId || seal.fileId || taskSeal.fileId;
	if (typeof fileId !== "string" || !fileId.trim()) return null;
	const originalName =
		typeof sourceConfig._originalName === "string" && sourceConfig._originalName.trim()
			? sourceConfig._originalName
			: task.name || "uploaded_file";
	const columns = Array.isArray(sourceConfig._fileColumns)
		? sourceConfig._fileColumns.flatMap((value) => {
				const column = asRecord(value);
				const name = typeof column.name === "string" ? column.name.trim() : "";
				return name
					? [
							{
								name,
								type: typeof column.type === "string" && column.type.trim() ? column.type : "string",
								label: typeof column.label === "string" ? column.label : undefined,
								description:
									typeof column.description === "string"
										? column.description
										: typeof column.comment === "string"
											? column.comment
											: undefined,
								length: savedColumnSize(column.length),
								precision: savedColumnSize(column.precision),
								scale: savedColumnSize(column.scale),
								_odsMatched: column._odsMatched === true || undefined,
							},
						]
					: [];
			})
		: [];
	return toManagedFile({
		fileId,
		fileType:
			typeof sourceConfig._fileType === "string" && sourceConfig._fileType.trim()
				? sourceConfig._fileType
				: typeof sourceConfig.fileType === "string" && sourceConfig.fileType.trim()
					? sourceConfig.fileType
					: resolveFileTypeFromName(originalName),
		originalName,
		columns,
		sheetName:
			typeof sourceConfig._sheetName === "string" && sourceConfig._sheetName.trim()
				? sourceConfig._sheetName
				: undefined,
		sheetIndex:
			typeof sourceConfig._sheetIndex === "number" && Number.isInteger(sourceConfig._sheetIndex)
				? sourceConfig._sheetIndex
				: undefined,
		fileHash: typeof sourceConfig._fileHash === "string" ? sourceConfig._fileHash : undefined,
		fileSize: typeof sourceConfig._fileSize === "number" ? sourceConfig._fileSize : undefined,
		keyVersion: typeof sourceConfig._keyVersion === "string" ? sourceConfig._keyVersion : undefined,
		encrypted: typeof sourceConfig._encrypted === "boolean" ? sourceConfig._encrypted : undefined,
		logTemplate:
			typeof sourceConfig._logTemplate === "string" && sourceConfig._logTemplate.trim()
				? sourceConfig._logTemplate
				: typeof sourceConfig.logTemplate === "string" && sourceConfig.logTemplate.trim()
					? sourceConfig.logTemplate
					: undefined,
		logRegex:
			typeof sourceConfig._logRegex === "string" && sourceConfig._logRegex.trim()
				? sourceConfig._logRegex
				: typeof sourceConfig.logRegex === "string" && sourceConfig.logRegex.trim()
					? sourceConfig.logRegex
					: undefined,
		jsonPath:
			typeof sourceConfig._jsonPath === "string" && sourceConfig._jsonPath.trim()
				? sourceConfig._jsonPath
				: typeof sourceConfig.jsonPath === "string" && sourceConfig.jsonPath.trim()
					? sourceConfig.jsonPath
					: undefined,
		parseErrorSummary:
			typeof sourceConfig._parseErrorSummary === "string" && sourceConfig._parseErrorSummary.trim()
				? sourceConfig._parseErrorSummary
				: undefined,
		malformedLines: Array.isArray(sourceConfig._malformedLines)
			? sourceConfig._malformedLines.filter((n): n is number => typeof n === "number" && Number.isFinite(n))
			: undefined,
		classification: normalizeClassification(
			typeof sourceConfig.classification === "string"
				? sourceConfig.classification
				: typeof taskSeal.fileFloor === "string"
					? taskSeal.fileFloor
					: typeof taskSeal.effectiveLevel === "string"
						? taskSeal.effectiveLevel
						: undefined,
			undefined,
		),
		classificationSeal: (Object.keys(seal).length
			? seal
			: task.classificationSeal) as ManagedFileUploadResult["classificationSeal"],
		fieldClassifications: (sourceConfig.fieldClassifications ||
			task.fieldClassifications) as ManagedFileUploadResult["fieldClassifications"],
	});
};

export const fileReferenceKey = (
	values: Pick<AccessPlanFormValues, "fileStructureMode" | "targetDataSourceId" | "fileReferenceTable">,
	file: ManagedFileUploadResult | null,
) => {
	if (
		values.fileStructureMode !== "reference_existing" ||
		!values.targetDataSourceId ||
		!values.fileReferenceTable ||
		!file
	)
		return undefined;
	return JSON.stringify([values.targetDataSourceId, values.fileReferenceTable, file.fileId, file.sheetIndex]);
};

export const describeAccessPlanFileWrite = (values: AccessPlanFormValues) => {
	if (values.fileLandingMode === "recreate_existing") return "全量重建原表（校验后替换整表数据）";
	const scope = [values.fileScopeCode, values.filePeriodCode].filter(Boolean).join(" / ");
	if (values.fileLoadMode === "replace_scope")
		return scope ? `按业务范围和期次替换（${scope}）` : "按业务范围和期次替换";
	if (values.fileLoadMode === "append") {
		return values.fileScopedAppend
			? `范围内追加${scope ? `（${scope}）` : ""}`
			: "追加（保留以前的文件，同一文件重跑不重复）";
	}
	return "替换（只替换本任务以前导入的数据）";
};

export const extractFileLandingFromTask = (task: IngestionTaskDTO): FileLandingSpec | null => {
	const sourceConfig = asRecord(task.sourceConfig);
	const landing = asRecord(sourceConfig._fileLanding);
	const targetTable = typeof landing.targetTable === "string" ? landing.targetTable.trim() : "";
	if (!targetTable) return null;
	return {
		version: 1,
		structureMode: landing.structureMode === "reference_existing" ? "reference_existing" : "manual",
		landingMode: landing.landingMode === "recreate_existing" ? "recreate_existing" : "create_new",
		loadMode:
			landing.loadMode === "replace_scope" ? "replace_scope" : landing.loadMode === "append" ? "append" : "replace",
		scopeCode: typeof landing.scopeCode === "string" ? landing.scopeCode : undefined,
		periodCode: typeof landing.periodCode === "string" ? landing.periodCode : undefined,
		expectedBatchId: typeof landing.expectedBatchId === "string" ? landing.expectedBatchId : null,
		expectedObjectId: typeof landing.expectedObjectId === "number" ? landing.expectedObjectId : null,
		scopeConfirmed: landing.scopeConfirmed === true,
		referenceDataSourceId:
			typeof landing.referenceDataSourceId === "string" ? landing.referenceDataSourceId : undefined,
		referenceTable: typeof landing.referenceTable === "string" ? landing.referenceTable : undefined,
		targetTable,
		recreateConfirmed: landing.recreateConfirmed === true,
		...(landing.independentSourceConfirmed === true ? { independentSourceConfirmed: true } : {}),
		columns: extractManagedFileFromTask(task)?.columns || [],
	};
};

/** Write mode of a saved file task, or null when the task has no managed file landing (older tasks). */
export const fileWriteModeLabel = (task: IngestionTaskDTO, modelBound: boolean): string | null => {
	const landing = asRecord(asRecord(task.sourceConfig)._fileLanding);
	if (!Object.keys(landing).length) return null;
	if (landing.loadMode === "replace_scope")
		return "按范围替换：" + String(landing.scopeCode || "") + " / " + String(landing.periodCode || "");
	if (landing.loadMode === "append")
		return landing.scopeCode
			? "范围内追加：" + String(landing.scopeCode) + " / " + String(landing.periodCode || "")
			: "追加：保留以前的文件，同一文件重跑不重复";
	if (!modelBound && landing.landingMode === "recreate_existing") return "全量重建原表（校验后替换整表数据）";
	return "替换（全量）：只替换本任务以前导入的数据";
};

export const buildManagedFileSourceConfig = (
	file: ManagedFileUploadResult,
	autoId: boolean,
	fileLanding:
		| FileLandingSpec
		| { mode: "RES_APPEND"; loadMode: "append"; writeMode: "APPEND"; targetDataSourceId: string; targetTable: string },
) => ({
	_fileId: file.fileId,
	_fileHash: file.fileHash,
	_fileSize: file.fileSize,
	_keyVersion: file.keyVersion,
	_encrypted: file.encrypted,
	_fileType: file.fileType || resolveFileTypeFromName(file.originalName),
	_fileColumns: file.columns,
	_originalName: file.originalName,
	// S10DC-167: the worksheet chosen in the wizard is what pre-check and the Addax run read.
	...(file.sheetName ? { _sheetName: file.sheetName } : {}),
	...(typeof file.sheetIndex === "number" ? { _sheetIndex: file.sheetIndex } : {}),
	...(file.logTemplate ? { _logTemplate: file.logTemplate } : {}),
	...(file.logRegex ? { _logRegex: file.logRegex } : {}),
	...(file.jsonPath ? { _jsonPath: file.jsonPath } : {}),
	...(file.parseErrorSummary ? { _parseErrorSummary: file.parseErrorSummary } : {}),
	...(Array.isArray(file.malformedLines) && file.malformedLines.length ? { _malformedLines: file.malformedLines } : {}),
	_autoId: autoId,
	_fileLanding: fileLanding,
	classification: file.classification,
	classificationSeal: file.classificationSeal,
	fieldClassifications: file.fieldClassifications,
});

export const buildManagedFileAdmissionFields = (file: ManagedFileUploadResult) => ({
	classificationSeal: file.classificationSeal
		? { ...file.classificationSeal, fileFloor: file.classification }
		: undefined,
	fieldClassifications: file.fieldClassifications,
});
