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
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import { listColumns, listTables, type TableInfo } from "@/api/sql-workbench";
import { Upload as SecureUpload } from "@/components/upload";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel, classificationRank } from "@/utils/classification";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { FileFieldMappingEditor } from "./FileFieldMappingEditor";
import { FileScopeFields } from "./FileScopeFields";
import { FileSourceRowLookup } from "./FileSourceRowLookup";
import { ModelTargetBindingPicker } from "./ModelTargetBindingPicker";
import { applyTargetSchemaTemplate, type TargetSchemaColumn } from "./shared/fileTargetSchemaMapping";
import {
	alignFileColumnsToModelTarget,
	type ModelFieldLabels,
	modelTargetColumnIssues,
	modelTargetSchemaColumns,
} from "./shared/modelTargetFileColumns";

const LOAD_MODE_HELP = {
	replace_scope: "使用完整文件替换选定业务范围和期次；执行前须核对当前批次并确认覆盖。",
	replace: "每次执行后，本任务以前导入的数据由这次文件的数据替换；其他任务写入同一张表的数据不受影响。",
	append: "保留本任务以前导入的文件；同一文件重新执行时替换其上次写入的行。不自动识别旧记录修改或删除。",
} as const;

type Props = {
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
};

const MAX_FILE_SIZE = 50 * 1024 * 1024;
const MAX_EXCEL_SIZE = 20 * 1024 * 1024;
const ALLOWED_FILE_TYPES = new Set([
	"text/csv",
	"application/csv",
	"text/plain",
	"application/vnd.ms-excel",
	"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
	"application/wps-office.xlsx",
	"application/zip",
	"application/octet-stream",
]);

