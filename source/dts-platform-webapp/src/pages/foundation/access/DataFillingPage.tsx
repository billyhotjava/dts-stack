import {
	DeleteOutlined,
	DownloadOutlined,
	PlusOutlined,
	ReloadOutlined,
	UploadOutlined,
} from "@ant-design/icons";
import {
	Alert,
	Button,
	Card,
	Form,
	Input,
	Modal,
	message,
	Popconfirm,
	Progress,
	Select,
	Space,
	Switch,
	Table,
	Tabs,
	Tag,
	Typography,
	Upload,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useState } from "react";
import {
	closeFillTask,
	createFillForm,
	createFillTask,
	deleteFillForm,
	downloadFillTaskTemplate,
	downloadFillTemplate,
	exportFillRecords,
	exportFillRecordsCsv,
	type FillDepartmentSummary,
	type FillFieldSpec,
	type FillFieldType,
	type FillForm,
	type FillSubmission,
	type FillSummary,
	type FillTaskView,
	type FillValidationError,
	getFillSummary,
	importFillFile,
	listFillForms,
	listFillSubmissions,
	listFillTasks,
	listMyFillTasks,
	parseFillFormFields,
	publishFillForm,
	queryFillRecords,
	reviewFillSubmission,
	saveFillDraft,
	submitFillRows,
	updateFillForm,
} from "@/api/fillingApi";
import { PageHeader } from "@/components/page-header";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";

const { Text } = Typography;

type EditableFieldDraft = {
	key: string;
	name: string;
	label: string;
	type: FillFieldType;
	required: boolean;
	optionsText: string;
};

type EditableFillRow = Record<string, unknown> & { _rowKey: string };

const FIELD_TYPE_OPTIONS: Array<{ value: FillFieldType; label: string }> = [
	{ value: "STRING", label: "文本 (STRING)" },
	{ value: "NUMBER", label: "数值 (NUMBER)" },
	{ value: "DATE", label: "日期 (DATE)" },
	{ value: "BOOLEAN", label: "布尔 (BOOLEAN)" },
	{ value: "ENUM", label: "枚举 (ENUM)" },
];

const STATUS_TAG_META: Record<string, { color: string; label: string }> = {
	DRAFT: { color: "default", label: "草稿" },
	PUBLISHED: { color: "success", label: "已发布" },
	OPEN: { color: "processing", label: "进行中" },
	CLOSED: { color: "default", label: "已关闭" },
	SUBMITTED: { color: "warning", label: "待审核" },
	APPROVED: { color: "success", label: "已通过" },
	REJECTED: { color: "error", label: "已驳回" },
};

const renderStatusTag = (status?: string | null) => {
	const key = String(status || "").toUpperCase();
	const meta = STATUS_TAG_META[key] || { color: "default", label: status || "-" };
	return <Tag color={meta.color}>{meta.label}</Tag>;
};

const extractErrMsg = (err: unknown, fallback: string) => {
	const respMsg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
	if (typeof respMsg === "string" && respMsg.trim()) return respMsg.trim();
	if (err instanceof Error && err.message.trim()) return err.message.trim();
	return fallback;
};

const triggerBlobDownload = (blob: Blob, filename: string) => {
	const url = URL.createObjectURL(blob);
	try {
		const link = document.createElement("a");
		link.href = url;
		link.download = filename;
		document.body.appendChild(link);
		link.click();
		link.remove();
	} finally {
		URL.revokeObjectURL(url);
	}
};

let seqCounter = 0;
const nextUid = (prefix: string) => `${prefix}_${Date.now()}_${++seqCounter}`;

const VALID_BOOLEAN_TOKENS = new Set(["true", "false", "1", "0", "是", "否"]);

const isValidCalendarDate = (year: number, month: number, day: number): boolean => {
	if (month < 1 || month > 12 || day < 1 || day > 31) return false;
	const d = new Date(Date.UTC(year, month - 1, day));
	return d.getUTCFullYear() === year && d.getUTCMonth() === month - 1 && d.getUTCDate() === day;
};

const isValidClientDate = (value: string): boolean => {
	const ymd = /^(\d{4})[-/](\d{2})[-/](\d{2})$/.exec(value);
	if (ymd) {
		return isValidCalendarDate(Number(ymd[1]), Number(ymd[2]), Number(ymd[3]));
	}
	const iso = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?$/.exec(value);
	if (iso) {
		const validDay = isValidCalendarDate(Number(iso[1]), Number(iso[2]), Number(iso[3]));
		const hour = Number(iso[4]);
		const minute = Number(iso[5]);
		const second = Number(iso[6]);
		return validDay && hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59 && second >= 0 && second <= 59;
	}
	return false;
};

