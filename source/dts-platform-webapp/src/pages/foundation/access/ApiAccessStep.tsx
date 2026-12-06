import { Alert, Button, Collapse, Form, Input, InputNumber, Select, Space, Table, Tag, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router";
import type { ApiConnectionTestResultDTO } from "@/api/ingestion";
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import YonbipOpmCredentialModal from "./YonbipOpmCredentialModal";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { buildApiOdsTableName, normalizeIdentifier, normalizeText } from "./shared/ingestionFormHelpers";

const previewStatusLabels = {
	response_limit: "响应超过预览容量",
	timeout: "预览超时",
	snapshot_incomplete: "已连接 · 快照完整性检查未通过",
	invalid_sample: "已连接 · 接口响应未通过校验",
};

const formatPreviewCell = (value: unknown): string => {
	if (value === null || value === undefined) return "-";
	if (typeof value === "string") return value;
	if (typeof value === "number" || typeof value === "boolean") return String(value);
	try {
		return JSON.stringify(value);
	} catch {
		return String(value);
	}
};

type Props = {
	form: FormInstance<AccessPlanFormValues>;
	phase?: "source" | "resource";
	dataSources: InfraDataSource[];
	preview: ApiConnectionTestResultDTO | null;
	previewing: boolean;
	onPreview: () => void;
	onPreviewInputChange: () => void;
};

export function ApiAccessStep({
	form,
	phase = "resource",
	dataSources,
	preview,
	previewing,
	onPreview,
	onPreviewInputChange,
}: Props) {
	const navigate = useNavigate();
	const sourceSystem = Form.useWatch("sourceSystem", form);
	const apiResourceId = Form.useWatch("apiResourceId", form);
	const apiResourcePath = Form.useWatch("apiResourcePath", form);
	const apiTargetTable = Form.useWatch("apiTargetTable", form);
	const apiMethod = Form.useWatch("apiMethod", form) || form.getFieldValue("apiMethod") || "GET";
	const apiBodyTemplateJson = Form.useWatch("apiBodyTemplateJson", form) ?? form.getFieldValue("apiBodyTemplateJson");
	const selectedSourceId = Form.useWatch("sourceDataSourceId", { form, preserve: true }) ?? form.getFieldValue("sourceDataSourceId");
	const signature = Form.useWatch("apiOpmBodySignature", { form, preserve: true });
	const [signing, setSigning] = useState<{ requestBody: string; sourceId: string } | null>(null);
	const syncMode = Form.useWatch("syncMode", form);
	const apiCursorType = Form.useWatch("apiCursorType", form) || form.getFieldValue("apiCursorType") || "field";
	const apiLandingWriteMode = Form.useWatch("apiLandingWriteMode", form) as string | undefined;
	const [responsePanelKeys, setResponsePanelKeys] = useState<string[]>([]);
	const manualTargetRef = useRef(false);
	const lastAutoTargetRef = useRef("");

	const canPreview = apiMethod === "GET" ||
		(apiMethod === "POST" && (apiResourcePath ?? form.getFieldValue("apiResourcePath"))?.trim() === "/nccloud/api/pim/bi/queryData");

	const previewSampleRows = useMemo(() => {
		if (!preview?.connected || !Array.isArray(preview.sampleRecords) || preview.sampleRecords.length === 0) {
			return [];
		}
		return preview.sampleRecords.slice(0, 5).map((record, index) => ({
			__rowKey: index,
			...(record && typeof record === "object" && !Array.isArray(record) ? record : { value: record }),
		}));
	}, [preview]);

	const previewColumns = useMemo(() => {
		if (previewSampleRows.length === 0) return [];
		const keys: string[] = [];
		const seen = new Set<string>();
		for (const row of previewSampleRows) {
			for (const key of Object.keys(row)) {
				if (key === "__rowKey" || seen.has(key)) continue;
				seen.add(key);
				keys.push(key);
			}
		}
		return keys.map((key) => ({
			title: key,
			dataIndex: key,
			key,
			width: 160,
			ellipsis: { showTitle: false },
			render: (value: unknown) => {
				const text = formatPreviewCell(value);
				return (
					<span title={text} className="block max-w-[220px] truncate font-mono text-xs">
						{text}
					</span>
				);
			},
		}));
	}, [previewSampleRows]);

	const applyYonbipOpmPreset = () => {
		const currentPath = normalizeText(form.getFieldValue("apiResourcePath"));
		form.setFieldsValue({
			apiMethod: "POST",
			apiResourcePath: currentPath || "/nccloud/api/pim/bi/queryData",
			apiRecordPath: "data.datas",
			apiBodyTemplateJson: form.getFieldValue("apiBodyTemplateJson") || "{}",
			apiPageParam: undefined,
			apiSizeParam: undefined,
			apiPageSize: undefined,
			apiResponsePolicy: {
				successPath: "success",
				successValue: "true",
				codePath: "code",
				successCode: "1000000000",
				totalPath: "data.total",
			},
			apiLandingWriteMode: "replace_snapshot",
		});
		setResponsePanelKeys(["response-and-landing"]);
		onPreviewInputChange();
	};

	const derivedResourceId =
		normalizeText(apiResourceId) ||
		normalizeIdentifier(normalizeText(apiResourcePath).replace(/^\//, "").replace(/[?#].*$/, "")) ||
		"resource";
	const suggestedTargetTable = buildApiOdsTableName(sourceSystem, derivedResourceId);

	useEffect(() => {
		if (phase !== "resource") return;
		const current = normalizeText(apiTargetTable);
		if (current && !lastAutoTargetRef.current && current !== suggestedTargetTable) {
			// Editing an existing task with a custom target table: respect it until cleared.
			manualTargetRef.current = true;
			return;
		}
		if (!manualTargetRef.current) {
			if (current !== suggestedTargetTable) {
				lastAutoTargetRef.current = suggestedTargetTable;
				form.setFieldValue("apiTargetTable", suggestedTargetTable);
			}
		}
	}, [apiTargetTable, form, phase, suggestedTargetTable]);

	if (phase === "source") {
		return (
			<div className="space-y-5">
				<div className="flex flex-wrap items-center justify-between gap-2">
					<Typography.Title level={4} className="!mb-0">
						选择 API 连接
					</Typography.Title>
					<Space wrap>
						<Button type="link" className="h-auto p-0" onClick={() => navigate("/foundation/connections")}>
							管理连接
						</Button>
						<Button type="link" className="h-auto p-0" onClick={() => navigate("/foundation/connections?create=1")}>
							新建连接
						</Button>
					</Space>
				</div>
				<div className="grid gap-4 md:grid-cols-2">
					<Form.Item name="name" label="任务名称" rules={[{ required: true, message: "请输入任务名称" }]}>
						<Input placeholder="例如：CRM 订单 API" />
					</Form.Item>
					<Form.Item
						name="sourceDataSourceId"
						label="API 连接"
						rules={[{ required: true, message: "请选择 API 连接" }]}
					>
						<Select
							showSearch
							optionFilterProp="label"
							onChange={onPreviewInputChange}
							options={dataSources.map((item) => ({ label: `${item.name} · ${item.type}`, value: item.id }))}
						/>
					</Form.Item>
				</div>
				<Form.Item name="description" label="用途说明">
					<Input.TextArea rows={2} />
				</Form.Item>
			</div>
		);
	}

	return (
		<div className="space-y-5">
			<div className="flex flex-wrap items-center justify-between gap-2">
				<Typography.Title level={4} className="!mb-0">
					定义 API 资源
				</Typography.Title>
				<Button type="link" size="small" className="h-auto p-0" onClick={applyYonbipOpmPreset}>
					套用用友 OPM 首期模板
				</Button>
			</div>
			<div className="grid gap-4 md:grid-cols-3">
				<Form.Item name="sourceSystem" label="来源系统标识">
					<Input placeholder="CRM" />
				</Form.Item>
				<Form.Item name="apiResourceId" label="资源标识">
					<Input placeholder="orders" />
				</Form.Item>
				<Form.Item name="apiResourceDisplayName" label="显示名称">
					<Input placeholder="订单" />
				</Form.Item>
			</div>
			<Form.Item
				name="apiTargetTable"
				label="目标表名"
				rules={[{ required: true, message: "请输入 API 目标表名" }]}
				extra="可使用 table 或 schema.table，默认按 ods_api_<来源系统>_<资源标识> 生成。已有的兼容 API 原始表可接收完整的响应记录，业务字段可在模型工作台提取。"
			>
				<Input
					placeholder={suggestedTargetTable}
					onChange={(event) => {
						const next = event.target.value.trim();
						if (!next) {
							manualTargetRef.current = false;
						} else if (next !== lastAutoTargetRef.current) {
							manualTargetRef.current = true;
						}
					}}
				/>
			</Form.Item>
			<div className="grid gap-4 md:grid-cols-[140px_1fr]">
				<Form.Item name="apiMethod" label="请求方法" rules={[{ required: true }]}>
					<Select
						onChange={(nextMethod) => {
							if (nextMethod === "POST" && !normalizeText(form.getFieldValue("apiBodyTemplateJson"))) {
								form.setFieldValue("apiBodyTemplateJson", "{}");
							}
							onPreviewInputChange();
						}}
						options={["GET", "POST", "PUT", "PATCH"].map((value) => ({ label: value, value }))}
					/>
				</Form.Item>
				<Form.Item name="apiResourcePath" label="资源路径" rules={[{ required: true, message: "请输入资源路径" }]}>
					<Input placeholder="/v1/orders" onChange={onPreviewInputChange} />
				</Form.Item>
			</div>
			<Form.Item name="apiRecordPath" label="记录路径">
				<Input placeholder="例如：data.items；响应本身为数组时留空" onChange={onPreviewInputChange} />
			</Form.Item>
			{apiMethod !== "GET" ? (
				<Form.Item
					name="apiBodyTemplateJson"
					label={
						<Space size={8}>
							<span>请求体（JSON）</span>
							{!normalizeText(apiBodyTemplateJson) ? (
								<Button
									type="link"
									size="small"
									className="h-auto p-0 text-xs"
									onClick={() => {
										form.setFieldValue("apiBodyTemplateJson", "{}");
										onPreviewInputChange();
									}}
								>
									填入 {"{}"}
								</Button>
							) : null}
						</Space>
					}
					extra={
						!normalizeText(apiBodyTemplateJson)
							? "当前为空（灰色占位符不会自动保存）；用友 OPM 首期请点上方「填入 {}」或点击右上角「套用用友 OPM 首期模板」。"
							: "用友 OPM 默认签名对应 {}。自定义正文请生成资源签名，空格和换行也参与计算。"
					}
				>
					<Input.TextArea rows={3} placeholder="{}" onChange={onPreviewInputChange} />
				</Form.Item>
			) : null}
			{apiMethod === "POST" && (
				<Space wrap>
					<Button
						size="small"
						disabled={!selectedSourceId || !apiBodyTemplateJson?.trim()}
						onClick={() => {
							if (apiBodyTemplateJson && selectedSourceId) setSigning({ requestBody: apiBodyTemplateJson, sourceId: selectedSourceId });
						}}
					>
						{signature ? "重新生成用友业务签名" : "为此资源生成用友业务签名"}
					</Button>
					{signature && apiBodyTemplateJson === "{}" && (
						<Button type="link" onClick={() => {
							form.setFieldsValue({ apiOpmBodySignature: undefined, apiOpmSignedBody: undefined, apiOpmSignedSourceId: undefined });
							onPreviewInputChange();
						}}>使用连接默认签名</Button>
					)}
				</Space>
			)}
			{signing && (
				<YonbipOpmCredentialModal
					open
					signing={{ requestBody: signing.requestBody, dataSourceId: signing.sourceId }}
					onClose={() => setSigning(null)}
					onSign={(value) => {
						form.setFieldsValue({
							apiOpmBodySignature: value,
							apiOpmSignedBody: signing.requestBody,
							apiOpmSignedSourceId: signing.sourceId,
						});
						onPreviewInputChange();
					}}
				/>
			)}

			<div>
				<Typography.Text strong>分页参数</Typography.Text>
				<div className="mt-3 grid gap-4 md:grid-cols-3">
					<Form.Item name="apiPageParam" label="页码参数">
						<Input placeholder="page" onChange={onPreviewInputChange} />
					</Form.Item>
					<Form.Item name="apiSizeParam" label="每页数量参数">
						<Input placeholder="pageSize" onChange={onPreviewInputChange} />
					</Form.Item>
					<Form.Item name="apiPageSize" label="每页数量">
						<InputNumber min={1} max={10000} className="w-full" onChange={onPreviewInputChange} />
					</Form.Item>
				</div>
			</div>
			<div>
				<Typography.Text strong>增量游标（仅增量采集时使用）</Typography.Text>
				<Typography.Paragraph type="secondary" className="mt-2">
					接口需提供可靠的变更字段或游标。全量采集不使用这里的增量起点，分页参数不会自动提供增量或删除识别能力。
				</Typography.Paragraph>
				<div className="mt-3 grid gap-4 md:grid-cols-2">
					<Form.Item name="apiCursorField" label="响应游标字段">
						<Input placeholder="updatedAt" onChange={onPreviewInputChange} />
					</Form.Item>
					<Form.Item name="apiCursorParam" label="请求参数名">
						<Input placeholder="updatedAfter" onChange={onPreviewInputChange} />
					</Form.Item>
					<Form.Item name="apiCursorType" label="游标类型" initialValue="field">
						<Select
							options={[
								{ value: "field", label: "文本/默认 (field)" },
								{ value: "datetime", label: "日期时间 (datetime)" },
								{ value: "numeric", label: "数值 (numeric)" },
							]}
							onChange={onPreviewInputChange}
						/>
					</Form.Item>
					<Form.Item name="apiCursorInitialValue" label="初始游标值">
						<Input
							placeholder={apiCursorType === "datetime" ? "例如 2026-01-01T00:00:00Z" : "首次增量起始值（可选）"}
							onChange={onPreviewInputChange}
						/>
					</Form.Item>
					{apiCursorType === "datetime" ? (
						<Form.Item
							name="apiCursorLookbackSeconds"
							label="回看秒数"
							extra="可选：每次增量拉取前向回退的秒数窗口（0 ~ 2592000）"
						>
							<InputNumber min={0} max={2592000} precision={0} className="w-full" onChange={onPreviewInputChange} />
						</Form.Item>
					) : null}
				</div>
			</div>
			<Collapse
				activeKey={responsePanelKeys}
				onChange={(keys) => setResponsePanelKeys(Array.isArray(keys) ? keys.map(String) : keys ? [String(keys)] : [])}
				items={[
					{
						key: "response-and-landing",
						label: "响应校验与写入方式",
						forceRender: true,
						children: (
							<div className="grid gap-x-4 md:grid-cols-2">
								<Form.Item name={["apiResponsePolicy", "successPath"]} label="成功标识路径">
									<Input placeholder="例如 success" onChange={onPreviewInputChange} />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "successValue"]} label="成功标识值">
									<Input placeholder="例如 true" onChange={onPreviewInputChange} />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "codePath"]} label="业务状态码路径">
									<Input placeholder="例如 status.code" onChange={onPreviewInputChange} />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "successCode"]} label="业务成功状态码">
									<Input placeholder="例如 0" onChange={onPreviewInputChange} />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "totalPath"]} label="记录总数路径">
									<Input placeholder="例如 data.total" onChange={onPreviewInputChange} />
								</Form.Item>
								<Form.Item
									name="apiLandingWriteMode"
									label="写入方式"
									initialValue="append_dedup"
								extra="追加去重按记录哈希写入。Upsert 使用业务主键更新。全量快照替换须配置业务成功条件和总数路径，全部记录校验完成后才替换旧数据。"
								>
									<Select
										onChange={onPreviewInputChange}
										options={[
											{ value: "append_dedup", label: "追加去重" },
											{ value: "upsert", label: "按业务主键增量更新 (Upsert)" },
											{ value: "replace_snapshot", label: "全量快照替换", disabled: syncMode === "incremental" },
										]}
									/>
								</Form.Item>
								<Form.Item
									name="businessKeyFields"
									label="业务主键字段（Upsert，逗号分隔）"
									rules={
										apiLandingWriteMode === "upsert"
											? [{ required: true, message: "Upsert 写入方式需要填写业务主键字段" }]
											: undefined
									}
									extra="选择 Upsert 写入方式时必填，支持点号路径（如 data.id），多个字段用逗号分隔；未启用 Upsert 时可留空。"
								>
									<Input
										placeholder="例如：id 或 tenant_id,order_id"
										disabled={apiLandingWriteMode === "replace_snapshot"}
										onChange={onPreviewInputChange}
									/>
								</Form.Item>
							</div>
						),
					},
				]}
			/>
			{canPreview ? (
				<Space wrap align="center">
					<Button type="primary" ghost loading={previewing} onClick={onPreview}>
						测试并预览小样本
					</Button>
					{apiMethod === "POST" ? (
						<Typography.Text type="secondary" className="text-xs">
							用友预算执行明细接口返回整份数据。预览限 1 MiB，展示前 5 条。
						</Typography.Text>
					) : null}
				</Space>
			) : (
				<Typography.Text type="secondary">{apiMethod === "POST" ? "该 POST 接口未登记为只读查询，暂不提供预览。" : "保存后可手动执行任务，并在目标表中核对采集结果。"}</Typography.Text>
			)}
			{canPreview && preview ? (
				<div className="space-y-3">
					<Alert
						showIcon
						type={preview.connected && !preview.previewStatus ? "success" : "warning"}
						message={
							preview.previewStatus
								? previewStatusLabels[preview.previewStatus]
								: preview.connected
								? `连接成功 · HTTP ${preview.httpStatus ?? 200} · 本页返回 ${preview.sampleCount ?? 0} 条${
										preview.elapsedMs != null ? ` · ${preview.elapsedMs} ms` : ""
									}`
								: "连接未通过"
						}
						description={
							preview.previewStatus ? preview.message : preview.connected
								? preview.sampleCount === 0 && !preview.recordPathResolved
									? "当前未填写记录路径，如需提取业务明细行请填写「记录路径」（例如 data.datas）。"
									: undefined
								: [preview.message, preview.advice].filter(Boolean).join("；") || "请检查托管连接与资源定义后重试。"
						}
					/>
					{previewSampleRows.length > 0 ? (
						<div className="rounded-lg border border-slate-200/80 bg-white p-3">
							<div className="mb-2 flex flex-wrap items-center justify-between gap-2">
								<Typography.Text strong className="text-xs">
									样本数据预览（展示前 {previewSampleRows.length} 条）
								</Typography.Text>
								<Tag color="blue" className="m-0">
									共识别 {previewColumns.length} 个字段
								</Tag>
							</div>
							<Table
								size="small"
								bordered
								rowKey="__rowKey"
								pagination={false}
								columns={previewColumns}
								dataSource={previewSampleRows}
								scroll={{ x: "max-content" }}
							/>
						</div>
					) : null}
				</div>
			) : null}
		</div>
	);
}
