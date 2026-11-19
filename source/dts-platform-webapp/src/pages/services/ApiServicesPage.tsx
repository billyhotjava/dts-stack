import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { Alert, Button, Card, Form, Input, Modal, Select, Space, Tag } from "antd";
import { actionColumn, CompactTable, RecordDetailDrawer } from "@/components/table";
import type { ColumnsType } from "antd/es/table";
import {} from "@ant-design/icons";
import { useHref, useLinkClickHandler, useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { JourneyContextBar } from "@/components/journey";
import apiServicesService, {
	type ApiPreviewResult,
	type ApiServiceSummary,
	type ApiServiceUpsert,
} from "@/api/services/apiServicesService";
import { listDatasets } from "@/api/platformApi";
import { classificationLabel, statusLabel } from "@/utils/customerDisplayLabels";

/** Sprint110 F6: the external address is fixed by the code and served by dts-dataservice. */
const DATA_API_PATH_PREFIX = "/openapi/data/v1/";

/** Same rule as the backend: the code becomes the external address and cannot change after creation. */
const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{1,63}$/;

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
	const [form] = Form.useForm<ApiServiceUpsert>();
	const [datasets, setDatasets] = useState<{ id: string; name: string }[]>([]);
	const [preview, setPreview] = useState<{ name: string; result: ApiPreviewResult } | null>(null);
	const [detailRow, setDetailRow] = useState<ApiServiceSummary | null>(null);

	const datasetOptions = useMemo(() => datasets.map((item) => ({ label: item.name, value: item.id })), [datasets]);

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

	useEffect(() => {
		void loadServices();
		void loadDatasets();
	}, []);

	const datasetName = (id?: string) => datasets.find((item) => item.id === id)?.name;

	const openModal = async (item?: ApiServiceSummary) => {
		let description = "";
		if (item?.id) {
			try {
				// the list has no description; read it so saving the form does not clear it
				description = (await apiServicesService.detail(item.id))?.description ?? "";
			} catch {
				return; // the shared request client shows the error
			}
		}
		const datasetId = item?.datasetId || searchParams.get("datasetId") || undefined;
		setEditing(item || null);
		form.resetFields();
		form.setFieldsValue({
			code: item?.code || suggestApiCode(datasetName(datasetId)) || "",
			name: item?.name || "",
			classification: item?.classification || "INTERNAL",
			datasetId,
			description,
		});
		setModalOpen(true);
	};

	const onDatasetChange = (datasetId?: string) => {
		if (editing || form.isFieldTouched("code")) return;
		const suggested = suggestApiCode(datasetName(datasetId));
		if (suggested) form.setFieldsValue({ code: suggested });
	};

	const saveService = async () => {
		try {
			const values = await form.validateFields();
			if (editing?.id) {
				await apiServicesService.update(editing.id, values);
				toast.success("API 服务已更新");
			} else {
				await apiServicesService.create(values);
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

	const tryInvoke = async (record: ApiServiceSummary) => {
		if (!record.id) return;
		try {
			const result = await apiServicesService.tryInvoke(record.id, {});
			setPreview({ name: record.name || record.code, result: result ?? {} });
		} catch {
			// global interceptor handles the error toast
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
				{ key: "invoke", label: "试查", onClick: () => tryInvoke(record) },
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
				</Form>
			</Modal>

			<Modal
				open={preview !== null}
				onCancel={() => setPreview(null)}
				footer={null}
				title={preview ? `试查结果：${preview.name}（前 10 行）` : "试查结果"}
				width={900}
				destroyOnClose
			>
				{preview?.result.maskedColumns?.length ? (
					<Alert className="mb-3" type="info" showIcon message={`已打码字段：${preview.result.maskedColumns.join("、")}`} />
				) : null}
				<CompactTable
					rowKey={(_, index) => String(index)}
					columns={(preview?.result.headers ?? []).map((header) => ({
						title: header,
						dataIndex: header,
						render: (value: unknown) => (value == null ? "-" : String(value)),
					}))}
					dataSource={preview?.result.rows ?? []}
					scroll={{ x: "max-content" }}
					locale={{ emptyText: "没有查到数据" }}
				/>
			</Modal>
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