export default function DataFillingPage() {
	const [activeTab, setActiveTab] = useState("forms");

	// ── Tab 1: Form Design ──
	const [forms, setForms] = useState<FillForm[]>([]);
	const [formsLoading, setFormsLoading] = useState(false);
	const [formKeyword, setFormKeyword] = useState("");
	const [formModalOpen, setFormModalOpen] = useState(false);
	const [editingForm, setEditingForm] = useState<FillForm | null>(null);
	const [formSaving, setFormSaving] = useState(false);
	const [designForm] = Form.useForm();
	const [fieldDrafts, setFieldDrafts] = useState<EditableFieldDraft[]>([]);

	// ── Tab 2: Task Dispatch & Review ──
	const [tasks, setTasks] = useState<FillTaskView[]>([]);
	const [tasksLoading, setTasksLoading] = useState(false);
	const [taskFilterFormId, setTaskFilterFormId] = useState<string | undefined>();
	const [taskModalOpen, setTaskModalOpen] = useState(false);
	const [taskCreating, setTaskCreating] = useState(false);
	const [taskForm] = Form.useForm();
	const [selectedReviewTaskId, setSelectedReviewTaskId] = useState<string | undefined>();
	const [submissions, setSubmissions] = useState<FillSubmission[]>([]);
	const [submissionsLoading, setSubmissionsLoading] = useState(false);
	const [reviewModal, setReviewModal] = useState<{ submission: FillSubmission; approved: boolean } | null>(null);
	const [reviewComment, setReviewComment] = useState("");
	const [reviewing, setReviewing] = useState(false);
	const [previewSubmission, setPreviewSubmission] = useState<FillSubmission | null>(null);

	// ── Tab 3: My Filling Tasks ──
	const [myTasks, setMyTasks] = useState<FillTaskView[]>([]);
	const [myTasksLoading, setMyTasksLoading] = useState(false);
	const [activeMyTask, setActiveMyTask] = useState<FillTaskView | null>(null);
	const [gridRows, setGridRows] = useState<EditableFillRow[]>([]);
	const [gridErrors, setGridErrors] = useState<FillValidationError[]>([]);
	const [gridBusy, setGridBusy] = useState(false);

	// ── Tab 4: Summary & Export ──
	const [summaryFormId, setSummaryFormId] = useState<string | undefined>();
	const [summaryPeriodKey, setSummaryPeriodKey] = useState("");
	const [summaryDept, setSummaryDept] = useState("");
	const [summaryKeyword, setSummaryKeyword] = useState("");
	const [summaryData, setSummaryData] = useState<FillSummary | null>(null);
	const [summaryRecords, setSummaryRecords] = useState<Record<string, unknown>[]>([]);
	const [summaryLoading, setSummaryLoading] = useState(false);
	const [exporting, setExporting] = useState(false);
	const [exportingCsv, setExportingCsv] = useState(false);

	const loadForms = useCallback(async () => {
		setFormsLoading(true);
		try {
			const data = await listFillForms({ keyword: formKeyword.trim() || undefined });
			const list = Array.isArray(data) ? data : [];
			setForms(list);
			setSummaryFormId((prev) => prev || list[0]?.id);
		} catch (err) {
			message.error(extractErrMsg(err, "加载填报表单失败"));
		} finally {
			setFormsLoading(false);
		}
	}, [formKeyword]);

	const loadTasks = useCallback(async () => {
		setTasksLoading(true);
		try {
			const data = await listFillTasks({ formId: taskFilterFormId });
			setTasks(Array.isArray(data) ? data : []);
		} catch (err) {
			message.error(extractErrMsg(err, "加载填报任务失败"));
		} finally {
			setTasksLoading(false);
		}
	}, [taskFilterFormId]);

	const loadSubmissions = useCallback(async (taskId?: string) => {
		setSubmissionsLoading(true);
		try {
			const data = await listFillSubmissions(taskId ? { taskId } : undefined);
			setSubmissions(Array.isArray(data) ? data : []);
		} catch (err) {
			message.error(extractErrMsg(err, "加载提交审核记录失败"));
		} finally {
			setSubmissionsLoading(false);
		}
	}, []);

	const loadMyTasks = useCallback(async () => {
		setMyTasksLoading(true);
		try {
			const data = await listMyFillTasks();
			const list = Array.isArray(data) ? data : [];
			setMyTasks(list);
			setActiveMyTask((prev) => {
				if (!prev) return null;
				return list.find((item) => item.id === prev.id) || null;
			});
		} catch (err) {
			message.error(extractErrMsg(err, "加载我的填报任务失败"));
		} finally {
			setMyTasksLoading(false);
		}
	}, []);

	const loadSummaryAndRecords = useCallback(async () => {
		setSummaryLoading(true);
		try {
			const period = summaryPeriodKey.trim() || undefined;
			const dept = summaryDept.trim() || undefined;
			const keyword = summaryKeyword.trim() || undefined;
			const [sum, recs] = await Promise.all([
				getFillSummary({
					formId: summaryFormId,
					period,
					dept,
					keyword,
				}),
				queryFillRecords({
					formId: summaryFormId,
					periodKey: period,
					dept,
					keyword,
					limit: 200,
				}),
			]);
			setSummaryData(sum || null);
			setSummaryRecords(Array.isArray(recs) ? recs : []);
		} catch (err) {
			message.error(extractErrMsg(err, "加载汇总数据失败"));
		} finally {
			setSummaryLoading(false);
		}
	}, [summaryFormId, summaryPeriodKey, summaryDept, summaryKeyword]);

	useEffect(() => {
		void loadForms();
	}, [loadForms]);

	useEffect(() => {
		if (activeTab === "tasks") {
			void loadTasks();
			void loadSubmissions(selectedReviewTaskId);
		} else if (activeTab === "my-tasks") {
			void loadMyTasks();
		} else if (activeTab === "summary") {
			void loadSummaryAndRecords();
		}
	}, [activeTab, loadMyTasks, loadSubmissions, loadSummaryAndRecords, loadTasks, selectedReviewTaskId]);

	const publishedForms = useMemo(
		() => forms.filter((item) => String(item.status || "").toUpperCase() === "PUBLISHED"),
		[forms],
	);

	// ── Tab 1 Handlers ──
	const openCreateFormModal = () => {
		setEditingForm(null);
		designForm.resetFields();
		designForm.setFieldsValue({ targetSchema: "ods" });
		setFieldDrafts([
			{ key: nextUid("fld"), name: "biz_name", label: "业务名称", type: "STRING", required: true, optionsText: "" },
			{ key: nextUid("fld"), name: "amount", label: "金额", type: "NUMBER", required: false, optionsText: "" },
		]);
		setFormModalOpen(true);
	};

	const openEditFormModal = (formItem: FillForm) => {
		setEditingForm(formItem);
		designForm.setFieldsValue({
			code: formItem.code,
			name: formItem.name,
			description: formItem.description || "",
			targetSchema: formItem.targetSchema || "ods",
			targetTable: formItem.targetTable,
		});
		const parsedFields = parseFillFormFields(formItem.fieldsJson);
		setFieldDrafts(
			parsedFields.length
				? parsedFields.map((f) => ({
						key: nextUid("fld"),
						name: f.name,
						label: f.label,
						type: f.type || "STRING",
						required: Boolean(f.required),
						optionsText: Array.isArray(f.options) ? f.options.join(",") : "",
					}))
				: [{ key: nextUid("fld"), name: "", label: "", type: "STRING", required: false, optionsText: "" }],
		);
		setFormModalOpen(true);
	};

	const handleSaveForm = async () => {
		try {
			const values = await designForm.validateFields();
			const fields: FillFieldSpec[] = fieldDrafts
				.filter((f) => f.name.trim())
				.map((f) => ({
					name: f.name.trim(),
					label: f.label.trim() || f.name.trim(),
					type: f.type,
					required: f.required,
					options:
						f.type === "ENUM"
							? f.optionsText
									.split(/[,，]/)
									.map((s) => s.trim())
									.filter(Boolean)
							: [],
				}));
			if (!fields.length) {
				message.error("请至少配置一个字段");
				return;
			}
			setFormSaving(true);
			if (editingForm) {
				await updateFillForm(editingForm.id, {
					name: String(values.name).trim(),
					description: String(values.description || "").trim() || undefined,
					targetSchema: String(values.targetSchema || "ods").trim(),
					targetTable: String(values.targetTable).trim(),
					fields,
				});
				message.success("填报表单已更新");
			} else {
				await createFillForm({
					code: String(values.code).trim(),
					name: String(values.name).trim(),
					description: String(values.description || "").trim() || undefined,
					targetSchema: String(values.targetSchema || "ods").trim(),
					targetTable: String(values.targetTable).trim(),
					fields,
				});
				message.success("填报表单已创建");
			}
			setFormModalOpen(false);
			await loadForms();
		} catch (err: any) {
			if (err?.errorFields) return;
			message.error(extractErrMsg(err, "保存填报表单失败"));
		} finally {
			setFormSaving(false);
		}
	};

	const handlePublishForm = async (record: FillForm) => {
		try {
			await publishFillForm(record.id);
			message.success(`表单“${record.name}”已发布并同步目标表结构`);
			await loadForms();
		} catch (err) {
			message.error(extractErrMsg(err, "发布表单失败"));
		}
	};

	const handleDeleteForm = async (record: FillForm) => {
		try {
			await deleteFillForm(record.id);
			message.success("表单已删除");
			await loadForms();
		} catch (err) {
			message.error(extractErrMsg(err, "删除表单失败"));
		}
	};

	const handleDownloadTemplate = async (download: () => Promise<Blob>, filenameHint?: string) => {
		try {
			const blob = await download();
			triggerBlobDownload(blob, `${filenameHint || "filling-template"}.xlsx`);
		} catch (err) {
			message.error(extractErrMsg(err, "下载 Excel 模板失败"));
		}
	};

	// ── Tab 2 Handlers ──
	const handleCreateTask = async () => {
		try {
			const values = await taskForm.validateFields();
			setTaskCreating(true);
			await createFillTask({
				formId: values.formId,
				title: String(values.title).trim(),
				periodKey: String(values.periodKey || "").trim() || undefined,
				assigneeLogin: String(values.assigneeLogin || "").trim() || undefined,
				assigneeDept: String(values.assigneeDept || "").trim() || undefined,
			});
			message.success("填报任务已下发");
			setTaskModalOpen(false);
			taskForm.resetFields();
			await loadTasks();
		} catch (err: any) {
			if (err?.errorFields) return;
			message.error(extractErrMsg(err, "下发填报任务失败"));
		} finally {
			setTaskCreating(false);
		}
	};

	const handleCloseTask = async (task: FillTaskView) => {
		try {
			await closeFillTask(task.id);
			message.success("填报任务已关闭");
			await loadTasks();
		} catch (err) {
			message.error(extractErrMsg(err, "关闭任务失败"));
		}
	};

	const handleSubmitReview = async () => {
		if (!reviewModal) return;
		setReviewing(true);
		try {
			await reviewFillSubmission(reviewModal.submission.id, {
				approved: reviewModal.approved,
				comment: reviewComment.trim() || undefined,
			});
			message.success(reviewModal.approved ? "已审核通过并落库 ODS" : "已驳回填报记录");
			setReviewModal(null);
			setReviewComment("");
			await loadSubmissions(selectedReviewTaskId);
		} catch (err) {
			message.error(extractErrMsg(err, "审核提交失败"));
		} finally {
			setReviewing(false);
		}
	};

	// ── Tab 3 Handlers ──
	const openMyTaskEditor = (task: FillTaskView) => {
		setActiveMyTask(task);
		setGridErrors([]);
		const existing = Array.isArray(task.myRows) ? task.myRows : [];
		if (existing.length > 0) {
			setGridRows(existing.map((row) => ({ ...row, _rowKey: nextUid("row") })));
		} else {
			const emptyRow: EditableFillRow = { _rowKey: nextUid("row") };
			for (const f of task.fields || []) {
				emptyRow[f.name] = f.defaultValue ?? "";
			}
			setGridRows([emptyRow]);
		}
	};

	const validateClientRows = (fields: FillFieldSpec[], rows: EditableFillRow[]): FillValidationError[] => {
		const errs: FillValidationError[] = [];
		for (let i = 0; i < rows.length; i++) {
			const row = rows[i];
			const rowNo = i + 1;
			for (const f of fields) {
				const raw = row[f.name];
				const textVal = raw == null ? "" : String(raw).trim();
				if (f.required && !textVal) {
					errs.push({ rowNo, field: f.name, message: `第 ${rowNo} 行「${f.label}」为必填项` });
					continue;
				}
				if (!textVal) continue;
				if (f.type === "NUMBER" && !Number.isFinite(Number(textVal))) {
					errs.push({ rowNo, field: f.name, message: `第 ${rowNo} 行「${f.label}」必须为有效数值` });
				}
				if (f.type === "DATE" && !isValidClientDate(textVal)) {
					errs.push({
						rowNo,
						field: f.name,
						message: `第 ${rowNo} 行「${f.label}」日期格式无效（支持 YYYY-MM-DD、YYYY/MM/DD 或 ISO 时间戳）：${textVal}`,
					});
				}
				if (f.type === "BOOLEAN" && !VALID_BOOLEAN_TOKENS.has(textVal.toLowerCase())) {
					errs.push({
						rowNo,
						field: f.name,
						message: `第 ${rowNo} 行「${f.label}」必须为布尔值（true/false/1/0/是/否）：${textVal}`,
					});
				}
				if (f.type === "ENUM" && Array.isArray(f.options) && f.options.length > 0 && !f.options.includes(textVal)) {
					errs.push({
						rowNo,
						field: f.name,
						message: `第 ${rowNo} 行「${f.label}」不在枚举值内：${textVal}`,
					});
				}
			}
		}
		return errs;
	};

	const stripRowKeys = (rows: EditableFillRow[]) =>
		rows.map((row) => {
			const cleaned: Record<string, unknown> = {};
			Object.keys(row).forEach((k) => {
				if (k !== "_rowKey") cleaned[k] = row[k];
			});
			return cleaned;
		});

	const handleSaveDraft = async () => {
		if (!activeMyTask) return;
		setGridBusy(true);
		try {
			const res = await saveFillDraft(activeMyTask.id, stripRowKeys(gridRows));
			setGridErrors(Array.isArray(res?.validationErrors) ? res.validationErrors : []);
			message.success("填报草稿已保存");
			await loadMyTasks();
		} catch (err) {
			message.error(extractErrMsg(err, "保存草稿失败"));
		} finally {
			setGridBusy(false);
		}
	};

	const handleSubmitFilling = async () => {
		if (!activeMyTask) return;
		if (!gridRows.length) {
			message.warning("提交前请至少填报 1 行数据");
			return;
		}
		const clientErrs = validateClientRows(activeMyTask.fields || [], gridRows);
		setGridErrors(clientErrs);
		if (clientErrs.length > 0) {
			message.error(`存在 ${clientErrs.length} 处校验错误，请修正后再提交`);
			return;
		}
		setGridBusy(true);
		try {
			const result = await submitFillRows(activeMyTask.id, stripRowKeys(gridRows));
			setGridErrors([]);
			message.success(result.submission.status === "APPROVED" ? "填报数据已自动通过审核并落库" : "填报数据已提交审核");
			await loadMyTasks();
		} catch (err) {
			message.error(extractErrMsg(err, "提交审核失败"));
		} finally {
			setGridBusy(false);
		}
	};

	const handleImportFile = async (file: File) => {
		if (!activeMyTask) return;
		setGridBusy(true);
		try {
			const res = await importFillFile(activeMyTask.id, file);
			const errs = Array.isArray(res?.errors) ? res.errors : [];
			if (res?.saved === false) {
				setGridErrors(errs);
				if (errs.length > 0) {
					Modal.error({
						title: `导入校验未通过（共 ${errs.length} 处错误），未覆盖当前草稿`,
						width: 620,
						content: (
							<div className="space-y-2">
								<p className="m-0 text-xs text-text-secondary">
									请根据以下行级错误修正文件后重新导入，当前已保存草稿保持不变：
								</p>
								<ul className="m-0 max-h-60 list-disc overflow-auto pl-4 text-xs">
									{errs.slice(0, 50).map((err, idx) => (
										<li key={`${err.rowNo}-${err.field}-${idx}`}>{err.message}</li>
									))}
									{errs.length > 50 ? <li>其余 {errs.length - 50} 条错误请修正后重新导入查看</li> : null}
								</ul>
							</div>
						),
					});
				} else {
					message.warning("文件中未解析到有效数据行，未覆盖当前草稿");
				}
				return;
			}
			const importedRows = Array.isArray(res?.rows) ? res.rows : [];
			setGridRows(importedRows.map((row) => ({ ...row, _rowKey: nextUid("row") })));
			setGridErrors([]);
			message.success(`成功导入 ${res.importedCount} 行数据并暂存为草稿`);
			await loadMyTasks();
		} catch (err) {
			message.error(extractErrMsg(err, "导入 Excel / CSV 失败"));
		} finally {
			setGridBusy(false);
		}
	};

	// ── Tab 4 Handlers ──
	const buildSummaryExportParams = () => ({
		periodKey: summaryPeriodKey.trim() || undefined,
		dept: summaryDept.trim() || undefined,
		keyword: summaryKeyword.trim() || undefined,
	});

	const handleResetSummaryFilters = () => {
		const hadFilters = Boolean(summaryPeriodKey || summaryDept || summaryKeyword);
		setSummaryPeriodKey("");
		setSummaryDept("");
		setSummaryKeyword("");
		if (!hadFilters) {
			void loadSummaryAndRecords();
		}
	};

	const handleExportSummary = async () => {
		if (!summaryFormId) {
			message.warning("请先选择要导出的表单");
			return;
		}
		setExporting(true);
		try {
			const blob = await exportFillRecords(summaryFormId, buildSummaryExportParams());
			const selectedForm = forms.find((f) => f.id === summaryFormId);
			triggerBlobDownload(blob, `${selectedForm?.code || "filling"}-records.xlsx`);
		} catch (err) {
			message.error(extractErrMsg(err, "导出汇总 Excel 失败"));
		} finally {
			setExporting(false);
		}
	};

	const handleExportSummaryCsv = async () => {
		if (!summaryFormId) {
			message.warning("请先选择要导出的表单");
			return;
		}
		setExportingCsv(true);
		try {
			const blob = await exportFillRecordsCsv(summaryFormId, buildSummaryExportParams());
			const selectedForm = forms.find((f) => f.id === summaryFormId);
			triggerBlobDownload(blob, `${selectedForm?.code || "filling"}-records.csv`);
		} catch (err) {
			message.error(extractErrMsg(err, "导出汇总 CSV 失败"));
		} finally {
			setExportingCsv(false);
		}
	};

	// ── Table Columns ──
	const formColumns: ColumnsType<FillForm> = [
		{ title: "表单编码", dataIndex: "code", width: 150 },
		{ title: "表单名称", dataIndex: "name", width: 180 },
		{
			title: "目标 ODS 表",
			key: "target",
			width: 190,
			render: (_, row) => `${row.targetSchema || "ods"}.${row.targetTable}`,
		},
		{
			title: "字段数",
			key: "fieldsCount",
			width: 84,
			render: (_, row) => parseFillFormFields(row.fieldsJson).length,
		},
		{ title: "状态", dataIndex: "status", width: 100, render: (v) => renderStatusTag(v) },
		{
			title: "更新时间",
			dataIndex: "updatedAt",
			width: 170,
			render: (v) => (v ? formatTimestamp(v) : "-"),
		},
		{
			title: "操作",
			key: "actions",
			width: 260,
			render: (_, record) => (
				<Space size={4} wrap>
					<Button size="small" type="link" onClick={() => openEditFormModal(record)}>
						编辑
					</Button>
					<Button
						size="small"
						type="link"
						onClick={() => void handlePublishForm(record)}
					>
						{record.status === "PUBLISHED" ? "同步表结构" : "发布"}
					</Button>
					<Button
						size="small"
						type="link"
						icon={<DownloadOutlined />}
						onClick={() => void handleDownloadTemplate(() => downloadFillTemplate(record.id), record.code)}
					>
						模板
					</Button>
					<Popconfirm
						title={`确认删除表单“${record.name}”？`}
						onConfirm={() => void handleDeleteForm(record)}
						okText="删除"
						cancelText="取消"
					>
						<Button size="small" type="link" danger>
							删除
						</Button>
					</Popconfirm>
				</Space>
			),
		},
	];

	const taskColumns: ColumnsType<FillTaskView> = [
		{ title: "任务标题", dataIndex: "title", width: 200 },
		{ title: "所属表单", dataIndex: "formName", width: 160, render: (v, row) => v || row.formCode || "-" },
		{ title: "填报期次", dataIndex: "periodKey", width: 110, render: (v) => v || "-" },
		{
			title: "指派对象",
			key: "assignee",
			width: 160,
			render: (_, row) =>
				[row.assigneeLogin ? `用户:${row.assigneeLogin}` : null, row.assigneeDept ? `部门:${row.assigneeDept}` : null]
					.filter(Boolean)
					.join(" / ") || "全员可见",
		},
		{ title: "状态", dataIndex: "status", width: 96, render: (v) => renderStatusTag(v) },
		{
			title: "操作",
			key: "actions",
			width: 190,
			render: (_, row) => (
				<Space size={4}>
					<Button
						size="small"
						type="link"
						onClick={() => {
							setSelectedReviewTaskId(row.id);
							void loadSubmissions(row.id);
						}}
					>
						查看提交
					</Button>
					{row.status === "OPEN" ? (
						<Popconfirm title="确认关闭该填报任务？" onConfirm={() => void handleCloseTask(row)}>
							<Button size="small" type="link" danger>
								关闭
							</Button>
						</Popconfirm>
					) : null}
				</Space>
			),
		},
	];

	const submissionColumns: ColumnsType<FillSubmission> = [
		{ title: "填报人", dataIndex: "submitterLogin", width: 120 },
		{ title: "部门", dataIndex: "submitterDept", width: 120, render: (v) => v || "-" },
		{ title: "行数", dataIndex: "rowCount", width: 72 },
		{ title: "状态", dataIndex: "status", width: 100, render: (v) => renderStatusTag(v) },
		{
			title: "提交时间",
			dataIndex: "submittedAt",
			width: 168,
			render: (v) => (v ? formatTimestamp(v) : "-"),
		},
		{ title: "审核意见", dataIndex: "reviewComment", ellipsis: true, render: (v) => v || "-" },
		{
			title: "操作",
			key: "actions",
			width: 190,
			render: (_, sub) => (
				<Space size={4}>
					<Button size="small" type="link" onClick={() => setPreviewSubmission(sub)}>
						查看数据
					</Button>
					{sub.status === "SUBMITTED" ? (
						<>
							<Button
								size="small"
								type="link"
								onClick={() => {
									setReviewComment("");
									setReviewModal({ submission: sub, approved: true });
								}}
							>
								通过
							</Button>
							<Button
								size="small"
								type="link"
								danger
								onClick={() => {
									setReviewComment("");
									setReviewModal({ submission: sub, approved: false });
								}}
							>
								驳回
							</Button>
						</>
					) : null}
				</Space>
			),
		},
	];

	const myTaskColumns: ColumnsType<FillTaskView> = [
		{ title: "任务标题", dataIndex: "title", width: 200 },
		{ title: "表单", dataIndex: "formName", width: 160, render: (v, r) => v || r.formCode || "-" },
		{ title: "期次", dataIndex: "periodKey", width: 110, render: (v) => v || "-" },
		{ title: "任务状态", dataIndex: "status", width: 96, render: (v) => renderStatusTag(v) },
		{
			title: "我的填报状态",
			dataIndex: "mySubmissionStatus",
			width: 120,
			render: (v) => (v ? renderStatusTag(v) : <Tag>未填报</Tag>),
		},
		{ title: "已填行数", dataIndex: "myRowCount", width: 90, render: (v) => v ?? 0 },
		{ title: "审核意见", dataIndex: "myReviewComment", ellipsis: true, render: (v) => v || "-" },
		{
			title: "操作",
			key: "action",
			width: 110,
			render: (_, row) => (
				<Button size="small" type="primary" onClick={() => openMyTaskEditor(row)}>
					进入填报
				</Button>
			),
		},
	];

	const departmentSummaryRows = useMemo(() => {
		const raw = summaryData?.byDepartment;
		if (!Array.isArray(raw)) return [];
		return raw.map((item: FillDepartmentSummary) => {
			const totalTasks = Number(item.totalTasks ?? 0);
			const submittedTasks = Number(item.submittedTasks ?? item.submittedCount ?? 0);
			const approvedTasks = Number(item.approvedTasks ?? item.approvedCount ?? 0);
			const rawRate = item.completionRate ?? item.completionRatePct;
			const completionRate =
				rawRate != null && Number.isFinite(Number(rawRate))
					? Number(rawRate)
					: totalTasks > 0
						? Math.round((approvedTasks * 10000) / totalTasks) / 100
						: 0;
			return {
				deptCode: item.deptCode || "UNASSIGNED",
				totalTasks,
				submittedTasks,
				approvedTasks,
				completionRate,
			};
		});
	}, [summaryData]);

	const departmentSummaryColumns: ColumnsType<{
		deptCode: string;
		totalTasks: number;
		submittedTasks: number;
		approvedTasks: number;
		completionRate: number;
	}> = [
		{
			title: "责任部门",
			dataIndex: "deptCode",
			width: 180,
			render: (v: string) => (v === "UNASSIGNED" ? "未分配部门" : v),
		},
		{ title: "任务总数", dataIndex: "totalTasks", width: 110, align: "right" },
		{ title: "已提交任务", dataIndex: "submittedTasks", width: 110, align: "right" },
		{ title: "已通过任务", dataIndex: "approvedTasks", width: 110, align: "right" },
		{
			title: "完成率",
			dataIndex: "completionRate",
			width: 220,
			render: (rate: number) => (
				<Progress
					percent={Math.min(100, Math.max(0, Number(rate) || 0))}
					size="small"
					format={() => `${Number(rate || 0).toFixed(1)}%`}
				/>
			),
		},
	];

	const summarySelectedForm = useMemo(
		() => forms.find((item) => item.id === summaryFormId) || null,
		[forms, summaryFormId],
	);

	const summaryRecordColumns = useMemo<ColumnsType<Record<string, unknown>>>(() => {
		const fields = summarySelectedForm ? parseFillFormFields(summarySelectedForm.fieldsJson) : [];
		const dynamicCols: ColumnsType<Record<string, unknown>> = fields.map((f) => ({
			title: f.label || f.name,
			dataIndex: f.name,
			key: f.name,
			ellipsis: true,
			render: (val) => (val == null ? "" : String(val)),
		}));
		return [
			...dynamicCols,
			{ title: "期次", dataIndex: "_periodKey", key: "_periodKey", width: 110, render: (v) => (v ? String(v) : "-") },
			{ title: "部门", dataIndex: "_dept", key: "_dept", width: 110, render: (v) => (v ? String(v) : "-") },
			{ title: "填报人", dataIndex: "_submitter", key: "_submitter", width: 110 },
			{ title: "审核状态", dataIndex: "_status", key: "_status", width: 100, render: (v) => renderStatusTag(String(v || "")) },
			{
				title: "提交时间",
				dataIndex: "_submittedAt",
				key: "_submittedAt",
				width: 168,
				render: (v) => (v ? formatTimestamp(String(v)) : "-"),
			},
		];
	}, [summarySelectedForm]);

	const gridEditable = activeMyTask?.status === "OPEN" && activeMyTask?.mySubmissionStatus !== "APPROVED";

	const gridColumns: ColumnsType<EditableFillRow> = useMemo(() => {
		if (!activeMyTask) return [];
		const cols: ColumnsType<EditableFillRow> = [
			{
				title: "#",
				key: "rowNo",
				width: 52,
				render: (_, __, index) => index + 1,
			},
			...(activeMyTask.fields || []).map((field) => ({
				title: (
					<span>
						{field.required ? <span className="mr-1 text-red-500">*</span> : null}
						{field.label || field.name}
					</span>
				),
				dataIndex: field.name,
				key: field.name,
				width: 170,
				render: (value: unknown, _row: EditableFillRow, rowIndex: number) => {
					const updateCell = (nextVal: unknown) => {
						setGridRows((prev) =>
							prev.map((item, idx) => (idx === rowIndex ? { ...item, [field.name]: nextVal } : item)),
						);
					};
					if (field.type === "ENUM" && Array.isArray(field.options) && field.options.length > 0) {
						return (
							<Select
								size="small"
								allowClear
								disabled={!gridEditable}
								value={value == null || value === "" ? undefined : String(value)}
								onChange={(v) => updateCell(v ?? "")}
								options={field.options.map((opt) => ({ label: opt, value: opt }))}
								className="w-full"
							/>
						);
					}
					if (field.type === "BOOLEAN") {
						return (
							<Select
								size="small"
								allowClear
								disabled={!gridEditable}
								value={value == null || value === "" ? undefined : String(value)}
								onChange={(v) => updateCell(v ?? "")}
								options={[
									{ label: "是 (true)", value: "true" },
									{ label: "否 (false)", value: "false" },
								]}
								className="w-full"
							/>
						);
					}
					return (
						<Input
							size="small"
							disabled={!gridEditable}
							type={field.type === "DATE" ? "date" : "text"}
							placeholder={field.type === "NUMBER" ? "输入数值" : `输入${field.label || field.name}`}
							value={value == null ? "" : String(value)}
							onChange={(e) => updateCell(e.target.value)}
						/>
					);
				},
			})),
			{
				title: "操作",
				key: "remove",
				width: 72,
				render: (_, __, rowIndex) => (
					<Button
						size="small"
						type="text"
						danger
						disabled={!gridEditable}
						icon={<DeleteOutlined />}
						onClick={() => setGridRows((prev) => prev.filter((_, idx) => idx !== rowIndex))}
					/>
				),
			},
		];
		return cols;
	}, [activeMyTask, gridEditable]);

	const previewRows = useMemo<Record<string, unknown>[]>(() => {
		if (!previewSubmission?.rowsJson) return [];
		try {
			const parsed = JSON.parse(previewSubmission.rowsJson);
			return Array.isArray(parsed) ? parsed : [];
		} catch {
			return [];
		}
	}, [previewSubmission]);

	return (
		<div className="space-y-4">
			<PageHeader title="数据填报" />

			<Tabs
				activeKey={activeTab}
				onChange={setActiveTab}
				items={[
					{
						key: "forms",
						label: "表单设计",
						children: (
							<Card
								size="small"
								extra={
									<Space wrap>
										<Input.Search
											placeholder="搜索表单编码、名称或目标表"
											allowClear
											value={formKeyword}
											onChange={(e) => setFormKeyword(e.target.value)}
											onSearch={() => void loadForms()}
											style={{ width: 240 }}
										/>
										<Button icon={<ReloadOutlined />} onClick={() => void loadForms()} loading={formsLoading}>
											刷新
										</Button>
										<Button type="primary" icon={<PlusOutlined />} onClick={openCreateFormModal}>
											新建表单
										</Button>
									</Space>
								}
							>
								<Table<FillForm>
									rowKey="id"
									size="small"
									loading={formsLoading}
									columns={formColumns}
									dataSource={forms}
									pagination={{ pageSize: 10 }}
									scroll={{ x: 960 }}
								/>
							</Card>
						),
					},
					{
						key: "tasks",
						label: "填报任务",
						children: (
							<div className="space-y-4">
								<Card
									size="small"
									title="任务列表"
									extra={
										<Space wrap>
											<Select
												allowClear
												placeholder="按表单筛选"
												value={taskFilterFormId}
												onChange={setTaskFilterFormId}
												style={{ width: 200 }}
												options={forms.map((f) => ({ label: `${f.name} (${f.code})`, value: f.id }))}
											/>
											<Button icon={<ReloadOutlined />} onClick={() => void loadTasks()} loading={tasksLoading}>
												刷新
											</Button>
											<Button
												type="primary"
												icon={<PlusOutlined />}
												onClick={() => {
													taskForm.resetFields();
													setTaskModalOpen(true);
												}}
											>
												下发填报任务
											</Button>
										</Space>
									}
								>
									<Table<FillTaskView>
										rowKey="id"
										size="small"
										loading={tasksLoading}
										columns={taskColumns}
										dataSource={tasks}
										pagination={{ pageSize: 8 }}
										scroll={{ x: 860 }}
									/>
								</Card>

								<Card
									size="small"
									title={selectedReviewTaskId ? "当前任务提交审核" : "全部填报提交审核"}
									extra={
										<Space>
											{selectedReviewTaskId ? (
												<Button
													size="small"
													onClick={() => {
														setSelectedReviewTaskId(undefined);
														void loadSubmissions(undefined);
													}}
												>
													查看全部任务提交
												</Button>
											) : null}
											<Button
												size="small"
												icon={<ReloadOutlined />}
												onClick={() => void loadSubmissions(selectedReviewTaskId)}
												loading={submissionsLoading}
											>
												刷新
											</Button>
										</Space>
									}
								>
									<Table<FillSubmission>
										rowKey="id"
										size="small"
										loading={submissionsLoading}
										columns={submissionColumns}
										dataSource={submissions}
										pagination={{ pageSize: 8 }}
										scroll={{ x: 860 }}
									/>
								</Card>
							</div>
						),
					},
					{
						key: "my-tasks",
						label: "我的填报",
						children: (
							<div className="space-y-4">
								<Card
									size="small"
									title="待办与历史填报任务"
									extra={
										<Button icon={<ReloadOutlined />} onClick={() => void loadMyTasks()} loading={myTasksLoading}>
											刷新
										</Button>
									}
								>
									<Table<FillTaskView>
										rowKey="id"
										size="small"
										loading={myTasksLoading}
										columns={myTaskColumns}
										dataSource={myTasks}
										pagination={{ pageSize: 6 }}
										scroll={{ x: 920 }}
									/>
								</Card>

								{activeMyTask ? (
									<Card
										size="small"
										title={
											<Space wrap>
												<span>在线填报：{activeMyTask.title}</span>
												{activeMyTask.periodKey ? <Tag color="blue">{activeMyTask.periodKey}</Tag> : null}
												{activeMyTask.mySubmissionStatus ? renderStatusTag(activeMyTask.mySubmissionStatus) : null}
											</Space>
										}
										extra={
											<Space wrap>
												<Button
													size="small"
													icon={<DownloadOutlined />}
													onClick={() =>
														void handleDownloadTemplate(
															() => downloadFillTaskTemplate(activeMyTask.id),
															activeMyTask.formCode || "template",
														)
													}
												>
													下载模板
												</Button>
												<Upload
													accept=".xlsx,.xls,.csv"
													showUploadList={false}
													disabled={!gridEditable || gridBusy}
													beforeUpload={(file) => {
														void handleImportFile(file as File);
														return false;
													}}
												>
													<Button size="small" icon={<UploadOutlined />} disabled={!gridEditable} loading={gridBusy}>
														导入 Excel / CSV
													</Button>
												</Upload>
												<Button
													size="small"
													icon={<PlusOutlined />}
													disabled={!gridEditable}
													onClick={() => {
														const row: EditableFillRow = { _rowKey: nextUid("row") };
														for (const f of activeMyTask.fields || []) row[f.name] = f.defaultValue ?? "";
														setGridRows((prev) => [...prev, row]);
													}}
												>
													新增一行
												</Button>
												<Button size="small" disabled={!gridEditable} loading={gridBusy} onClick={() => void handleSaveDraft()}>
													保存草稿
												</Button>
												<Button
													size="small"
													type="primary"
													disabled={!gridEditable}
													loading={gridBusy}
													onClick={() => void handleSubmitFilling()}
												>
													提交审核
												</Button>
											</Space>
										}
									>
										<div className="space-y-3">
											{activeMyTask.myReviewComment ? (
												<Alert
													type={activeMyTask.mySubmissionStatus === "REJECTED" ? "error" : "info"}
													showIcon
													message="审核反馈"
													description={activeMyTask.myReviewComment}
												/>
											) : null}
											{gridErrors.length > 0 ? (
												<Alert
													type="error"
													showIcon
													message={`校验未通过（共 ${gridErrors.length} 条）`}
													description={
														<ul className="m-0 max-h-36 list-disc overflow-auto pl-4 text-xs">
															{gridErrors.slice(0, 30).map((err, idx) => (
																<li key={`${err.rowNo}-${err.field}-${idx}`}>{err.message}</li>
															))}
														</ul>
													}
												/>
											) : null}
											<Table<EditableFillRow>
												rowKey="_rowKey"
												size="small"
												columns={gridColumns}
												dataSource={gridRows}
												pagination={false}
												scroll={{ x: Math.max(680, (activeMyTask.fields?.length || 1) * 180 + 130) }}
											/>
										</div>
									</Card>
								) : null}
							</div>
						),
					},
					{
						key: "summary",
						label: "汇总与导出",
						children: (
							<div className="space-y-4">
								<Card size="small">
									<Space wrap>
										<Select
											placeholder="选择填报表单"
											value={summaryFormId}
											onChange={setSummaryFormId}
											style={{ width: 240 }}
											options={forms.map((f) => ({ label: `${f.name} (${f.code})`, value: f.id }))}
										/>
										<Input
											allowClear
											placeholder="期次筛选（可选，如 2026-12）"
											value={summaryPeriodKey}
											onChange={(e) => setSummaryPeriodKey(e.target.value)}
											onPressEnter={() => void loadSummaryAndRecords()}
											style={{ width: 210 }}
										/>
										<Input
											allowClear
											placeholder="部门筛选（可选，如 D01）"
											value={summaryDept}
											onChange={(e) => setSummaryDept(e.target.value)}
											onPressEnter={() => void loadSummaryAndRecords()}
											style={{ width: 180 }}
										/>
										<Input
											allowClear
											placeholder="关键字筛选（可选）"
											value={summaryKeyword}
											onChange={(e) => setSummaryKeyword(e.target.value)}
											onPressEnter={() => void loadSummaryAndRecords()}
											style={{ width: 200 }}
										/>
										<Button
											type="primary"
											icon={<ReloadOutlined />}
											loading={summaryLoading}
											onClick={() => void loadSummaryAndRecords()}
										>
											查询汇总
										</Button>
										<Button onClick={handleResetSummaryFilters}>重置</Button>
										<Button
											icon={<DownloadOutlined />}
											loading={exporting}
											disabled={!summaryFormId}
											onClick={() => void handleExportSummary()}
										>
											导出 Excel
										</Button>
										<Button
											icon={<DownloadOutlined />}
											loading={exportingCsv}
											disabled={!summaryFormId}
											onClick={() => void handleExportSummaryCsv()}
										>
											导出 CSV
										</Button>
									</Space>
								</Card>

								<div className="grid gap-3 md:grid-cols-3 lg:grid-cols-6">
									<Card size="small">
										<div className="text-xs text-text-tertiary">任务总数</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.totalTasks ?? 0}</div>
									</Card>
									<Card size="small">
										<div className="text-xs text-text-tertiary">进行中任务</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.openTasks ?? 0}</div>
									</Card>
									<Card size="small">
										<div className="text-xs text-text-tertiary">待审核提交</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.submittedCount ?? 0}</div>
									</Card>
									<Card size="small">
										<div className="text-xs text-text-tertiary">已通过提交</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.approvedCount ?? 0}</div>
									</Card>
									<Card size="small">
										<div className="text-xs text-text-tertiary">已驳回提交</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.rejectedCount ?? 0}</div>
									</Card>
									<Card size="small">
										<div className="text-xs text-text-tertiary">已落库总行数</div>
										<div className="mt-1 text-xl font-semibold">{summaryData?.approvedRows ?? 0}</div>
									</Card>
								</div>

								{departmentSummaryRows.length > 0 ? (
									<Card size="small" title="部门填报完成率统计">
										<Table
											rowKey="deptCode"
											size="small"
											loading={summaryLoading}
											columns={departmentSummaryColumns}
											dataSource={departmentSummaryRows}
											pagination={false}
											scroll={{ x: 640 }}
										/>
									</Card>
								) : null}

								<Card size="small" title="填报明细汇总">
									<Table<Record<string, unknown>>
										rowKey={(row, idx) => `${String(row._submissionId || "rec")}-${idx}`}
										size="small"
										loading={summaryLoading}
										columns={summaryRecordColumns}
										dataSource={summaryRecords}
										pagination={{ pageSize: 15 }}
										scroll={{ x: 860 }}
									/>
								</Card>
							</div>
						),
					},
				]}
			/>

			{/* Create / Edit Form Modal */}
			<Modal
				title={editingForm ? "编辑填报表单" : "新建填报表单"}
				open={formModalOpen}
				onCancel={() => setFormModalOpen(false)}
				onOk={() => void handleSaveForm()}
				confirmLoading={formSaving}
				width={860}
				destroyOnClose
			>
				<Form form={designForm} layout="vertical">
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item
							name="code"
							label="表单编码"
							rules={[{ required: !editingForm, message: "请输入表单编码" }]}
						>
							<Input disabled={Boolean(editingForm)} placeholder="例如：MONTHLY_BUDGET" />
						</Form.Item>
						<Form.Item name="name" label="表单名称" rules={[{ required: true, message: "请输入表单名称" }]}>
							<Input placeholder="例如：月度预算填报表" />
						</Form.Item>
					</div>
					<div className="grid gap-x-4 md:grid-cols-3">
						<Form.Item name="targetSchema" label="目标 Schema" initialValue="ods">
							<Input placeholder="ods" />
						</Form.Item>
						<Form.Item
							name="targetTable"
							label="目标表名"
							className="md:col-span-2"
							rules={[{ required: true, message: "请输入目标表名（字母/下划线组合）" }]}
						>
							<Input placeholder="例如：fill_monthly_budget" />
						</Form.Item>
					</div>
					<Form.Item name="description" label="表单说明">
						<Input placeholder="用途或填报规范说明（可选）" />
					</Form.Item>
				</Form>

				<div className="space-y-2">
					<div className="flex items-center justify-between">
						<Text strong>填报字段设计</Text>
						<Button
							size="small"
							icon={<PlusOutlined />}
							onClick={() =>
								setFieldDrafts((prev) => [
									...prev,
									{ key: nextUid("fld"), name: "", label: "", type: "STRING", required: false, optionsText: "" },
								])
							}
						>
							添加字段
						</Button>
					</div>
					<Table<EditableFieldDraft>
						rowKey="key"
						size="small"
						pagination={false}
						dataSource={fieldDrafts}
						columns={[
							{
								title: "字段标识",
								dataIndex: "name",
								width: 150,
								render: (val, _, idx) => (
									<Input
										size="small"
										placeholder="col_name"
										value={val}
										onChange={(e) =>
											setFieldDrafts((prev) =>
												prev.map((item, i) => (i === idx ? { ...item, name: e.target.value } : item)),
											)
										}
									/>
								),
							},
							{
								title: "中文名称",
								dataIndex: "label",
								width: 150,
								render: (val, _, idx) => (
									<Input
										size="small"
										placeholder="显示名称"
										value={val}
										onChange={(e) =>
											setFieldDrafts((prev) =>
												prev.map((item, i) => (i === idx ? { ...item, label: e.target.value } : item)),
											)
										}
									/>
								),
							},
							{
								title: "字段类型",
								dataIndex: "type",
								width: 150,
								render: (val: FillFieldType, _, idx) => (
									<Select
										size="small"
										value={val}
										options={FIELD_TYPE_OPTIONS}
										className="w-full"
										onChange={(nextType) =>
											setFieldDrafts((prev) =>
												prev.map((item, i) => (i === idx ? { ...item, type: nextType } : item)),
											)
										}
									/>
								),
							},
							{
								title: "必填",
								dataIndex: "required",
								width: 68,
								render: (val: boolean, _, idx) => (
									<Switch
										size="small"
										checked={val}
										onChange={(checked) =>
											setFieldDrafts((prev) =>
												prev.map((item, i) => (i === idx ? { ...item, required: checked } : item)),
											)
										}
									/>
								),
							},
							{
								title: "枚举选项（逗号分隔）",
								dataIndex: "optionsText",
								render: (val: string, row, idx) =>
									row.type === "ENUM" ? (
										<Input
											size="small"
											placeholder="选项A,选项B"
											value={val}
											onChange={(e) =>
												setFieldDrafts((prev) =>
													prev.map((item, i) => (i === idx ? { ...item, optionsText: e.target.value } : item)),
												)
											}
										/>
									) : (
										<Text type="secondary">-</Text>
									),
							},
							{
								title: "删",
								key: "del",
								width: 48,
								render: (_, __, idx) => (
									<Button
										size="small"
										type="text"
										danger
										disabled={fieldDrafts.length <= 1}
										icon={<DeleteOutlined />}
										onClick={() => setFieldDrafts((prev) => prev.filter((_, i) => i !== idx))}
									/>
								),
							},
						]}
					/>
				</div>
			</Modal>

			{/* Dispatch Task Modal */}
			<Modal
				title="下发填报任务"
				open={taskModalOpen}
				onCancel={() => setTaskModalOpen(false)}
				onOk={() => void handleCreateTask()}
				confirmLoading={taskCreating}
				destroyOnClose
			>
				<Form form={taskForm} layout="vertical">
					<Form.Item name="formId" label="选择已发布表单" rules={[{ required: true, message: "请选择已发布表单" }]}>
						<Select
							placeholder={publishedForms.length ? "选择表单" : "暂无已发布表单，请先在表单设计中发布"}
							options={publishedForms.map((f) => ({ label: `${f.name} (${f.code})`, value: f.id }))}
						/>
					</Form.Item>
					<Form.Item name="title" label="任务标题" rules={[{ required: true, message: "请输入任务标题" }]}>
						<Input placeholder="例如：2026年12月项目预算填报" />
					</Form.Item>
					<Form.Item name="periodKey" label="期次标识">
						<Input placeholder="例如：2026-12" />
					</Form.Item>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item name="assigneeLogin" label="指定填报人账号（可选）">
							<Input placeholder="留空表示按部门或全员" />
						</Form.Item>
						<Form.Item name="assigneeDept" label="指定填报部门编码（可选）">
							<Input placeholder="留空不限部门" />
						</Form.Item>
					</div>
				</Form>
			</Modal>

			{/* Review Submission Modal */}
			<Modal
				title={reviewModal?.approved ? "审核通过填报提交" : "驳回填报提交"}
				open={Boolean(reviewModal)}
				onCancel={() => setReviewModal(null)}
				onOk={() => void handleSubmitReview()}
				confirmLoading={reviewing}
				okText={reviewModal?.approved ? "确认通过并落库" : "确认驳回"}
				okButtonProps={{ danger: !reviewModal?.approved }}
			>
				<div className="space-y-3">
					<p>
						填报人：<strong>{reviewModal?.submission.submitterLogin}</strong> · 行数：
						<strong>{reviewModal?.submission.rowCount ?? 0}</strong>
					</p>
					<Input.TextArea
						rows={3}
						placeholder="请输入审核意见（可选）"
						value={reviewComment}
						onChange={(e) => setReviewComment(e.target.value)}
					/>
				</div>
			</Modal>

			{/* Submission Data Preview Modal */}
			<Modal
				title={`填报数据预览 · ${previewSubmission?.submitterLogin || ""}`}
				open={Boolean(previewSubmission)}
				onCancel={() => setPreviewSubmission(null)}
				footer={null}
				width={780}
			>
				{previewRows.length > 0 ? (
					<Table<Record<string, unknown>>
						rowKey={(_, idx) => String(idx)}
						size="small"
						pagination={{ pageSize: 10 }}
						scroll={{ x: 640 }}
						dataSource={previewRows}
						columns={Object.keys(previewRows[0] || {}).map((key) => ({
							title: key,
							dataIndex: key,
							key,
							ellipsis: true,
							render: (val) => (val == null ? "" : String(val)),
						}))}
					/>
				) : (
					<Text type="secondary">暂无明细数据</Text>
				)}
			</Modal>
		</div>
	);
}
