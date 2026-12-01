import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import {
	Alert,
	AutoComplete,
	Button,
	Card,
	Divider,
	Drawer,
	Form,
	Input,
	InputNumber,
	Modal,
	Segmented,
	Select,
	Space,
	Spin,
	Switch,
	Tabs,
	Tag,
	Typography,
} from "antd";
import { actionColumn, CompactTable, RecordDetailDrawer } from "@/components/table";
import type { ColumnsType } from "antd/es/table";
import { useHref, useLinkClickHandler, useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { JourneyContextBar } from "@/components/journey";
import apiServicesService, {
	type ApiPreviewRequest,
	type ApiPreviewResult,
	type ApiServiceDetail,
	type ApiServiceSummary,
	type ApiServiceUpsert,
} from "@/api/services/apiServicesService";
import { getDatasetFields, listDatasets } from "@/api/platformApi";
import { writeTextToClipboard } from "@/utils/clipboard";
import { classificationLabel, statusLabel } from "@/utils/customerDisplayLabels";

const { Text } = Typography;

/** Sprint110 F6: the external address is fixed by the code and served by dts-dataservice. */
const DATA_API_PATH_PREFIX = "/openapi/data/v1/";

/** Same rule as the backend: the code becomes the external address and cannot change after creation. */
const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{1,63}$/;

type ApiServiceDetailWithWrite = ApiServiceDetail & {
	allowWrite?: boolean;
	writePrimaryKey?: string | null;
	writableColumns?: string[];
};

type ApiServiceUpsertWithWrite = ApiServiceUpsert & {
	allowWrite?: boolean;
	writePrimaryKey?: string | null;
	writableColumns?: string[];
};

type PreviewFormat = "table" | "json" | "xml" | "csv";
type FilterInputMode = "kv" | "json";
type FilterPair = { id: number; key: string; value: string };

/** Suggests a code from the dataset table name, e.g. v_svc_contract_subject → contract_subject. */
export function suggestApiCode(datasetName?: string): string | undefined {
	const code = (datasetName ?? "")
		.trim()
		.toLowerCase()
		.replace(/^v_/, "")
		.replace(/^svc_/, "")
		.replace(/[^a-z0-9_.-]+/g, "_")
		.replace(/^[^a-z0-9]+/, "")
		.slice(0, 64);
	return CODE_PATTERN.test(code) ? code : undefined;
}

/** Escapes XML 1.0 special characters and strips disallowed control characters. */
export function escapeXmlText(value: unknown): string {
	if (value == null) return "";
	const text = String(value);
	let out = "";
	for (let i = 0; i < text.length; i += 1) {
		const code = text.charCodeAt(i);
		const ch = text.charAt(i);
		if (ch === "&") {
			out += "&amp;";
		} else if (ch === "<") {
			out += "&lt;";
		} else if (ch === ">") {
			out += "&gt;";
		} else if (ch === '"') {
			out += "&quot;";
		} else if (ch === "'") {
			out += "&apos;";
		} else if ((code >= 0x20 || ch === "\t" || ch === "\n" || ch === "\r") && code !== 0xfffe && code !== 0xffff) {
			out += ch;
		}
	}
	return out;
}

/** Formats one CSV cell according to RFC 4180. */
export function formatCsvCell(value: unknown): string {
	if (value == null) return "";
	const text = typeof value === "object" ? JSON.stringify(value) : String(value);
	if (text.includes('"') || text.includes(",") || text.includes("\n") || text.includes("\r")) {
		return `"${text.replace(/"/g, '""')}"`;
	}
	return text;
}

/** Formats preview rows into RFC 4180 CSV text. */
export function formatPreviewAsCsv(headers: string[] | undefined, rows: Record<string, unknown>[] | undefined): string {
	const safeRows = Array.isArray(rows) ? rows : [];
	let cols = Array.isArray(headers) && headers.length > 0 ? headers : [];
	if (cols.length === 0 && safeRows.length > 0) {
		const seen = new Set<string>();
		const derived: string[] = [];
		for (const row of safeRows) {
			for (const key of Object.keys(row || {})) {
				if (!seen.has(key)) {
					seen.add(key);
					derived.push(key);
				}
			}
		}
		cols = derived;
	}
	if (cols.length === 0) return "";
	const lines: string[] = [cols.map(formatCsvCell).join(",")];
	for (const row of safeRows) {
		lines.push(cols.map((col) => formatCsvCell(row ? row[col] : "")).join(","));
	}
	return lines.join("\r\n");
}

/** Formats preview result into escaped XML matching dts-dataservice SimpleXml output. */
export function formatPreviewAsXml(result: ApiPreviewResult): string {
	const rows = Array.isArray(result.rows) ? result.rows : [];
	const headers = Array.isArray(result.headers) && result.headers.length > 0 ? result.headers : null;
	const lines: string[] = [
		'<?xml version="1.0" encoding="UTF-8"?>',
		"<response>",
		"  <status>200</status>",
		`  <code>${escapeXmlText(result.code ?? "")}</code>`,
		`  <name>${escapeXmlText(result.name ?? "")}</name>`,
		"  <rows>",
	];
	for (const row of rows) {
		lines.push("    <row>");
		const keys = headers ?? Object.keys(row || {});
		for (const key of keys) {
			lines.push(`      <col name="${escapeXmlText(key)}">${escapeXmlText(row ? row[key] : "")}</col>`);
		}
		lines.push("    </row>");
	}
	lines.push("  </rows>");
	lines.push("</response>");
	return lines.join("\n");
}

/** Formats preview result into JSON matching the open API response envelope. */
export function formatPreviewAsJson(result: ApiPreviewResult): string {
	return JSON.stringify(
		{
			status: 200,
			code: null,
			message: "OK",
			data: {
				code: result.code ?? "",
				name: result.name ?? "",
				headers: result.headers ?? [],
				rows: result.rows ?? [],
				rowCount: result.rowCount ?? (result.rows ? result.rows.length : 0),
				maskedColumns: result.maskedColumns ?? [],
			},
		},
		null,
		2,
	);
}

function buildCurlCommands(options: {
	code: string;
	filters: Record<string, unknown>;
	limit: number;
	allowWrite?: boolean;
	writePrimaryKey?: string | null;
	writableColumns?: string[];
}) {
	const origin = typeof window !== "undefined" && window.location?.origin ? window.location.origin : "https://<dts-host>";
	const baseUrl = `${origin}/dataservice${DATA_API_PATH_PREFIX}${encodeURIComponent(options.code)}`;
	const bodyObj: Record<string, unknown> = { limit: options.limit };
	if (Object.keys(options.filters).length > 0) {
		bodyObj.filters = options.filters;
	}
	const bodyJson = JSON.stringify(bodyObj).replace(/'/g, "'\\''");

	const jsonCurl = [
		`curl -X POST "${baseUrl}?format=json" \\`,
		`  -H "Authorization: Bearer <APP_TOKEN>" \\`,
		`  -H "Content-Type: application/json" \\`,
		`  -H "Accept: application/json" \\`,
		`  -d '${bodyJson}'`,
	].join("\n");

	const xmlCurl = [
		`# 支持 ?format=xml 或 Accept: application/xml`,
		`curl -X POST "${baseUrl}?format=xml" \\`,
		`  -H "Authorization: Bearer <APP_TOKEN>" \\`,
		`  -H "Content-Type: application/json" \\`,
		`  -H "Accept: application/xml" \\`,
		`  -d '${bodyJson}'`,
	].join("\n");

	const csvCurl = [
		`# 支持 ?format=csv 或 Accept: text/csv`,
		`curl -X POST "${baseUrl}?format=csv" \\`,
		`  -H "Authorization: Bearer <APP_TOKEN>" \\`,
		`  -H "Content-Type: application/json" \\`,
		`  -H "Accept: text/csv" \\`,
		`  -d '${bodyJson}'`,
	].join("\n");

	let writeCurl = "";
	if (options.allowWrite) {
		const sampleRow: Record<string, unknown> = {};
		if (options.writePrimaryKey) {
			sampleRow[options.writePrimaryKey] = "<pk_value>";
		}
		for (const col of (options.writableColumns ?? []).slice(0, 3)) {
			sampleRow[col] = "<value>";
		}
		const writeBody = JSON.stringify({ mode: options.writePrimaryKey ? "UPDATE" : "INSERT", row: sampleRow }).replace(
			/'/g,
			"'\\''",
		);
		writeCurl = [
			`# 受控写入端点（需在外部应用中开启该接口的「允许写入」）`,
			`curl -X POST "${baseUrl}/write" \\`,
			`  -H "Authorization: Bearer <APP_TOKEN>" \\`,
			`  -H "Content-Type: application/json" \\`,
			`  -d '${writeBody}'`,
		].join("\n");
	}

	return { jsonCurl, xmlCurl, csvCurl, writeCurl };
}

function parseScalarValue(raw: string): unknown {
	const trimmed = raw.trim();
	if (trimmed === "true") return true;
	if (trimmed === "false") return false;
	if (trimmed !== "" && /^-?\d+(\.\d+)?$/.test(trimmed)) {
		const num = Number(trimmed);
		if (Number.isFinite(num)) return num;
	}
	return raw;
}

const CLASSIFICATION_OPTIONS = [
	{ label: "公开", value: "PUBLIC" },
	{ label: "内部", value: "INTERNAL" },
	{ label: "秘密", value: "SECRET" },
	{ label: "机密", value: "CONFIDENTIAL" },
];

const DATA_PRODUCTS_PATH = "/catalog/data-products";

export default function Page() {
	const productsHref = useHref(DATA_PRODUCTS_PATH);
	const openProducts = useLinkClickHandler(DATA_PRODUCTS_PATH);
	const [searchParams] = useSearchParams();
	const journeyModelId = searchParams.get("modelId") || "";
	const journeyMetricId = searchParams.get("metricId") || "";
	const [services, setServices] = useState<ApiServiceSummary[]>([]);
	const [loading, setLoading] = useState(false);
	const [modalOpen, setModalOpen] = useState(false);
	const [editing, setEditing] = useState<ApiServiceSummary | null>(null);
	const [form] = Form.useForm<ApiServiceUpsertWithWrite>();
	const [datasets, setDatasets] = useState<{ id: string; name: string }[]>([]);
	const [datasetColumns, setDatasetColumns] = useState<string[]>([]);
	const [detailRow, setDetailRow] = useState<ApiServiceSummary | null>(null);

	// Debug / try preview drawer state
	const [previewTarget, setPreviewTarget] = useState<ApiServiceSummary | null>(null);
	const [previewDetail, setPreviewDetail] = useState<ApiServiceDetailWithWrite | null>(null);
	const [previewResult, setPreviewResult] = useState<ApiPreviewResult | null>(null);
	const [previewLoading, setPreviewLoading] = useState(false);
	const [previewFormat, setPreviewFormat] = useState<PreviewFormat>("table");
	const [previewLimit, setPreviewLimit] = useState<number>(10);
	const [filterInputMode, setFilterInputMode] = useState<FilterInputMode>("kv");
	const [filterPairs, setFilterPairs] = useState<FilterPair[]>([]);
	const [filterJsonText, setFilterJsonText] = useState<string>("{}");
	const [filterJsonError, setFilterJsonError] = useState<string | null>(null);

	const allowWriteWatched = Form.useWatch("allowWrite", form);

	const datasetOptions = useMemo(() => datasets.map((item) => ({ label: item.name, value: item.id })), [datasets]);
	const columnOptions = useMemo(
		() => datasetColumns.map((col) => ({ label: col, value: col })),
		[datasetColumns],
	);

	const loadServices = async () => {
		setLoading(true);
		try {
			const list = await apiServicesService.list();
			setServices(Array.isArray(list) ? (list as ApiServiceSummary[]) : []);
		} catch {
			// global interceptor handles the error toast
		} finally {
			setLoading(false);
		}
	};

	const loadDatasets = async () => {
		try {
			const resp: any = await listDatasets({ page: 0, size: 200 });
			const list = Array.isArray(resp?.content) ? resp.content : [];
			setDatasets(list.map((item: any) => ({ id: String(item.id), name: item.name || item.id })));
		} catch {
			// global interceptor handles the error toast
		}
	};

	const loadDatasetColumns = async (datasetId?: string, extraColumns: string[] = []) => {
		const merged = new Set<string>(extraColumns.filter((c) => typeof c === "string" && c.trim().length > 0));
		if (datasetId) {
			try {
				const fields = await getDatasetFields(datasetId);
				if (Array.isArray(fields)) {
					for (const field of fields) {
						if (field?.name && String(field.name).trim()) {
							merged.add(String(field.name).trim());
						}
					}
				}
			} catch {
				// Non-blocking: fall back to manual tag input or response schema columns
			}
		}
		setDatasetColumns(Array.from(merged));
	};

	useEffect(() => {
		void loadServices();
		void loadDatasets();
	}, []);

	const datasetName = (id?: string) => datasets.find((item) => item.id === id)?.name;

	const openModal = async (item?: ApiServiceSummary) => {
		let detail: ApiServiceDetailWithWrite | null = null;
		if (item?.id) {
			try {
				// the list has no description or write config; read detail so saving does not clear them
				detail = (await apiServicesService.detail(item.id)) as ApiServiceDetailWithWrite;
			} catch {
				return; // the shared request client shows the error
			}
		}
		const datasetId = item?.datasetId || detail?.datasetId || searchParams.get("datasetId") || undefined;
		const responseCols = Array.isArray(detail?.output)
			? detail.output
					.map((field: any) => (field?.name ? String(field.name).trim() : ""))
					.filter((name: string) => name.length > 0)
			: [];
		const existingWritable = Array.isArray(detail?.writableColumns) ? detail.writableColumns : [];
		setEditing(item || null);
		form.resetFields();
		form.setFieldsValue({
			code: item?.code || suggestApiCode(datasetName(datasetId)) || "",
			name: item?.name || "",
			classification: item?.classification || "INTERNAL",
			datasetId,
			description: detail?.description ?? "",
			allowWrite: Boolean(detail?.allowWrite),
			writePrimaryKey: detail?.writePrimaryKey ?? undefined,
			writableColumns: existingWritable,
		});
		setModalOpen(true);
		void loadDatasetColumns(datasetId, [
			...responseCols,
			...existingWritable,
			...(detail?.writePrimaryKey ? [detail.writePrimaryKey] : []),
		]);
	};

	const onDatasetChange = (datasetId?: string) => {
		void loadDatasetColumns(datasetId);
		if (editing || form.isFieldTouched("code")) return;
		const suggested = suggestApiCode(datasetName(datasetId));
		if (suggested) form.setFieldsValue({ code: suggested });
	};

	const saveService = async () => {
		try {
			const values = await form.validateFields();
			const allowWrite = Boolean(values.allowWrite);
			const writePrimaryKey =
				allowWrite && values.writePrimaryKey ? String(values.writePrimaryKey).trim() || null : null;
			const writableColumns =
				allowWrite && Array.isArray(values.writableColumns)
					? Array.from(
							new Set(
								values.writableColumns
									.map((col) => String(col ?? "").trim())
									.filter((col) => col.length > 0),
							),
						)
					: [];
			const payload: ApiServiceUpsertWithWrite = {
				...values,
				allowWrite,
				writePrimaryKey,
				writableColumns,
			};
			if (editing?.id) {
				await apiServicesService.update(editing.id, payload as ApiServiceUpsert);
				toast.success("API 服务已更新");
			} else {
				await apiServicesService.create(payload as ApiServiceUpsert);
				toast.success("API 服务已新建");
			}
			setModalOpen(false);
			await loadServices();
		} catch (error: any) {
			if (error?.errorFields) return;
		}
	};

	const disableService = async (id?: string) => {
		if (!id) return;
		try {
			await apiServicesService.disable(id);
			toast.success("API 服务已下线");
			await loadServices();
		} catch {
			// global interceptor handles the error toast
		}
	};

	const publishService = async (id?: string) => {
		if (!id) return;
		try {
			await apiServicesService.publish(id);
			toast.success("API 服务已发布，可在“共享交换 → 外部应用”授权给第三方系统");
			await loadServices();
		} catch {
			// global interceptor handles the error toast
		}
	};

	const resolvePreviewFilters = (): Record<string, unknown> | null => {
		if (filterInputMode === "json") {
			const raw = filterJsonText.trim();
			if (!raw) {
				setFilterJsonError(null);
				return {};
			}
			try {
				const parsed = JSON.parse(raw);
				if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
					setFilterJsonError("筛选参数必须是 JSON 对象，例如 {\"dept_code\": \"D001\"}");
					return null;
				}
				setFilterJsonError(null);
				return parsed as Record<string, unknown>;
			} catch {
				setFilterJsonError("JSON 格式不正确，请检查引号和括号");
				return null;
			}
		}
		setFilterJsonError(null);
		const out: Record<string, unknown> = {};
		for (const pair of filterPairs) {
			const key = pair.key.trim();
			if (!key) continue;
			out[key] = parseScalarValue(pair.value);
		}
		return out;
	};

	const runPreviewQuery = async (target: ApiServiceSummary, explicitPayload?: ApiPreviewRequest) => {
		if (!target.id) return;
		let payload: ApiPreviewRequest;
		if (explicitPayload) {
			payload = explicitPayload;
		} else {
			const filters = resolvePreviewFilters();
			if (filters === null) return;
			payload = {
				limit: previewLimit,
				...(Object.keys(filters).length > 0 ? { filters } : {}),
			};
		}
		setPreviewLoading(true);
		try {
			const result = await apiServicesService.tryInvoke(target.id, payload);
			setPreviewResult(result ?? {});
		} catch {
			// global interceptor handles the error toast
		} finally {
			setPreviewLoading(false);
		}
	};

	const openPreviewDrawer = async (record: ApiServiceSummary) => {
		if (!record.id) return;
		setPreviewTarget(record);
		setPreviewDetail(null);
		setPreviewResult(null);
		setPreviewFormat("table");
		setPreviewLimit(10);
		setFilterInputMode("kv");
		setFilterPairs([]);
		setFilterJsonText("{}");
		setFilterJsonError(null);

		// Fetch detail (for write config & output column suggestions) and run initial preview in parallel
		void apiServicesService
			.detail(record.id)
			.then((detail) => setPreviewDetail(detail as ApiServiceDetailWithWrite))
			.catch(() => {});
		await runPreviewQuery(record, { limit: 10 });
	};

	const previewColumnOptions = useMemo(() => {
		const cols = new Set<string>();
		for (const h of previewResult?.headers ?? []) {
			if (h) cols.add(h);
		}
		for (const field of previewDetail?.output ?? []) {
			if (field?.name) cols.add(String(field.name));
		}
		return Array.from(cols).map((col) => ({ value: col, label: col }));
	}, [previewDetail?.output, previewResult?.headers]);

	const activePreviewFilters = useMemo(() => {
		if (filterInputMode === "json") {
			try {
				const parsed = JSON.parse(filterJsonText.trim() || "{}");
				if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
					return parsed as Record<string, unknown>;
				}
			} catch {
				return {};
			}
			return {};
		}
		const out: Record<string, unknown> = {};
		for (const pair of filterPairs) {
			const key = pair.key.trim();
			if (key) out[key] = parseScalarValue(pair.value);
		}
		return out;
	}, [filterInputMode, filterJsonText, filterPairs]);

	const formattedJson = useMemo(
		() => (previewResult ? formatPreviewAsJson(previewResult) : ""),
		[previewResult],
	);
	const formattedXml = useMemo(
		() => (previewResult ? formatPreviewAsXml(previewResult) : ""),
		[previewResult],
	);
	const formattedCsv = useMemo(
		() => (previewResult ? formatPreviewAsCsv(previewResult.headers, previewResult.rows) : ""),
		[previewResult],
	);

	const curlExamples = useMemo(() => {
		if (!previewTarget) return null;
		return buildCurlCommands({
			code: previewTarget.code,
			filters: activePreviewFilters,
			limit: previewLimit,
			allowWrite: previewDetail?.allowWrite,
			writePrimaryKey: previewDetail?.writePrimaryKey,
			writableColumns: previewDetail?.writableColumns,
		});
	}, [activePreviewFilters, previewDetail, previewLimit, previewTarget]);

	const copyText = async (text: string, label: string) => {
		if (!text) return;
		if (await writeTextToClipboard(text)) {
			toast.success(`${label}已复制`);
		} else {
			toast.error("复制失败，请手动选中复制");
		}
	};

	const columns: ColumnsType<ApiServiceSummary> = [
		{
			title: "名称",
			dataIndex: "name",
			render: (v) => v || "-",
			sorter: (a, b) => (a.name || "").localeCompare(b.name || ""),
		},
		{ title: "对外地址", dataIndex: "path", render: (v, record) => v || `${DATA_API_PATH_PREFIX}${record.code}` },
		{ title: "密级", dataIndex: "classification", width: 120, render: (v) => <Tag>{classificationLabel(v)}</Tag> },
		{ title: "状态", dataIndex: "status", width: 120, render: (v) => <Tag>{statusLabel(v, "-")}</Tag> },
		{ title: "近7日调用", dataIndex: "recentCalls", width: 120, render: (v) => v ?? 0 },
		actionColumn<ApiServiceSummary>(
			(record) => [
				{ key: "detail", label: "详情", onClick: () => setDetailRow(record) },
				{ key: "invoke", label: "试查", onClick: () => void openPreviewDrawer(record) },
				{ key: "edit", label: "编辑", onClick: () => void openModal(record) },
				record.status === "PUBLISHED"
					? { key: "offline", label: "下线", danger: true, onClick: () => disableService(record.id) }
					: { key: "publish", label: "发布", onClick: () => publishService(record.id) },
			],
			{ maxActions: 4 },
		),
	];

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据服务中心 / 数据 API 管理"
				actions={
					<Space>
						<Button href={productsHref} onClick={openProducts}>
							按产品批量发布
						</Button>
						<Button type="primary" onClick={() => void openModal()}>
							新建 API
						</Button>
					</Space>
				}
			/>
			<JourneyContextBar stage="service" />
			<Card>
				{journeyModelId || journeyMetricId ? (
					<Alert
						className="mb-4"
						type="info"
						showIcon
						message={`来源模型：${journeyModelId || "待绑定"} · 来源指标：${journeyMetricId || "待绑定"}`}
					/>
				) : null}
				<CompactTable rowKey={(record) => record.id} columns={columns} dataSource={services} loading={loading} />
			</Card>

			<Modal
				open={modalOpen}
				title={editing ? "编辑 API 服务" : "新建 API 服务"}
				onCancel={() => setModalOpen(false)}
				onOk={saveService}
				okText="保存"
				destroyOnClose
				width={720}
			>
				<Form form={form} layout="vertical">
					<Form.Item label="服务名称" name="name" rules={[{ required: true, message: "请输入名称" }]}>
						<Input />
					</Form.Item>
					<Form.Item
						label="服务编码"
						name="code"
						tooltip="编码就是对外地址的最后一段，也是外部应用授权的依据，创建后不能修改"
						extra={editing ? undefined : "选择数据集后自动带出，可修改"}
						rules={[
							{ required: true, message: "请输入编码" },
							{ pattern: CODE_PATTERN, message: "字母或数字开头，可含下划线、点和短横线，2～64 位" },
						]}
					>
						<Input maxLength={64} disabled={Boolean(editing)} addonBefore={DATA_API_PATH_PREFIX} />
					</Form.Item>
					<Form.Item
						label="数据集"
						name="datasetId"
						tooltip="发布前必须绑定数据集；未指定返回字段时默认返回数据集全部字段"
					>
						<Select
							options={datasetOptions}
							allowClear
							showSearch
							optionFilterProp="label"
							onChange={onDatasetChange}
						/>
					</Form.Item>
					<Form.Item label="密级" name="classification">
						<Select options={CLASSIFICATION_OPTIONS} />
					</Form.Item>
					<Form.Item label="描述" name="description">
						<Input.TextArea rows={3} />
					</Form.Item>

					<Divider orientation="left" plain>
						受控写入配置
					</Divider>
					<Form.Item
						label="允许受控写入"
						name="allowWrite"
						valuePropName="checked"
						tooltip="默认关闭；开启后还需在“外部应用 → 接口授权”中显式勾选「允许写入」才能调用写入端点"
					>
						<Switch checkedChildren="开启" unCheckedChildren="关闭" />
					</Form.Item>
					{allowWriteWatched ? (
						<>
							<Form.Item
								label="写入主键字段"
								name="writePrimaryKey"
								tooltip="用于 UPDATE 模式定位更新记录；仅使用 INSERT 模式时可留空"
							>
								<AutoComplete
									options={columnOptions}
									allowClear
									placeholder="如 id（从数据集字段选择或手动输入）"
									filterOption={(inputValue, option) =>
										String(option?.value ?? "")
											.toLowerCase()
											.includes(inputValue.toLowerCase())
									}
								/>
							</Form.Item>
							<Form.Item
								label="可写入字段白名单"
								name="writableColumns"
								tooltip="仅白名单内的字段允许被外部应用通过 /write 端点写入或更新"
								rules={[
									{
										required: true,
										type: "array",
										min: 1,
										message: "开启受控写入时至少配置一个可写入字段",
									},
								]}
							>
								<Select
									mode="tags"
									allowClear
									tokenSeparators={[",", " "]}
									options={columnOptions}
									placeholder="选择数据集字段或输入字段名回车添加"
								/>
							</Form.Item>
						</>
					) : null}
				</Form>
			</Modal>

			<Drawer
				open={previewTarget !== null}
				onClose={() => setPreviewTarget(null)}
				title={previewTarget ? `接口试查与调试：${previewTarget.name || previewTarget.code}` : "接口试查与调试"}
				width={960}
				destroyOnClose
				extra={
					previewTarget ? (
						<Space>
							<Tag>{`${DATA_API_PATH_PREFIX}${previewTarget.code}`}</Tag>
							{previewDetail?.allowWrite ? <Tag color="blue">支持受控写入</Tag> : null}
						</Space>
					) : null
				}
			>
				<div className="space-y-4">
					<Card size="small" title="试查参数">
						<div className="space-y-3">
							<div className="flex flex-wrap items-center justify-between gap-3">
								<Space wrap>
									<Text>返回条数 (limit)</Text>
									<InputNumber
										min={1}
										max={10}
										precision={0}
										value={previewLimit}
										onChange={(val) => setPreviewLimit(val && val > 0 ? Math.min(10, val) : 10)}
										style={{ width: 90 }}
									/>
									<Text type="secondary">试查最多返回 10 行</Text>
								</Space>
								<Space>
									<Segmented
										size="small"
										value={filterInputMode}
										onChange={(value) => {
											setFilterInputMode(value as FilterInputMode);
											setFilterJsonError(null);
										}}
										options={[
											{ label: "键值对", value: "kv" },
											{ label: "JSON", value: "json" },
										]}
									/>
									<Button
										type="primary"
										loading={previewLoading}
										onClick={() => previewTarget && void runPreviewQuery(previewTarget)}
									>
										执行试查
									</Button>
								</Space>
							</div>

							{filterInputMode === "kv" ? (
								<div className="space-y-2">
									{filterPairs.map((pair, idx) => (
										<div key={pair.id} className="flex items-center gap-2">
											<AutoComplete
												style={{ width: 240 }}
												options={previewColumnOptions}
												value={pair.key}
												placeholder="筛选字段名"
												onChange={(val) =>
													setFilterPairs((prev) =>
														prev.map((item, i) => (i === idx ? { ...item, key: val } : item)),
													)
												}
												filterOption={(inputValue, option) =>
													String(option?.value ?? "")
														.toLowerCase()
														.includes(inputValue.toLowerCase())
												}
											/>
											<Input
												style={{ flex: 1 }}
												value={pair.value}
												placeholder="筛选值（文本、数字或 true/false）"
												onChange={(event) => {
													const nextVal = event.target.value;
													setFilterPairs((prev) =>
														prev.map((item, i) => (i === idx ? { ...item, value: nextVal } : item)),
													);
												}}
											/>
											<Button
												danger
												size="small"
												onClick={() => setFilterPairs((prev) => prev.filter((_, i) => i !== idx))}
											>
												删除
											</Button>
										</div>
									))}
									<Button
										size="small"
										type="dashed"
										onClick={() =>
											setFilterPairs((prev) => [...prev, { id: Date.now() + prev.length, key: "", value: "" }])
										}
									>
										+ 添加筛选条件
									</Button>
								</div>
							) : (
								<div className="space-y-2">
									<Input.TextArea
										rows={3}
										value={filterJsonText}
										onChange={(event) => setFilterJsonText(event.target.value)}
										placeholder='{"dept_code": "D001", "status": "ACTIVE"}'
									/>
									{filterJsonError ? <Alert type="error" showIcon message={filterJsonError} /> : null}
								</div>
							)}
						</div>
					</Card>

					<Card
						size="small"
						title={
							<Space>
								<span>响应预览</span>
								{previewResult ? (
									<Text type="secondary">共 {previewResult.rowCount ?? previewResult.rows?.length ?? 0} 行</Text>
								) : null}
							</Space>
						}
						extra={
							<Space>
								<Segmented
									size="small"
									value={previewFormat}
									onChange={(value) => setPreviewFormat(value as PreviewFormat)}
									options={[
										{ label: "表格", value: "table" },
										{ label: "JSON", value: "json" },
										{ label: "XML", value: "xml" },
										{ label: "CSV", value: "csv" },
									]}
								/>
								{previewFormat !== "table" && previewResult ? (
									<Button
										size="small"
										onClick={() => {
											const text =
												previewFormat === "json"
													? formattedJson
													: previewFormat === "xml"
														? formattedXml
														: formattedCsv;
											void copyText(text, previewFormat.toUpperCase());
										}}
									>
										复制内容
									</Button>
								) : null}
							</Space>
						}
					>
						{previewResult?.maskedColumns?.length ? (
							<Alert
								className="mb-3"
								type="info"
								showIcon
								message={`已打码字段：${previewResult.maskedColumns.join("、")}`}
							/>
						) : null}

						<Spin spinning={previewLoading}>
							{previewFormat === "table" ? (
								<CompactTable
									rowKey={(_, index) => String(index)}
									columns={(previewResult?.headers ?? []).map((header) => ({
										title: header,
										dataIndex: header,
										render: (value: unknown) => (value == null ? "-" : String(value)),
									}))}
									dataSource={previewResult?.rows ?? []}
									scroll={{ x: "max-content" }}
									locale={{ emptyText: "没有查到数据" }}
								/>
							) : (
								<pre
									className="m-0 max-h-96 overflow-auto rounded bg-muted p-3 text-xs leading-relaxed"
									data-testid={`preview-output-${previewFormat}`}
								>
									{previewFormat === "json"
										? formattedJson
										: previewFormat === "xml"
											? formattedXml
											: formattedCsv || "(无数据)"}
								</pre>
							)}
						</Spin>
					</Card>

					{curlExamples ? (
						<Card size="small" title="外部调用示例 (curl)">
							<Tabs
								size="small"
								items={[
									{
										key: "json",
										label: "JSON (?format=json)",
										children: (
											<div className="space-y-2">
												<pre className="m-0 overflow-auto rounded bg-muted p-3 text-xs">{curlExamples.jsonCurl}</pre>
												<Button size="small" onClick={() => void copyText(curlExamples.jsonCurl, "JSON curl")}>
													复制命令
												</Button>
											</div>
										),
									},
									{
										key: "xml",
										label: "XML (?format=xml / Accept)",
										children: (
											<div className="space-y-2">
												<pre className="m-0 overflow-auto rounded bg-muted p-3 text-xs">{curlExamples.xmlCurl}</pre>
												<Button size="small" onClick={() => void copyText(curlExamples.xmlCurl, "XML curl")}>
													复制命令
												</Button>
											</div>
										),
									},
									{
										key: "csv",
										label: "CSV (?format=csv / Accept)",
										children: (
											<div className="space-y-2">
												<pre className="m-0 overflow-auto rounded bg-muted p-3 text-xs">{curlExamples.csvCurl}</pre>
												<Button size="small" onClick={() => void copyText(curlExamples.csvCurl, "CSV curl")}>
													复制命令
												</Button>
											</div>
										),
									},
									...(curlExamples.writeCurl
										? [
												{
													key: "write",
													label: "受控写入 (/write)",
													children: (
														<div className="space-y-2">
															<pre className="m-0 overflow-auto rounded bg-muted p-3 text-xs">{curlExamples.writeCurl}</pre>
															<Button
																size="small"
																onClick={() => void copyText(curlExamples.writeCurl, "写入 curl")}
															>
																复制命令
															</Button>
														</div>
													),
												},
											]
										: []),
								]}
							/>
						</Card>
					) : null}
				</div>
			</Drawer>

			<RecordDetailDrawer<ApiServiceSummary>
				open={detailRow !== null}
				onClose={() => setDetailRow(null)}
				record={detailRow}
				columns={columns}
				title="API 服务详情"
			/>
		</div>
	);
}
