import {
	Alert,
	Upload as AntdUpload,
	Button,
	Checkbox,
	Form,
	Input,
	message,
	Radio,
	Select,
	Space,
	Switch,
	Tag,
	Typography,
} from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useRef, useState } from "react";
import type { DefaultDestinationStatus, ManagedFileColumn, ManagedFileUploadResult } from "@/api/ingestion";
import { getOdsTemplateRevision, type OdsTemplate } from "@/api/odsTemplateApi";
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import { listColumns, listTables, type TableInfo } from "@/api/sql-workbench";
import { Upload as SecureUpload } from "@/components/upload";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel, classificationRank } from "@/utils/classification";
import { fileReferenceKey } from "./accessManagedFile";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { FileFieldMappingEditor } from "./FileFieldMappingEditor";
import { FileScopeFields } from "./FileScopeFields";
import { FileSourceRowLookup } from "./FileSourceRowLookup";
import { OdsTemplateBindingPicker } from "./ModelTargetBindingPicker";
import { LOG_PARSE_TEMPLATE_OPTIONS, type LogParseTemplate, parseUploadedFileWithLog } from "./multiSourceIngestionApi";
import { ResUploadQueue } from "./ResUploadQueue";
import { applyTargetSchemaTemplate, type TargetSchemaColumn } from "./shared/fileTargetSchemaMapping";
import { alignFileColumnsToOdsTemplate, odsTemplateSchemaColumns } from "./shared/odsTemplateColumns";

const LOAD_MODE_HELP = {
	replace_scope: "使用完整文件替换选定业务范围和期次；执行前须核对当前批次并确认覆盖。",
	replace: "每次执行后，本任务以前导入的数据由这次文件的数据替换；其他任务写入同一张表的数据不受影响。",
	append: "保留本任务以前导入的文件；同一文件重新执行时替换其上次写入的行。不自动识别旧记录修改或删除。",
} as const;

const FORBIDDEN_SYSTEM_SCHEMAS = new Set(["pg_catalog", "information_schema", "pg_toast"]);
const INTERNAL_TABLE_PREFIXES = ["_dts_", "dbt_"];
const FILE_SCOPE_TABLES = new Set(["dts_file_scope_head", "dts_file_scope_batch"]);

const isSelectableLakeTable = (table: TableInfo) => {
	const schema = (table.schema || "").trim().toLowerCase();
	const name = (table.name || "").trim().toLowerCase();
	if (!name) return false;
	if (schema && FORBIDDEN_SYSTEM_SCHEMAS.has(schema)) return false;
	if (FILE_SCOPE_TABLES.has(name) || INTERNAL_TABLE_PREFIXES.some((prefix) => name.startsWith(prefix))) return false;
	return true;
};

const fileMappingTargets = (columns: TargetSchemaColumn[], autoId?: boolean) =>
	columns.filter((column) => {
		const name = column.name.trim().toLowerCase();
		return !name.startsWith("_dts_") && !(autoId && (name === "id" || column.autoIncrement));
	});

type Props = {
	resMode?: boolean;
	taskId?: number;
	form: FormInstance<AccessPlanFormValues>;
	phase?: "source" | "resource";
	fileUploadResult: ManagedFileUploadResult | null;
	onFileUploadResultChange: (file: ManagedFileUploadResult | null) => void;
	uploading: boolean;
	userClassificationRank?: number;
	onUpload: (file: File) => Promise<void>;
	/** S10DC-167: re-parse the uploaded workbook on another worksheet. */
	onSheetChange?: (sheetIndex: number) => Promise<void>;
	/** False when the browser no longer holds the file (e.g. editing a saved task). */
	canSwitchSheet?: boolean;
	targetDataSources?: InfraDataSource[];
	defaultDestination?: DefaultDestinationStatus | null;
	initialTemplateId?: string;
};

const MAX_FILE_SIZE = 50 * 1024 * 1024;
const MAX_EXCEL_SIZE = 20 * 1024 * 1024;
const ALLOWED_EXTENSIONS = new Set([".csv", ".xlsx", ".xls", ".json", ".jsonl", ".ndjson", ".log", ".txt"]);
const LOG_EXTENSIONS = new Set([".log", ".txt"]);
const ALLOWED_FILE_TYPES = new Set([
	"text/csv",
	"application/csv",
	"text/plain",
	"application/json",
	"text/json",
	"application/x-ndjson",
	"application/ndjson",
	"text/x-log",
	"text/log",
	"application/vnd.ms-excel",
	"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
	"application/wps-office.xlsx",
	"application/zip",
	"application/octet-stream",
]);

