import {
	Alert,
	Upload as AntdUpload,
	Button,
	Checkbox,
	Collapse,
	Input,
	Modal,
	Select,
	Space,
	Steps,
	Table,
	Tag,
	Typography,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useEffect, useMemo, useState } from "react";
import { useNavigate } from "react-router";
import { toast } from "sonner";
import {
	type DefaultDestinationStatus,
	ingestionTaskAPI,
	type ManagedFileUploadResult,
} from "@/api/ingestion";
import {
	listOdsTemplates,
	type OdsTemplate,
	odsTemplateQualifiedTableName,
	toOdsTemplateRef,
} from "@/api/odsTemplateApi";
import { createIngestionTask } from "@/api/platformApi";
import dataSourcesService, { type DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { Upload as SecureUpload } from "@/components/upload";
import { useUserInfo } from "@/store/userStore";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel, classificationRank } from "@/utils/classification";
import { toAdmissionFile, toManagedFile } from "./accessManagedFile";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { buildAccessPlanCreateRequest } from "./accessPlanPayload";
import { evaluateTargetInspection } from "./accessTargetInspect";
import { validateOfflineFile } from "./FileAccessStep";
import {
	type BatchColumnPlan,
	buildBatchColumnPlans,
	MAX_BATCH_TEMPLATE_FILES,
	matchFileToOdsTemplates,
	resolveBatchFinalColumns,
} from "./shared/odsTemplateBatchMatcher";
import { odsTemplateBusinessColumns } from "./shared/odsTemplateColumns";
import { resolveCreatedTaskId } from "./shared/transformCreateAsyncRun.helpers";
import { uploadTransformFileWithAdmission } from "./shared/transformCreateFileFlow.helpers";
import { resolveUserClassificationRank, safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

type Props = {
	open: boolean;
	onClose: () => void;
	onCreated: () => void;
};

type BatchItem = {
	key: string;
	file: ManagedFileUploadResult;
	templateId: string | null;
	matchReason: string;
	taskName: string;
	targetTable: string;
	loadMode: "replace" | "append";
	included: boolean;
	columnPlans: BatchColumnPlan[];
	missingRequiredCount: number;
	unmatchedExtraCount: number;
};

type CreatedResultItem = {
	key: string;
	taskName: string;
	targetTable: string;
	taskId?: number;
	pendingAdmitTaskId?: number;
	error?: string;
};

const CLASSIFICATION_OPTIONS = (Object.keys(CLASSIFICATION_LABELS_ZH) as ClassificationLevel[]).map((value) => ({
	value,
	label: `${CLASSIFICATION_LABELS_ZH[value]} · ${value}`,
}));

const defaultTaskNameFor = (file: ManagedFileUploadResult, template?: OdsTemplate | null) => {
	const base = file.originalName.replace(/\.[^.]+$/, "");
	const sheet = file.sheetName ? `-${file.sheetName}` : "";
	if (template?.displayName) return `${template.displayName}（${base}${sheet}）`;
	return `${base}${sheet}接入`;
};

export function BatchTemplateImportModal({ open, onClose, onCreated }: Props) {
	const navigate = useNavigate();
	const userInfo = useUserInfo() as ({ username?: string; login?: string } & Record<string, unknown>) | null;
	const userClassificationRank = useMemo(() => resolveUserClassificationRank(userInfo), [userInfo]);

	const [step, setStep] = useState<0 | 1 | 2>(0);
	const [loadingMeta, setLoadingMeta] = useState(false);
	const [templates, setTemplates] = useState<OdsTemplate[]>([]);
	const [selectedTemplateIds, setSelectedTemplateIds] = useState<string[]>([]);
	const [targetDataSources, setTargetDataSources] = useState<DataSourceSelectionItem[]>([]);
	const [targetDataSourceId, setTargetDataSourceId] = useState<string>("");
	const [defaultDestination, setDefaultDestination] = useState<DefaultDestinationStatus | null>(null);
	const [classification, setClassification] = useState<ClassificationLevel>("INTERNAL");
	const [uploading, setUploading] = useState(false);
	const [items, setItems] = useState<BatchItem[]>([]);
	const [submitting, setSubmitting] = useState(false);
	const [inspectError, setInspectError] = useState("");
	const [inspectNotice, setInspectNotice] = useState("");
	const [results, setResults] = useState<CreatedResultItem[]>([]);

	useEffect(() => {
		if (!open) return;
		let active = true;
		setStep(0);
		setItems([]);
		setResults([]);
		setInspectError("");
		setInspectNotice("");
		setLoadingMeta(true);
		void Promise.all([
			listOdsTemplates().catch(() => [] as OdsTemplate[]),
			dataSourcesService.selections({ capability: "DBT_TARGET" }),
			ingestionTaskAPI.getDefaultDestinationStatus(),
		])
			.then(([tplList, targetSelections, destStatus]) => {
				if (!active) return;
				setTemplates(Array.isArray(tplList) ? tplList : []);
				const targets = Array.isArray(targetSelections?.items) ? targetSelections.items : [];
				setTargetDataSources(targets);
				setTargetDataSourceId(targetSelections?.defaultDataSourceId || targets[0]?.id || "");
				setDefaultDestination(destStatus || null);
			})
			.catch(() => {
				if (active) toast.error("批量接入初始化失败，请重试");
			})
			.finally(() => {
				if (active) setLoadingMeta(false);
			});
		return () => {
			active = false;
		};
	}, [open]);

	const selectedTemplates = useMemo(() => {
		if (!selectedTemplateIds.length) return templates;
		const idSet = new Set(selectedTemplateIds);
		return templates.filter((item) => idSet.has(item.id));
	}, [selectedTemplateIds, templates]);

	const templateById = useMemo(() => new Map(templates.map((item) => [item.id, item])), [templates]);

	const buildBatchItem = (uploaded: ManagedFileUploadResult): BatchItem => {
		const match = matchFileToOdsTemplates(uploaded, selectedTemplates);
		const tpl = match.templateId ? templateById.get(match.templateId) || null : null;
		const { plans, missingRequiredColumns, unmatchedExtraCount } = buildBatchColumnPlans(uploaded.columns, tpl);
		return {
			key: `${uploaded.fileId}:${uploaded.sheetIndex ?? 0}`,
			file: uploaded,
			templateId: tpl?.id || null,
			matchReason: match.reason,
			taskName: defaultTaskNameFor(uploaded, tpl),
			targetTable: tpl ? odsTemplateQualifiedTableName(tpl) : uploaded.suggestedTableName || "",
			loadMode: "replace",
			included: Boolean(tpl),
			columnPlans: plans,
			missingRequiredCount: missingRequiredColumns.length,
			unmatchedExtraCount,
		};
	};

	const handleUploadFile = async (file: File) => {
		if (items.length >= MAX_BATCH_TEMPLATE_FILES) {
			toast.error(`单次最多批量处理 ${MAX_BATCH_TEMPLATE_FILES} 个文件，请分批接入`);
			return;
		}
		if (userClassificationRank === undefined) {
			toast.error("当前用户密级未下发，禁止上传文件");
			return;
		}
		setUploading(true);
		try {
			const uploaded = toManagedFile(
				await uploadTransformFileWithAdmission({
					file,
					classification,
					previewLimit: 5,
					uploadAndParse: async (upload, opts) => toAdmissionFile(await ingestionTaskAPI.uploadAndParseFile(upload, opts)),
				}),
			);
			const nextItem = buildBatchItem(uploaded);
			setItems((prev) => [...prev, nextItem]);
			toast.success(`已解析 ${file.name}`);
		} catch (error) {
			toast.error(safeAccessPlanErrorMessage(error, `文件 ${file.name} 上传解析失败`));
			throw error;
		} finally {
			setUploading(false);
		}
	};

	const reassignTemplate = (itemKey: string, nextTemplateId: string | null) => {
		setItems((prev) =>
			prev.map((item) => {
				if (item.key !== itemKey) return item;
				const tpl = nextTemplateId ? templateById.get(nextTemplateId) || null : null;
				const { plans, missingRequiredColumns, unmatchedExtraCount } = buildBatchColumnPlans(item.file.columns, tpl);
				return {
					...item,
					templateId: tpl?.id || null,
					matchReason: tpl ? "手动指定模板" : "未指定模板",
					taskName: defaultTaskNameFor(item.file, tpl),
					targetTable: tpl ? odsTemplateQualifiedTableName(tpl) : item.targetTable,
					included: Boolean(tpl),
					columnPlans: plans,
					missingRequiredCount: missingRequiredColumns.length,
					unmatchedExtraCount,
				};
			}),
		);
	};

	const updateItem = (itemKey: string, patch: Partial<BatchItem>) => {
		setItems((prev) => prev.map((item) => (item.key === itemKey ? { ...item, ...patch } : item)));
	};

	const updateColumnPlan = (itemKey: string, sourceIndex: number, patch: Partial<BatchColumnPlan>) => {
		setItems((prev) =>
			prev.map((item) => {
				if (item.key !== itemKey) return item;
				const tpl = item.templateId ? templateById.get(item.templateId) || null : null;
				const nextPlans = item.columnPlans.map((plan) =>
					plan.sourceIndex === sourceIndex ? { ...plan, ...patch } : plan,
				);
				const mappedNames = new Set(
					nextPlans.filter((p) => p.action === "map" && p.matchedTemplateColumn).map((p) => p.matchedTemplateColumn!),
				);
				const missingRequiredCount = tpl
					? odsTemplateBusinessColumns(tpl).filter(
							(col) => col.nullable === false && !col.primaryKey && !col.defaultValue && !mappedNames.has(col.name.trim()),
						).length
					: 0;
				const unmatchedExtraCount = nextPlans.filter((p) => p.action !== "map" && p.action !== "ignore").length;
				return { ...item, columnPlans: nextPlans, missingRequiredCount, unmatchedExtraCount };
			}),
		);
	};

	const activeItems = items.filter((item) => item.included);

	const handleProceedToPairing = () => {
		if (!targetDataSourceId) {
			toast.error("请选择目标数据源");
			return;
		}
		if (!items.length) {
			toast.error("请至少上传一份 Excel 或 CSV 文件");
			return;
		}
		// Re-run matching against the currently selected templates for any item not yet manually edited.
		setItems((prev) =>
			prev.map((item) => {
				if (item.templateId && selectedTemplates.some((t) => t.id === item.templateId)) return item;
				return buildBatchItem(item.file);
			}),
		);
		setStep(1);
	};

	const executeBatchItems = async (targetItems: BatchItem[], previousByKey?: Map<string, CreatedResultItem>) => {
		const selectedTarget = targetDataSources.find((item) => item.id === targetDataSourceId);
		const owner = userInfo?.username || userInfo?.login;
		const batchResults: CreatedResultItem[] = [];

		for (const item of targetItems) {
			const previous = previousByKey?.get(item.key);
			const tpl = item.templateId ? templateById.get(item.templateId) || null : null;
			const finalColumns = resolveBatchFinalColumns(item.file.columns, item.columnPlans, tpl);
			if (!finalColumns.length) {
				batchResults.push({
					key: item.key,
					taskName: item.taskName,
					targetTable: item.targetTable,
					error: "没有可保留的列，无法生成接入任务",
				});
				continue;
			}
			const fileWithAlignedColumns: ManagedFileUploadResult = {
				...item.file,
				columns: finalColumns,
			};
			const formValues: AccessPlanFormValues = {
				name: item.taskName.trim() || item.file.originalName,
				description: tpl ? `按 ODS 模板 ${tpl.code}（v${tpl.revision}）批量创建` : "批量文件接入",
				targetDataSourceId,
				tableSelectionMode: "manual",
				selectedTables: [],
				syncMode: "full_refresh",
				scheduleType: "manual",
				airflowEnabled: true,
				runNow: false,
				apiMethod: "GET",
				fileClassification: classification,
				fileTargetTable: item.targetTable.trim(),
				fileStructureMode: "manual",
				fileLandingMode: "create_new",
				fileLoadMode: item.loadMode,
				fileRecreateConfirmed: false,
				fileAutoId: !tpl,
				odsTemplateRef: tpl ? toOdsTemplateRef(tpl) : undefined,
			};
			let createdId = previous?.pendingAdmitTaskId;
			try {
				if (!createdId) {
					const payload = buildAccessPlanCreateRequest({
						kind: "file",
						values: formValues,
						owner,
						defaultDestination,
						selectedTarget,
						fileUploadResult: fileWithAlignedColumns,
					});
					const created = await createIngestionTask(payload);
					const parsedId = Number(resolveCreatedTaskId(created));
					if (!Number.isSafeInteger(parsedId) || parsedId <= 0) {
						batchResults.push({
							key: item.key,
							taskName: formValues.name,
							targetTable: item.targetTable.trim(),
							error: "返回任务编号无效",
						});
						continue;
					}
					createdId = parsedId;
				}
				await ingestionTaskAPI.admitTask(createdId);
				batchResults.push({
					key: item.key,
					taskName: formValues.name,
					targetTable: item.targetTable.trim(),
					taskId: createdId,
				});
			} catch (error) {
				batchResults.push({
					key: item.key,
					taskName: formValues.name,
					targetTable: item.targetTable.trim(),
					pendingAdmitTaskId: createdId,
					error: safeAccessPlanErrorMessage(error, createdId ? `任务 #${createdId} 生效失败` : "创建或生效失败"),
				});
			}
		}
		return batchResults;
	};

	const handleBatchGenerate = async () => {
		setInspectError("");
		setInspectNotice("");
		if (!activeItems.length) {
			toast.error("请至少勾选一项已配对的文件");
			return;
		}
		const missingTable = activeItems.find((item) => !item.targetTable.trim());
		if (missingTable) {
			toast.error(`“${missingTable.file.originalName}”缺少目标表名`);
			return;
		}
		setSubmitting(true);
		try {
			const targets = [...new Set(activeItems.map((item) => item.targetTable.trim()))];
			try {
				const inspectResp = await ingestionTaskAPI.inspectTargets({
					targetDataSourceId,
					kind: "file",
					syncMode: "full_refresh",
					landingMode: "create_new",
					targets,
				});
				const verdict = evaluateTargetInspection(inspectResp, {
					kind: "file",
					fileLandingMode: "create_new",
					fileLoadMode: "replace",
				});
				if (verdict.decision === "block") {
					setInspectError(verdict.message);
					return;
				}
				if (verdict.decision === "info") {
					setInspectNotice(verdict.notice);
				}
			} catch {
				setInspectNotice("目标库暂不可达，已跳过保存前目标表预检。");
			}

			const createdResults = await executeBatchItems(activeItems);
			setResults(createdResults);
			setStep(2);
			const successCount = createdResults.filter((r) => r.taskId).length;
			const failedCount = createdResults.filter((r) => r.error).length;
			if (successCount > 0) {
				onCreated();
			}
			if (failedCount > 0) {
				toast.warning(`已建 ${successCount} 个、失败 ${failedCount} 个，可点击“重试失败项”继续处理`);
			} else if (successCount > 0) {
				toast.success(`已建 ${successCount} 个、失败 0 个`);
			}
		} finally {
			setSubmitting(false);
		}
	};

	const handleRetryFailed = async () => {
		const failedKeys = new Set(results.filter((r) => r.error && !r.taskId).map((r) => r.key));
		const retryItems = activeItems.filter((item) => failedKeys.has(item.key));
		if (!retryItems.length) return;
		setSubmitting(true);
		try {
			const prevMap = new Map(results.map((r) => [r.key, r]));
			const retried = await executeBatchItems(retryItems, prevMap);
			const retriedByKey = new Map(retried.map((r) => [r.key, r]));
			const merged = results.map((r) => retriedByKey.get(r.key) || r);
			setResults(merged);
			const newlySucceeded = retried.filter((r) => r.taskId).length;
			if (newlySucceeded > 0) {
				onCreated();
			}
			const totalSuccess = merged.filter((r) => r.taskId).length;
			const totalFailed = merged.filter((r) => r.error).length;
			if (totalFailed > 0) {
				toast.warning(`重试完成：已建 ${totalSuccess} 个、失败 ${totalFailed} 个`);
			} else {
				toast.success(`全部完成：已建 ${totalSuccess} 个、失败 0 个`);
			}
		} finally {
			setSubmitting(false);
		}
	};

	const classificationOptions = CLASSIFICATION_OPTIONS.map((option) => ({
		...option,
		disabled:
			userClassificationRank === undefined ||
			(classificationRank(option.value) ?? Number.POSITIVE_INFINITY) > userClassificationRank,
	}));

	const pairingColumns: ColumnsType<BatchItem> = [
		{
			title: "启用",
			key: "included",
			width: 60,
			render: (_, record) => (
				<Checkbox
					checked={record.included}
					onChange={(e) => updateItem(record.key, { included: e.target.checked })}
				/>
			),
		},
		{
			title: "文件 / 工作表",
			key: "file",
			width: 210,
			render: (_, record) => (
				<div>
					<div className="font-medium">{record.file.originalName}</div>
					<Typography.Text type="secondary" className="text-xs">
						{record.file.sheetName ? `工作表：${record.file.sheetName} · ` : ""}
						{record.file.columns.length} 列
					</Typography.Text>
				</div>
			),
		},
		{
			title: "匹配 ODS 模板",
			key: "template",
			width: 240,
			render: (_, record) => (
				<Space direction="vertical" size={4} className="w-full">
					<Select
						allowClear
						showSearch
						optionFilterProp="label"
						size="small"
						className="w-full"
						placeholder="选择 ODS 模板（可选）"
						value={record.templateId || undefined}
						status={!record.templateId && record.included ? "warning" : undefined}
						options={templates.map((tpl) => ({
							value: tpl.id,
							label: `${tpl.displayName || tpl.code}（${odsTemplateQualifiedTableName(tpl)} · v${tpl.revision}）`,
						}))}
						onChange={(val) => reassignTemplate(record.key, val || null)}
					/>
					<Tag color={record.templateId ? "green" : "orange"}>{record.matchReason}</Tag>
				</Space>
			),
		},
		{
			title: "目标表名",
			key: "targetTable",
			width: 200,
			render: (_, record) => (
				<Input
					size="small"
					value={record.targetTable}
					placeholder="如 public.ods_xxx"
					onChange={(e) => updateItem(record.key, { targetTable: e.target.value })}
				/>
			),
		},
		{
			title: "任务名称",
			key: "taskName",
			width: 190,
			render: (_, record) => (
				<Input
					size="small"
					value={record.taskName}
					onChange={(e) => updateItem(record.key, { taskName: e.target.value })}
				/>
			),
		},
		{
			title: "写入方式",
			key: "loadMode",
			width: 120,
			render: (_, record) => (
				<Select
					size="small"
					value={record.loadMode}
					options={[
						{ value: "replace", label: "按任务替换" },
						{ value: "append", label: "追加文件" },
					]}
					onChange={(value) => updateItem(record.key, { loadMode: value })}
				/>
			),
		},
		{
			title: "字段对齐状态",
			key: "status",
			width: 160,
			render: (_, record) => (
				<Space wrap size={[4, 4]}>
					{record.missingRequiredCount > 0 ? (
						<Tag color="red">缺必填列 {record.missingRequiredCount}</Tag>
					) : null}
					{record.unmatchedExtraCount > 0 ? (
						<Tag color="orange">额外列 {record.unmatchedExtraCount}</Tag>
					) : (
						<Tag color="green">全部对齐</Tag>
					)}
				</Space>
			),
		},
	];

	return (
		<Modal
			open={open}
			title="按 ODS 模板批量接入 Excel"
			width={1060}
			onCancel={onClose}
			footer={
				step === 0 ? (
					<Space>
						<Button onClick={onClose}>取消</Button>
						<Button type="primary" disabled={!items.length || uploading} onClick={handleProceedToPairing}>
							下一步：核对模板与字段配对（{items.length} 份文件）
						</Button>
					</Space>
				) : step === 1 ? (
					<Space>
						<Button onClick={() => setStep(0)} disabled={submitting}>
							上一步
						</Button>
						<Button
							type="primary"
							loading={submitting}
							disabled={!activeItems.length}
							onClick={() => void handleBatchGenerate()}
						>
							确认并批量生成接入任务（{activeItems.length} 个）
						</Button>
					</Space>
				) : (
					<Space>
						{results.some((r) => r.error && !r.taskId) ? (
							<Button loading={submitting} onClick={() => void handleRetryFailed()}>
								重试失败项（{results.filter((r) => r.error && !r.taskId).length}）
							</Button>
						) : null}
						<Button type="primary" disabled={submitting} onClick={onClose}>
							完成
						</Button>
					</Space>
				)
			}
		>
			<div className="space-y-4">
				<Steps
					size="small"
					current={step}
					items={[
						{ title: "选择模板与上传文件" },
						{ title: "核对配对与字段差异" },
						{ title: "生成结果" },
					]}
				/>

				{step === 0 ? (
					<div className="space-y-4">
						<Alert
							type="info"
							showIcon
							message="一次上传多份 Excel/CSV 并按模型包导入的 ODS 模板批量建表与对齐字段"
							description={`系统自动按文件名、工作表名匹配 ODS 模板，并按表头中文名和字段名自动对齐字段类型；建表后归数据集成维护，不绑定模型构建状态。单次最多 ${MAX_BATCH_TEMPLATE_FILES} 份文件。`}
						/>
						<div className="grid gap-4 md:grid-cols-2">
							<div>
								<Typography.Text strong>目标数据源</Typography.Text>
								<Select
									className="mt-1 w-full"
									loading={loadingMeta}
									value={targetDataSourceId || undefined}
									placeholder="请选择目标数据湖"
									options={targetDataSources.map((item) => ({
										value: item.id,
										label: `${item.name}${item.recommended ? " · 推荐" : ""} · ${item.type}`,
									}))}
									onChange={setTargetDataSourceId}
								/>
							</div>
							<div>
								<Typography.Text strong>数据密级</Typography.Text>
								<Select
									className="mt-1 w-full"
									value={classification}
									disabled={uploading || userClassificationRank === undefined}
									options={classificationOptions}
									onChange={(value: ClassificationLevel) => {
										setClassification(value);
										setItems([]);
									}}
								/>
							</div>
						</div>
						<div>
							<Typography.Text strong>参与匹配的 ODS 模板（可选，留空则在全部可见模板中自动匹配）</Typography.Text>
							<Select
								mode="multiple"
								allowClear
								showSearch
								optionFilterProp="label"
								className="mt-1 w-full"
								loading={loadingMeta}
								placeholder="选择一个或多个 ODS 模板"
								value={selectedTemplateIds}
								options={templates.map((tpl) => ({
									value: tpl.id,
									label: `${tpl.displayName || tpl.code} · ${odsTemplateQualifiedTableName(tpl)} · v${tpl.revision}${tpl.packageKey ? `（${tpl.packageKey}）` : ""}`,
								}))}
								onChange={setSelectedTemplateIds}
							/>
						</div>
						{userClassificationRank === undefined ? (
							<Alert type="error" showIcon message="当前用户密级未下发，已禁止文件上传" />
						) : null}
						<div>
							<SecureUpload
								secretModule
								userClassificationRank={userClassificationRank}
								multiple
								accept=".xlsx,.xls,.csv"
								showUploadList={false}
								disabled={uploading || userClassificationRank === undefined}
								beforeUpload={(file) => {
									const err = validateOfflineFile(file as File);
									if (!err) return true;
									toast.error(`${file.name}：${err}`);
									return AntdUpload.LIST_IGNORE;
								}}
								customRequest={({ file, onSuccess, onError }) => {
									void handleUploadFile(file as File)
										.then(() => onSuccess?.({}))
										.catch((error: unknown) =>
											onError?.(error instanceof Error ? error : new Error("文件上传失败")),
										);
								}}
							>
								<Button type="primary" loading={uploading} disabled={userClassificationRank === undefined}>
									选择并批量上传 Excel / CSV
								</Button>
							</SecureUpload>
						</div>
						{items.length > 0 ? (
							<div className="space-y-1">
								<Typography.Text strong>已上传并解析（{items.length} 份）</Typography.Text>
								<div className="flex flex-wrap gap-2">
									{items.map((item) => (
										<Tag
											key={item.key}
											closable
											color={item.templateId ? "blue" : "orange"}
											onClose={() => setItems((prev) => prev.filter((row) => row.key !== item.key))}
										>
											{item.file.originalName}（{item.file.columns.length} 列
											{item.templateId ? ` → ${item.targetTable}` : " · 待配对"}）
										</Tag>
									))}
								</div>
							</div>
						) : null}
					</div>
				) : null}

				{step === 1 ? (
					<div className="space-y-4">
						{inspectError ? <Alert type="error" showIcon message={inspectError} /> : null}
						{inspectNotice ? <Alert type="info" showIcon message={inspectNotice} /> : null}
						<Table<BatchItem>
							size="small"
							rowKey="key"
							pagination={false}
							scroll={{ x: 960 }}
							columns={pairingColumns}
							dataSource={items}
						/>
						<Collapse
							size="small"
							items={items.map((item) => {
								const tpl = item.templateId ? templateById.get(item.templateId) || null : null;
								const tplCols = tpl ? odsTemplateBusinessColumns(tpl) : [];
								return {
									key: item.key,
									label: (
										<Space wrap>
											<span>{item.file.originalName}</span>
											<Typography.Text type="secondary">→ {item.targetTable || "未定表名"}</Typography.Text>
											{item.unmatchedExtraCount > 0 ? (
												<Tag color="orange">{item.unmatchedExtraCount} 个未匹配列需确认</Tag>
											) : (
												<Tag color="green">字段已全部匹配</Tag>
											)}
										</Space>
									),
									children: (
										<Table<BatchColumnPlan>
											size="small"
											rowKey="sourceIndex"
											pagination={false}
											dataSource={item.columnPlans}
											columns={[
												{ title: "Excel 表头", dataIndex: "sourceHeader", key: "sourceHeader", width: 180 },
												{ title: "源字段名", dataIndex: "sourceName", key: "sourceName", width: 150 },
												{
													title: "处理方式",
													key: "action",
													width: 170,
													render: (_, plan) => (
														<Select
															size="small"
															className="w-full"
															value={plan.action}
															options={[
																{ value: "map", label: "映射到模板字段", disabled: !tplCols.length },
																{ value: "keep_nullable", label: "作为新增可空列保留" },
																{ value: "ignore", label: "忽略该列" },
															]}
															onChange={(action) =>
																updateColumnPlan(item.key, plan.sourceIndex, {
																	action,
																	matchedTemplateColumn: action === "map" ? plan.matchedTemplateColumn : undefined,
																})
															}
														/>
													),
												},
												{
													title: "目标模板字段",
													key: "targetCol",
													width: 240,
													render: (_, plan) =>
														plan.action === "map" ? (
															<Select
																size="small"
																showSearch
																optionFilterProp="label"
																className="w-full"
																placeholder="选择模板字段"
																value={plan.matchedTemplateColumn}
																options={tplCols.map((col) => ({
																	value: col.name,
																	label: `${col.name}${col.label ? `（${col.label}）` : ""} · ${col.dataType}`,
																}))}
																onChange={(name) => {
																	const chosen = tplCols.find((c) => c.name === name);
																	updateColumnPlan(item.key, plan.sourceIndex, {
																		matchedTemplateColumn: name,
																		mappedType: chosen?.dataType || plan.mappedType,
																		mappedDescription: chosen?.label || chosen?.description || undefined,
																	});
																}}
															/>
														) : (
															<Typography.Text type="secondary">
																{plan.action === "ignore" ? "已忽略" : `保留为 ${plan.sourceName}（可空）`}
															</Typography.Text>
														),
												},
												{
													title: "状态",
													key: "status",
													width: 110,
													render: (_, plan) =>
														plan.action === "map" && plan.matchedTemplateColumn ? (
															<Tag color="green">{plan.autoMatched ? "自动对齐" : "已指定"}</Tag>
														) : plan.action === "ignore" ? (
															<Tag>已忽略</Tag>
														) : (
															<Tag color="orange">新增可空列</Tag>
														),
												},
											]}
										/>
									),
								};
							})}
						/>
					</div>
				) : null}

				{step === 2 ? (
					<div className="space-y-3">
						<Alert
							type={results.some((r) => r.error) ? "warning" : "success"}
							showIcon
							message={`已建 ${results.filter((r) => r.taskId).length} 个、失败 ${results.filter((r) => r.error).length} 个`}
							action={
								results.some((r) => r.error && !r.taskId) ? (
									<Button size="small" loading={submitting} onClick={() => void handleRetryFailed()}>
										重试失败项
									</Button>
								) : null
							}
						/>
						<Table<CreatedResultItem>
							size="small"
							rowKey="key"
							pagination={false}
							dataSource={results}
							columns={[
								{ title: "接入任务", dataIndex: "taskName", key: "taskName" },
								{ title: "目标表", dataIndex: "targetTable", key: "targetTable" },
								{
									title: "结果",
									key: "result",
									render: (_, row) =>
										row.taskId ? (
											<Space>
												<Tag color="success">已生效 #{row.taskId}</Tag>
												<Button
													type="link"
													size="small"
													onClick={() => {
														onClose();
														navigate(`/foundation/data-sources/access/${row.taskId}`);
													}}
												>
													查看详情
												</Button>
											</Space>
										) : (
											<Tag color="error">{row.error || "失败"}</Tag>
										),
								},
							]}
						/>
					</div>
				) : null}
			</div>
		</Modal>
	);
}