export const validateOfflineFile = (file: File) => {
	const extension = file.name.toLowerCase().match(/\.[^.]+$/)?.[0];
	if (extension !== ".csv" && extension !== ".xlsx" && extension !== ".xls") return "仅支持 CSV、XLS 和 XLSX 文件";
	if (file.size <= 0) return "不能上传空文件";
	const limit = extension === ".csv" ? MAX_FILE_SIZE : MAX_EXCEL_SIZE;
	if (file.size > limit) return extension === ".csv" ? "CSV 文件不能超过 50MB" : "Excel 文件不能超过 20MB";
	if (file.type && !ALLOWED_FILE_TYPES.has(file.type.toLowerCase())) return "文件 MIME 类型与允许格式不匹配";
	return null;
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
}: Props) {
	const targetDataSourceId = Form.useWatch("targetDataSourceId", _form);
	const structureMode = Form.useWatch("fileStructureMode", _form) || "manual";
	const landingMode = Form.useWatch("fileLandingMode", _form) || "create_new";
	const selectedLoadMode = Form.useWatch("fileLoadMode", _form);
	const loadMode =
		selectedLoadMode === "replace_scope" ? "replace_scope" : selectedLoadMode === "append" ? "append" : "replace";
	const modelTarget = Form.useWatch("modelTarget", {
		form: _form,
		preserve: true,
	}) as AccessPlanFormValues["modelTarget"];
	const appendToModel =
		Boolean(Form.useWatch("fileAppendToModel", { form: _form, preserve: true })) || Boolean(modelTarget);
	const [modelLabels, setModelLabels] = useState<ModelFieldLabels>({});
	const alignedKey = useRef("");
	const [tableKeyword, setTableKeyword] = useState("");
	const [tableResults, setTableResults] = useState<TableInfo[]>([]);
	const [targetColumns, setTargetColumns] = useState<TargetSchemaColumn[]>([]);
	const [searchingTables, setSearchingTables] = useState(false);
	const [loadingColumns, setLoadingColumns] = useState(false);
	useEffect(() => {
		if (modelTarget)
			_form.setFieldsValue({
				fileAppendToModel: true,
				fileTargetTable: `${modelTarget.schemaName}.${modelTarget.tableName}`,
				fileAutoId: false,
				fileLandingMode: "create_new",
				fileRecreateConfirmed: false,
			});
	}, [_form, modelTarget]);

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
					if (active) setTableResults(Array.isArray(tables) ? tables : []);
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

	// Match file columns to the bound model by name or Chinese name once per model, file and sheet;
	// later the user's own choices stand.
	const alignKey =
		phase === "resource" && modelTarget && fileUploadResult
			? [
					modelTarget.modelSpecId,
					modelTarget.modelRevision,
					fileUploadResult.fileId,
					fileUploadResult.sheetIndex ?? "",
					Object.keys(modelLabels).length,
				].join(":")
			: "";
	// biome-ignore lint/correctness/useExhaustiveDependencies: alignKey names everything the alignment depends on.
	useEffect(() => {
		if (!alignKey || alignKey === alignedKey.current || !modelTarget || !fileUploadResult) return;
		alignedKey.current = alignKey;
		updateFileColumns(alignFileColumnsToModelTarget(fileUploadResult.columns, modelTarget, modelLabels));
	}, [alignKey]);

	const chooseLandingTarget = (append: boolean) => {
		if (append || !modelTarget) return;
		_form.setFieldsValue({
			modelTarget: undefined,
			modelTargetUnavailable: false,
			fileTargetTable: undefined,
			fileAutoId: true,
			fileStructureMode: "manual",
			fileReferenceTable: undefined,
			fileLandingMode: "create_new",
			fileRecreateConfirmed: false,
		});
		setTargetColumns([]);
		setModelLabels({});
	};

	const selectReferenceTable = async (qualifiedTable: string) => {
		if (!targetDataSourceId || !fileUploadResult) return;
		const separator = qualifiedTable.indexOf(".");
		if (separator <= 0 || separator >= qualifiedTable.length - 1) {
			message.error("目标表标识无效");
			return;
		}
		const schema = qualifiedTable.slice(0, separator);
		const table = qualifiedTable.slice(separator + 1);
		_form.setFieldValue("fileReferenceTable", qualifiedTable);
		if (landingMode === "recreate_existing") _form.setFieldValue("fileTargetTable", qualifiedTable);
		setLoadingColumns(true);
		try {
			const columns = await listColumns(targetDataSourceId, schema, table);
			const schemaColumns = (Array.isArray(columns) ? columns : []).map((column) => ({
				...column,
				ordinalPosition: Number(column.ordinalPosition) || undefined,
			}));
			setTargetColumns(schemaColumns);
			updateFileColumns(applyTargetSchemaTemplate(fileUploadResult.columns, schemaColumns));
		} catch {
			setTargetColumns([]);
			message.error("读取目标表字段失败");
		} finally {
			setLoadingColumns(false);
		}
	};

	const classificationOptions = CLASSIFICATION_OPTIONS.map((option) => ({
		...option,
		disabled:
			userClassificationRank === undefined ||
			(classificationRank(option.value) ?? Number.POSITIVE_INFINITY) > userClassificationRank,
	}));
	if (phase === "resource") {
		const modelIssues =
			modelTarget && fileUploadResult ? modelTargetColumnIssues(fileUploadResult.columns, modelTarget) : [];
		const destinationAvailable = Boolean(
			defaultDestination?.available && defaultDestination.writerTypeReady && defaultDestination.writerConfigReady,
		);
		return (
			<div className="space-y-5">
				<Typography.Title level={4} className="!mb-0">
					定义文件落地资源
				</Typography.Title>
				<Alert
					type="info"
					showIcon
					message="接入保留文件原值"
					description={
						<>
							金额换算、码值转换、异常行处理和去重在模型工作台统一配置。
							<Typography.Link
								href={
									modelTarget?.modelSpecId
										? `/data-modeling/dimensions/workbench?modelSpecId=${encodeURIComponent(modelTarget.modelSpecId)}`
										: "/data-modeling/dimensions/workbench"
								}
								target="_blank"
								rel="noopener noreferrer"
							>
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
				<Form.Item name="fileAppendToModel" label="写入目标">
					<Radio.Group
						onChange={(event) => chooseLandingTarget(Boolean(event.target.value))}
						options={[
							{ label: "新建目标表", value: false },
							{ label: "写入已有模型表", value: true },
						]}
					/>
				</Form.Item>
				<Form.Item name="fileLoadMode" label="写入方式" extra={LOAD_MODE_HELP[loadMode]}>
					<Radio.Group
						onChange={(event) => {
							if (event.target.value !== "replace" && landingMode === "recreate_existing") {
								_form.setFieldsValue({ fileLandingMode: "create_new", fileRecreateConfirmed: false });
							}
						}}
						options={[
							{ label: "替换本任务数据（默认）", value: "replace" },
							{ label: "按业务范围和期次替换", value: "replace_scope" },
							{ label: "追加新增文件", value: "append" },
						]}
					/>
				</Form.Item>
				<FileScopeFields form={_form} taskId={taskId} file={fileUploadResult} />
				{appendToModel ? (
					<ModelTargetBindingPicker form={_form} label="模型表" compact onLabelsChange={setModelLabels} />
				) : null}
				{appendToModel ? null : (
					<>
						<Form.Item
							name="targetDataSourceId"
							label="目标数据源"
							rules={[{ required: true, message: "请选择目标数据源" }]}
						>
							<Select
								showSearch
								optionFilterProp="label"
								onChange={() => {
									_form.setFieldsValue({ fileReferenceTable: undefined, fileRecreateConfirmed: false });
									setTargetColumns([]);
									setTableResults([]);
								}}
								options={targetDataSources.map((item) => ({
									label: `${item.name}${item.recommended ? " · 推荐" : ""} · ${item.type}`,
									value: item.id,
								}))}
							/>
						</Form.Item>
						<div>
							<Typography.Text strong>字段结构定义</Typography.Text>
							<Form.Item name="fileStructureMode" className="mt-2">
								<Radio.Group
									onChange={(event) => {
										if (event.target.value === "manual") {
											_form.setFieldsValue({ fileReferenceTable: undefined, fileRecreateConfirmed: false });
											setTargetColumns([]);
										}
									}}
									options={[
										{ label: "自行编辑", value: "manual" },
										{ label: "引用已有表结构", value: "reference_existing" },
									]}
								/>
							</Form.Item>
						</div>
						{structureMode === "reference_existing" ? (
							<Form.Item
								name="fileReferenceTable"
								label="结构模板表"
								rules={[{ required: true, message: "请选择已有表结构" }]}
							>
								<Select
									showSearch
									filterOption={false}
									loading={searchingTables || loadingColumns}
									placeholder="至少输入 2 个字符，例如：customer 或 project_no"
									onSearch={setTableKeyword}
									onSelect={(value) => void selectReferenceTable(value)}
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
									{ label: "新建目标表", value: "create_new" },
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
							extra="可使用 table 或 schema.table；新建模式下不能与已有目标表重名。"
						>
							<Input disabled={landingMode === "recreate_existing"} placeholder="例如：public.ods_customer" />
						</Form.Item>
						{landingMode === "recreate_existing" ? (
							<Alert
								type="error"
								showIcon
								message="全量重建会先删除原表"
								description="系统执行 DROP TABLE（不带 CASCADE）后按当前字段重建。若后续文件写入失败，原表数据不会自动恢复；存在依赖时操作将直接失败。"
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
					</>
				)}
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
						{modelIssues.length ? (
							<Alert
								type="warning"
								showIcon
								message={`还有 ${modelIssues.length} 处字段需要处理，处理完才能进入下一步`}
								description={
									<ul className="m-0 pl-5">
										{modelIssues.map((issue) => (
											<li key={issue}>{issue}</li>
										))}
									</ul>
								}
							/>
						) : null}
						<FileFieldMappingEditor
							key={fileUploadResult.fileId}
							columns={fileUploadResult.columns}
							targetColumns={modelTarget ? modelTargetSchemaColumns(modelTarget, modelLabels) : targetColumns}
							lockToTargetColumns={Boolean(modelTarget)}
							preview={fileUploadResult.preview}
							onChange={updateFileColumns}
						/>
						<FileSourceRowLookup file={fileUploadResult} disabled={uploading} />
					</>
				) : null}
			</div>
		);
	}

	return (
		<div className="space-y-5">
			<Typography.Title level={4} className="!mb-0">
				上传离线文件
			</Typography.Title>
			<div className="grid gap-4 md:grid-cols-2">
				<Form.Item name="name" label="任务名称" rules={[{ required: true, message: "请输入任务名称" }]}>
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
			<Form.Item name="description" label="用途说明">
				<Input.TextArea rows={2} />
			</Form.Item>
			<Space direction="vertical" size={10}>
				{userClassificationRank === undefined ? (
					<Alert type="error" showIcon message="当前用户密级未下发，已禁止文件上传" />
				) : null}
				<SecureUpload
					secretModule
					userClassificationRank={userClassificationRank}
					accept=".xlsx,.xls,.csv"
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
				<Typography.Text type="secondary">支持 CSV（最大 50MB）、XLS/XLSX（最大 20MB）</Typography.Text>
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
			{fileUploadResult ? <FileSourceRowLookup file={fileUploadResult} disabled={uploading} /> : null}
		</div>
	);
}