export const validateOfflineFile = (file: File, allowRes = false) => {
	const extension = file.name.toLowerCase().match(/\.[^.]+$/)?.[0];
	if (!extension || (!ALLOWED_EXTENSIONS.has(extension) && !(allowRes && extension === ".res"))) {
		return `仅支持 ${allowRes ? "RES、" : ""}CSV、XLS、XLSX、JSON、JSONL、NDJSON、LOG 和 TXT 文件`;
	}
	if (file.size <= 0) return "不能上传空文件";
	const isExcel = extension === ".xls" || extension === ".xlsx";
	const limit = isExcel ? MAX_EXCEL_SIZE : MAX_FILE_SIZE;
	if (file.size > limit) return isExcel ? "Excel 文件不能超过 20MB" : "文本/JSON/日志文件不能超过 50MB";
	if (file.type && !ALLOWED_FILE_TYPES.has(file.type.toLowerCase())) return "文件 MIME 类型与允许格式不匹配";
	return null;
};

const isLogTextFile = (file: ManagedFileUploadResult | null) => {
	if (!file) return false;
	const ext = file.originalName?.toLowerCase().match(/\.[^.]+$/)?.[0];
	if (ext && LOG_EXTENSIONS.has(ext)) return true;
	const ft = String(file.fileType || "")
		.trim()
		.toLowerCase();
	return ft === "log" || ft === "text" || ft === "txt";
};

type ExtendedFileUploadResult = ManagedFileUploadResult & {
	parseErrorSummary?: string | null;
	malformedLines?: number[];
	logTemplate?: string | null;
};

const formatSheetOption = (sheet: { name: string; rowCount?: number }) =>
	typeof sheet.rowCount === "number" ? `${sheet.name}（${sheet.rowCount} 行）` : sheet.name;

export const describeParsedFile = (file: ManagedFileUploadResult) => {
	const parts = [
		`已解析 ${file.columns.length} 个字段`,
		typeof file.rowCount === "number" ? `${file.rowCount} 行数据` : null,
		file.sheetName ? `工作表“${file.sheetName}”` : null,
	].filter(Boolean);
	return `${parts.join("、")}，密级封存已生成。`;
};

const CLASSIFICATION_OPTIONS = (Object.keys(CLASSIFICATION_LABELS_ZH) as ClassificationLevel[]).map((value) => ({
	value,
	label: `${CLASSIFICATION_LABELS_ZH[value]} · ${value}`,
}));

export function FileAccessStep({
	resMode = false,
	taskId,
	form: _form,
	phase = "source",
	fileUploadResult,
	onFileUploadResultChange,
	uploading,
	userClassificationRank,
	onUpload,
	onSheetChange,
	canSwitchSheet = true,
	targetDataSources = [],
	defaultDestination,
	initialTemplateId,
}: Props) {
	const fileLevel = Form.useWatch("fileClassification", _form);
	const targetDataSourceId = Form.useWatch("targetDataSourceId", _form);
	const structureMode = Form.useWatch("fileStructureMode", _form) || "manual";
	const fileReferenceTable = Form.useWatch("fileReferenceTable", _form);
	const fileTargetTable = Form.useWatch("fileTargetTable", _form);
	const templateRef = Form.useWatch("odsTemplateRef", { form: _form, preserve: true });
	const referenceKey =
		phase === "resource"
			? fileReferenceKey({ fileStructureMode: structureMode, targetDataSourceId, fileReferenceTable }, fileUploadResult)
			: undefined;
	const landingMode = Form.useWatch("fileLandingMode", _form) || "create_new";
	const fileAutoId = Form.useWatch("fileAutoId", _form);
	const selectedLoadMode = Form.useWatch("fileLoadMode", _form);
	const loadMode =
		selectedLoadMode === "replace_scope" ? "replace_scope" : selectedLoadMode === "append" ? "append" : "replace";
	const [selectedTemplate, setSelectedTemplate] = useState<OdsTemplate | null>(null);
	const [savedTemplateFields, setSavedTemplateFields] = useState<{
		key: string;
		columns: TargetSchemaColumn[] | null;
	}>();
	const alignedTemplateKey = useRef("");
	const [tableKeyword, setTableKeyword] = useState("");
	const [tableResults, setTableResults] = useState<TableInfo[]>([]);
	const [targetColumns, setTargetColumns] = useState<TargetSchemaColumn[]>([]);
	const [searchingTables, setSearchingTables] = useState(false);
	const [loadingColumns, setLoadingColumns] = useState(false);
	const [referenceError, setReferenceError] = useState("");
	const latestSelection = useRef(0);
	const appliedSelection = useRef(0);
	const [referenceSelection, setReferenceSelection] = useState(0);
	const [logTemplate, setLogTemplate] = useState<LogParseTemplate>("AUTO");
	const [logRegex, setLogRegex] = useState("");
	const [reparsingLog, setReparsingLog] = useState(false);
	const [logParseMeta, setLogParseMeta] = useState<{
		fileId: string;
		parseErrorSummary?: string | null;
		malformedLines?: number[];
		logTemplate?: string | null;
	} | null>(null);

	const extendedFile = fileUploadResult as ExtendedFileUploadResult | null;
	const activeParseErrorSummary =
		(logParseMeta && fileUploadResult && logParseMeta.fileId === fileUploadResult.fileId
			? logParseMeta.parseErrorSummary
			: undefined) ?? extendedFile?.parseErrorSummary;
	const activeMalformedLines =
		(logParseMeta && fileUploadResult && logParseMeta.fileId === fileUploadResult.fileId
			? logParseMeta.malformedLines
			: undefined) ?? extendedFile?.malformedLines;

	useEffect(() => {
		if (!extendedFile?.fileId) return;
		if (extendedFile.logTemplate) {
			setLogTemplate(extendedFile.logTemplate as LogParseTemplate);
		}
		if (typeof extendedFile.logRegex === "string" && extendedFile.logRegex) {
			setLogRegex(extendedFile.logRegex);
		}
	}, [extendedFile?.fileId, extendedFile?.logTemplate, extendedFile?.logRegex]);

	const handleReparseLog = async () => {
		if (!fileUploadResult?.fileId) return;
		const effectiveRegex = logTemplate === "CUSTOM_REGEX" ? logRegex.trim() : undefined;
		if (logTemplate === "CUSTOM_REGEX" && !effectiveRegex) {
			message.warning("请输入自定义日志正则表达式");
			return;
		}
		setReparsingLog(true);
		try {
			const parsed = await parseUploadedFileWithLog({
				fileId: fileUploadResult.fileId,
				originalName: fileUploadResult.originalName,
				previewLimit: 20,
				logTemplate,
				logRegex: effectiveRegex,
			});
			const resolvedTemplate = parsed.logTemplate || logTemplate;
			setLogParseMeta({
				fileId: fileUploadResult.fileId,
				parseErrorSummary: parsed.parseErrorSummary,
				malformedLines: parsed.malformedLines,
				logTemplate: resolvedTemplate,
			});
			onFileUploadResultChange({
				...fileUploadResult,
				fileType: parsed.fileType || fileUploadResult.fileType || "log",
				columns: Array.isArray(parsed.columns) ? parsed.columns : fileUploadResult.columns,
				rowCount: typeof parsed.rowCount === "number" ? parsed.rowCount : fileUploadResult.rowCount,
				errorCount: typeof parsed.errorCount === "number" ? parsed.errorCount : fileUploadResult.errorCount,
				preview: Array.isArray(parsed.preview) ? parsed.preview : fileUploadResult.preview,
				logTemplate: resolvedTemplate,
				logRegex: effectiveRegex,
				parseErrorSummary: parsed.parseErrorSummary ?? null,
				malformedLines: Array.isArray(parsed.malformedLines) ? parsed.malformedLines : [],
			});
			message.success("日志解析模板已应用");
		} catch (cause) {
			const msg =
				(cause as { response?: { data?: { message?: string } } })?.response?.data?.message ||
				(cause instanceof Error ? cause.message : "日志重新解析失败");
			message.error(msg);
		} finally {
			setReparsingLog(false);
		}
	};

	const templateKey = templateRef ? `${templateRef.templateId}:${templateRef.revision}` : "";
	const hasSelectedTemplate = Boolean(
		templateRef &&
			selectedTemplate?.id === templateRef.templateId &&
			selectedTemplate.revision === templateRef.revision,
	);

	useEffect(() => {
		if (phase !== "resource" || structureMode !== "manual" || !templateRef || hasSelectedTemplate) return;
		let active = true;
		void getOdsTemplateRevision(templateRef).then(
			(template) => {
				if (active)
					setSavedTemplateFields({ key: templateKey, columns: template ? odsTemplateSchemaColumns(template) : null });
			},
			() => {
				if (active) setSavedTemplateFields({ key: templateKey, columns: null });
			},
		);
		return () => {
			active = false;
		};
	}, [phase, structureMode, templateRef, templateKey, hasSelectedTemplate]);

	useEffect(() => {
		if (phase !== "resource" || structureMode !== "reference_existing" || !targetDataSourceId) return;
		const keyword = tableKeyword.trim();
		if (keyword.length < 2) {
			setTableResults([]);
			setSearchingTables(false);
			return;
		}
		let active = true;
		const timer = window.setTimeout(() => {
			setSearchingTables(true);
			void listTables(targetDataSourceId, { keyword, limit: 20 })
				.then((tables) => {
					if (active) setTableResults((Array.isArray(tables) ? tables : []).filter(isSelectableLakeTable));
				})
				.catch(() => {
					if (active) {
						setTableResults([]);
						message.error("目标表结构搜索失败");
					}
				})
				.finally(() => {
					if (active) setSearchingTables(false);
				});
		}, 300);
		return () => {
			active = false;
			window.clearTimeout(timer);
		};
	}, [phase, structureMode, tableKeyword, targetDataSourceId]);

	const updateFileColumns = (columns: ManagedFileColumn[]) => {
		if (fileUploadResult) onFileUploadResultChange({ ...fileUploadResult, columns });
	};

	const templateAlignKey =
		phase === "resource" && hasSelectedTemplate && selectedTemplate && fileUploadResult
			? `${selectedTemplate.id}:${selectedTemplate.revision}:${fileUploadResult.fileId}:${fileUploadResult.sheetIndex ?? ""}`
			: "";

	// biome-ignore lint/correctness/useExhaustiveDependencies: templateAlignKey captures template + file identity.
	useEffect(() => {
		if (
			!templateAlignKey ||
			templateAlignKey === alignedTemplateKey.current ||
			!selectedTemplate ||
			!fileUploadResult
		) {
			return;
		}
		alignedTemplateKey.current = templateAlignKey;
		updateFileColumns(alignFileColumnsToOdsTemplate(fileUploadResult.columns, selectedTemplate));
	}, [templateAlignKey]);

	const handleTemplateSelected = (template: OdsTemplate | null) => {
		setSelectedTemplate(template);
		if (template) {
			if (fileUploadResult) {
				alignedTemplateKey.current = `${template.id}:${template.revision}:${fileUploadResult.fileId}:${fileUploadResult.sheetIndex ?? ""}`;
				updateFileColumns(alignFileColumnsToOdsTemplate(fileUploadResult.columns, template));
			}
		} else {
			alignedTemplateKey.current = "";
		}
	};

	const selectReferenceTable = (qualifiedTable: string) => {
		setSelectedTemplate(null);
		alignedTemplateKey.current = "";
		_form.setFieldsValue({
			odsTemplateRef: undefined,
			fileReferenceTable: qualifiedTable,
			fileTargetTable: qualifiedTable,
			fileVerifiedReferenceKey: undefined,
			fileRecreateConfirmed: false,
		});
		setReferenceSelection(++latestSelection.current);
	};

	// biome-ignore lint/correctness/useExhaustiveDependencies: referenceKey includes the data source, reference table and immutable file identity; column edits must not refetch the schema.
	useEffect(() => {
		setLoadingColumns(false);
		setReferenceError("");
		if (!referenceKey || !targetDataSourceId || !fileReferenceTable || !fileUploadResult) return;
		_form.setFieldValue("fileVerifiedReferenceKey", undefined);
		setTargetColumns([]);
		const [schema, table] = fileReferenceTable.split(".");
		if (!schema || !table) {
			setReferenceError("目标表标识无效，请重新选择已有湖表");
			return;
		}
		let active = true;
		const isCurrent = () =>
			active &&
			latestSelection.current === referenceSelection &&
			fileReferenceKey(_form.getFieldsValue(true), fileUploadResult) === referenceKey;
		const showReadFailure = () => {
			if (isCurrent()) setReferenceError("读取目标表字段失败，请重新选择已有湖表");
		};
		setLoadingColumns(true);
		void listColumns(targetDataSourceId, schema, table)
			.then((columns) => {
				if (!isCurrent()) return;
				if (!Array.isArray(columns) || !columns.length) {
					showReadFailure();
					return;
				}
				const schemaColumns = columns.map((column) => ({
					...column,
					ordinalPosition: Number(column.ordinalPosition) || undefined,
				}));
				setTargetColumns(schemaColumns);
				if (referenceSelection !== appliedSelection.current) {
					appliedSelection.current = referenceSelection;
					updateFileColumns(
						applyTargetSchemaTemplate(fileUploadResult.columns, fileMappingTargets(schemaColumns, fileAutoId)),
					);
				}
				_form.setFieldValue("fileVerifiedReferenceKey", referenceKey);
			}, showReadFailure)
			.finally(() => {
				if (isCurrent()) setLoadingColumns(false);
			});
		return () => {
			active = false;
		};
	}, [_form, referenceKey, referenceSelection]);

	const classificationOptions = CLASSIFICATION_OPTIONS.map((option) => ({
		...option,
		disabled:
			userClassificationRank === undefined ||
			(classificationRank(option.value) ?? Number.POSITIVE_INFINITY) > userClassificationRank,
	}));

	if (phase === "resource") {
		const destinationAvailable = Boolean(
			defaultDestination?.available && defaultDestination.writerTypeReady && defaultDestination.writerConfigReady,
		);
		const restoredTemplate = savedTemplateFields?.key === templateKey ? savedTemplateFields : undefined;
		const effectiveTargetColumns = fileMappingTargets(
			structureMode === "reference_existing"
				? targetColumns
				: hasSelectedTemplate && selectedTemplate
					? odsTemplateSchemaColumns(selectedTemplate)
					: restoredTemplate?.columns || [],
			fileAutoId,
		);
		const lockToTargetColumns = Boolean(
			structureMode === "reference_existing" &&
				fileReferenceTable &&
				landingMode === "create_new" &&
				fileTargetTable?.trim() === fileReferenceTable,
		);

		return (
			<div className="space-y-5">
				<Typography.Title level={4} className="!mb-0">
					定义文件落地资源
				</Typography.Title>
				<Alert
					type="info"
					showIcon
					message="接入保留文件原值，ODS 表由数据集成维护"
					description={
						<>
							可直接填写目标表名、选用目标库已有湖表，或按 ODS
							模板建表与对齐字段；金额换算、码值转换、异常行处理和去重在模型工作台统一配置。
							<Typography.Link href="/data-modeling/dimensions/workbench" target="_blank" rel="noopener noreferrer">
								打开模型工作台
							</Typography.Link>
						</>
					}
				/>
				<Alert
					showIcon
					type={destinationAvailable ? "success" : "warning"}
					message={destinationAvailable ? "平台目标数据湖可用" : "平台目标数据湖不可用"}
					description={[
						defaultDestination?.destinationName,
						defaultDestination?.writerType,
						defaultDestination?.message,
					]
						.filter(Boolean)
						.join(" · ")}
				/>
				<Form.Item
					name="targetDataSourceId"
					label="目标数据源"
					rules={[{ required: true, message: "请选择目标数据源" }]}
				>
					<Select
						showSearch
						optionFilterProp="label"
						onChange={() => {
							appliedSelection.current = latestSelection.current;
							_form.setFieldsValue({
								fileReferenceTable: undefined,
								fileVerifiedReferenceKey: undefined,
								fileRecreateConfirmed: false,
							});
							setTargetColumns([]);
							setTableResults([]);
						}}
						options={targetDataSources.map((item) => ({
							label: `${item.name}${item.recommended ? " · 推荐" : ""} · ${item.type}`,
							value: item.id,
						}))}
					/>
				</Form.Item>
				<Form.Item
					name="fileLoadMode"
					label="写入方式"
					extra={landingMode === "recreate_existing" ? undefined : LOAD_MODE_HELP[loadMode]}
				>
					<Radio.Group
						onChange={(event) => {
							if (event.target.value !== "replace" && landingMode === "recreate_existing") {
								_form.setFieldsValue({ fileLandingMode: "create_new", fileRecreateConfirmed: false });
							}
						}}
						options={[
							{
								label: landingMode === "recreate_existing" ? "替换原表全部数据" : "替换本任务数据（默认）",
								value: "replace",
							},
							{ label: "按业务范围和期次替换", value: "replace_scope" },
							{ label: "追加新增文件", value: "append" },
						]}
					/>
				</Form.Item>
				<FileScopeFields form={_form} taskId={taskId} file={fileUploadResult} />
				<div>
					<Typography.Text strong>字段结构定义</Typography.Text>
					<Form.Item name="fileStructureMode" className="mt-2">
						<Radio.Group
							onChange={(event) => {
								if (event.target.value === "manual") {
									appliedSelection.current = latestSelection.current;
									_form.setFieldsValue({
										fileReferenceTable: undefined,
										fileVerifiedReferenceKey: undefined,
										fileLandingMode: "create_new",
										fileRecreateConfirmed: false,
									});
									if (!selectedTemplate) setTargetColumns([]);
								} else {
									setSelectedTemplate(null);
									alignedTemplateKey.current = "";
									_form.setFieldsValue({ odsTemplateRef: undefined });
								}
							}}
							options={[
								{ label: "自行编辑 / 按 ODS 模板对齐", value: "manual" },
								{ label: "选用已有湖表并对齐字段", value: "reference_existing" },
							]}
						/>
					</Form.Item>
				</div>
				{structureMode === "manual" ? (
					<>
						<OdsTemplateBindingPicker
							form={_form}
							compact
							initialTemplateId={initialTemplateId}
							onTemplateSelected={handleTemplateSelected}
						/>
						{!hasSelectedTemplate && restoredTemplate?.columns === null ? (
							<Alert type="warning" showIcon message="已保存的模板版本字段暂不可用，可继续手动调整现有映射。" />
						) : null}
					</>
				) : null}
				{structureMode === "reference_existing" ? (
					<Form.Item
						name="fileReferenceTable"
						label="目标库已有湖表"
						rules={[
							{ required: true, message: "请选择已有表结构" },
							{
								validator: async () => {
									if (
										!lockToTargetColumns ||
										_form.getFieldValue("fileVerifiedReferenceKey") !== referenceKey ||
										!fileUploadResult
									)
										return;
									const names = new Set(effectiveTargetColumns.map((column) => column.name));
									const unmappedIndex = fileUploadResult.columns.findIndex((column) => !names.has(column.name.trim()));
									if (unmappedIndex >= 0) throw new Error(`第 ${unmappedIndex + 1} 列请选择目标表中的字段`);
								},
							},
						]}
						validateStatus={referenceError ? "error" : undefined}
						extra={
							referenceError ||
							"选表后自动对齐字段，可按字段名或描述搜索并改选。模型产出表与系统内部表不可作为接入目标。"
						}
					>
						<Select
							showSearch
							filterOption={false}
							loading={searchingTables || loadingColumns}
							placeholder="至少输入 2 个字符搜索目标库已有表，例如：ods_ 或 customer"
							onSearch={setTableKeyword}
							onSelect={selectReferenceTable}
							options={tableResults.map((table) => ({
								label: `${table.schema}.${table.name}`,
								value: `${table.schema}.${table.name}`,
							}))}
						/>
					</Form.Item>
				) : null}
				<Form.Item name="fileLandingMode" label="落地方式">
					<Radio.Group
						onChange={(event) => {
							_form.setFieldValue("fileRecreateConfirmed", false);
							if (event.target.value === "recreate_existing") {
								const reference = _form.getFieldValue("fileReferenceTable");
								if (reference) _form.setFieldValue("fileTargetTable", reference);
							}
						}}
						options={[
							{ label: "标准落库（自动建表 / 已有表兼容写入）", value: "create_new" },
							{
								label: "全量重建原表",
								value: "recreate_existing",
								disabled: structureMode !== "reference_existing" || loadMode !== "replace",
							},
						]}
					/>
				</Form.Item>
				<Form.Item
					name="fileTargetTable"
					label="完整目标表名"
					rules={[{ required: true, message: "请输入完整目标表名" }]}
					extra={
						lockToTargetColumns
							? "直接写入所选湖表。请为每个文件列选择一个可写的目标字段。"
							: "可使用 table 或 schema.table；若表已存在（模型产出表和系统内部表除外），系统将自动补齐缺少的可空列并按所选写入方式入湖。"
					}
				>
					<Input
						disabled={landingMode === "recreate_existing"}
						onChange={() => _form.setFieldValue("fileRecreateConfirmed", false)}
						placeholder="例如：public.ods_customer"
					/>
				</Form.Item>
				{landingMode === "recreate_existing" ? (
					<Alert
						type="error"
						showIcon
						message="全量重建会替换原表全部数据"
						description="文件先写入临时表并校验。通过后重建原表及平台确认可恢复的下游 STG 视图，用本次文件替换原表全部数据，包括其他任务写入的记录。遇到无法恢复的依赖对象或执行失败时，原表、数据和视图都会保留。"
						action={
							<Form.Item name="fileRecreateConfirmed" valuePropName="checked" noStyle>
								<Checkbox>我已确认全量重建原表</Checkbox>
							</Form.Item>
						}
					/>
				) : null}
				<Form.Item name="fileAutoId" label="自动增加主键" valuePropName="checked">
					<Switch />
				</Form.Item>
				{fileUploadResult ? (
					<>
						<Alert
							type="info"
							showIcon
							message={[
								fileUploadResult.originalName,
								fileUploadResult.sheetName ? `工作表 ${fileUploadResult.sheetName}` : null,
								typeof fileUploadResult.rowCount === "number" ? `${fileUploadResult.rowCount} 行` : null,
								`${fileUploadResult.columns.length} 列`,
							]
								.filter(Boolean)
								.join(" · ")}
						/>
						<FileFieldMappingEditor
							key={`${fileUploadResult.fileId}:${fileUploadResult.sheetIndex ?? ""}:${referenceKey || templateKey}:${lockToTargetColumns}`}
							columns={fileUploadResult.columns}
							targetColumns={effectiveTargetColumns}
							lockToTargetColumns={lockToTargetColumns}
							loadingTargetColumns={loadingColumns}
							fileAutoId={fileAutoId}
							preview={fileUploadResult.preview}
							onChange={updateFileColumns}
						/>
						<FileSourceRowLookup key={fileUploadResult.fileId} file={fileUploadResult} disabled={uploading} />
					</>
				) : null}
			</div>
		);
	}

	return (
		<div className="space-y-5">
			<Typography.Title level={4} className="!mb-0">
				{resMode ? "设计仿真数据核对" : "上传离线文件"}
			</Typography.Title>
			<div className="grid gap-4 md:grid-cols-2">
				<Form.Item
					hidden={resMode}
					name="name"
					label="任务名称"
					rules={[{ required: true, message: "请输入任务名称" }]}
				>
					<Input placeholder="例如：客户清单导入" />
				</Form.Item>
				<Form.Item
					name="fileClassification"
					label="数据密级"
					rules={[
						{ required: true, message: "请选择数据密级" },
						{
							validator: async (_rule, value) => {
								const selectedRank = classificationRank(value);
								if (userClassificationRank === undefined) {
									throw new Error("当前用户密级未下发，不能选择数据密级");
								}
								if (selectedRank === undefined || selectedRank > userClassificationRank) {
									throw new Error("所选数据密级超出当前用户权限");
								}
							},
						},
					]}
				>
					<Select
						disabled={uploading || userClassificationRank === undefined}
						options={classificationOptions}
						onChange={() => {
							if (fileUploadResult) onFileUploadResultChange(null);
						}}
					/>
				</Form.Item>
			</div>
			{resMode ? (
				<ResUploadQueue
					targets={targetDataSources}
					key={`${fileLevel}-${userClassificationRank}`}
					level={fileLevel}
					userRank={userClassificationRank}
					validateFile={(file) => validateOfflineFile(file, true)}
				/>
			) : (
				<>
					<Form.Item name="description" label="用途说明">
						<Input.TextArea rows={2} />
					</Form.Item>
					<Space direction="vertical" size={10} className="w-full">
						{userClassificationRank === undefined ? (
							<Alert type="error" showIcon message="当前用户密级未下发，已禁止文件上传" />
						) : null}
						<SecureUpload
							secretModule
							userClassificationRank={userClassificationRank}
							accept=".xlsx,.xls,.csv,.json,.jsonl,.ndjson,.log,.txt"
							showUploadList={false}
							disabled={uploading || userClassificationRank === undefined}
							beforeUpload={(file) => {
								const validationError = validateOfflineFile(file as File);
								if (!validationError) return true;
								message.error(validationError);
								return AntdUpload.LIST_IGNORE;
							}}
							customRequest={({ file, onSuccess, onError }) => {
								void onUpload(file as File)
									.then(() => onSuccess?.({}))
									.catch((error: unknown) => {
										const uploadError = error instanceof Error ? error : new Error("文件上传失败");
										onError?.(uploadError);
									});
							}}
						>
							<Button type="primary" loading={uploading} disabled={userClassificationRank === undefined}>
								选择并上传文件
							</Button>
						</SecureUpload>
						<Typography.Text type="secondary">
							支持 CSV / JSON / JSONL / NDJSON / LOG / TXT（最大 50MB）、XLS / XLSX（最大 20MB）
						</Typography.Text>
						<Typography.Text type="secondary">
							Excel 公式只读取文件中已保存的计算结果，不重新计算。请先在 Excel
							中计算并保存；结果缺失或出错时需修正后重新上传。
						</Typography.Text>
					</Space>
					{fileUploadResult ? (
						<Alert
							type="success"
							showIcon
							message={
								<Space>
									<span>{fileUploadResult.originalName}</span>
									<Tag color="blue">{fileUploadResult.classification}</Tag>
								</Space>
							}
							description={describeParsedFile(fileUploadResult)}
						/>
					) : null}

					{fileUploadResult && isLogTextFile(fileUploadResult) ? (
						<div className="space-y-3 rounded-lg border border-slate-200/80 bg-slate-50/70 p-3">
							<Typography.Text strong>日志解析模板</Typography.Text>
							<div className="flex flex-wrap items-center gap-3">
								<Select
									aria-label="日志解析模板"
									value={logTemplate}
									onChange={(value: LogParseTemplate) => setLogTemplate(value)}
									options={LOG_PARSE_TEMPLATE_OPTIONS}
									style={{ minWidth: 240 }}
									disabled={uploading || reparsingLog}
								/>
								{logTemplate === "CUSTOM_REGEX" ? (
									<Input
										aria-label="自定义正则表达式"
										placeholder="例如：^(?<ts>\\S+)\\s+(?<level>\\w+)\\s+(?<msg>.*)$"
										value={logRegex}
										onChange={(event) => setLogRegex(event.target.value)}
										style={{ flex: 1, minWidth: 280 }}
										disabled={uploading || reparsingLog}
									/>
								) : null}
								<Button loading={reparsingLog} disabled={uploading} onClick={() => void handleReparseLog()}>
									应用模板并重新解析
								</Button>
							</div>
						</div>
					) : null}
					{fileUploadResult &&
					(activeParseErrorSummary || (Array.isArray(activeMalformedLines) && activeMalformedLines.length > 0)) ? (
						<Alert
							type="warning"
							showIcon
							message="部分行解析存在异常"
							description={
								<div className="space-y-1">
									{activeParseErrorSummary ? <div>{activeParseErrorSummary}</div> : null}
									{Array.isArray(activeMalformedLines) && activeMalformedLines.length > 0 ? (
										<div>
											异常行号（前 {Math.min(activeMalformedLines.length, 20)} 条）：
											{activeMalformedLines.slice(0, 20).join("、")}
											{activeMalformedLines.length > 20 ? ` 等共 ${activeMalformedLines.length} 行` : ""}
										</div>
									) : null}
								</div>
							}
						/>
					) : null}
					{fileUploadResult && Array.isArray(fileUploadResult.sheets) && fileUploadResult.sheets.length > 1 ? (
						<Form.Item label="工作表" extra={!canSwitchSheet ? "如需切换工作表，请重新选择并上传文件。" : undefined}>
							<Select
								aria-label="选择工作表"
								value={fileUploadResult.sheetIndex}
								disabled={uploading || !canSwitchSheet || !onSheetChange}
								options={fileUploadResult.sheets.map((sheet) => ({
									label: formatSheetOption(sheet),
									value: sheet.index,
								}))}
								onChange={(sheetIndex: number) => {
									if (onSheetChange) void onSheetChange(sheetIndex).catch(() => undefined);
								}}
							/>
						</Form.Item>
					) : null}
					{fileUploadResult ? (
						<FileSourceRowLookup key={fileUploadResult.fileId} file={fileUploadResult} disabled={uploading} />
					) : null}
				</>
			)}
		</div>
	);
}
