import { Alert, Button, Collapse, Form, Input, InputNumber, Select, Space, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import { useEffect, useRef } from "react";
import { useNavigate } from "react-router";
import type { ApiConnectionTestResultDTO } from "@/api/ingestion";
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import type { AccessPlanFormValues } from "./accessPlan.types";
import { buildApiOdsTableName, normalizeIdentifier, normalizeText } from "./shared/ingestionFormHelpers";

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
	const syncMode = Form.useWatch("syncMode", form);
	const manualTargetRef = useRef(false);
	const lastAutoTargetRef = useRef("");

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
			<Typography.Title level={4} className="!mb-0">
				定义 API 资源
			</Typography.Title>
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
						onChange={onPreviewInputChange}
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
					label="请求体（JSON）"
					extra="用友 OPM 首期填写 {}，与签名时的请求体一致。"
				>
					<Input.TextArea rows={3} placeholder="{}" onChange={onPreviewInputChange} />
				</Form.Item>
			) : null}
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
				</div>
			</div>
			<Collapse
				items={[
					{
						key: "response-and-landing",
						label: "响应校验与写入方式",
						forceRender: true,
						children: (
							<div className="grid gap-x-4 md:grid-cols-2">
								<Form.Item name={["apiResponsePolicy", "successPath"]} label="成功标识路径">
									<Input placeholder="例如 success" />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "successValue"]} label="成功标识值">
									<Input placeholder="例如 true" />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "codePath"]} label="业务状态码路径">
									<Input placeholder="例如 status.code" />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "successCode"]} label="业务成功状态码">
									<Input placeholder="例如 0" />
								</Form.Item>
								<Form.Item name={["apiResponsePolicy", "totalPath"]} label="记录总数路径">
									<Input placeholder="例如 data.total" />
								</Form.Item>
								<Form.Item
									name="apiLandingWriteMode"
									label="写入方式"
									initialValue="append_dedup"
									extra="快照替换需校验业务成功和记录总数，仅适用于无分页的全量采集。"
								>
									<Select
										options={[
											{ value: "append_dedup", label: "追加去重" },
											{ value: "replace_snapshot", label: "全量快照替换", disabled: syncMode === "incremental" },
										]}
									/>
								</Form.Item>
							</div>
						),
					},
				]}
			/>
			{apiMethod === "GET" ? (
				<div>
					<Button type="primary" ghost loading={previewing} onClick={onPreview}>
						测试并预览小样本
					</Button>
				</div>
			) : (
				<Typography.Text type="secondary">保存后可手动执行任务，并在目标表中核对采集结果。</Typography.Text>
			)}
			{apiMethod === "GET" && preview ? (
				<Alert
					showIcon
					type={preview.connected ? "success" : "warning"}
					message={preview.connected ? `连接成功 · 样本 ${preview.sampleCount || 0} 条` : "连接未通过"}
					description={preview.connected ? undefined : "请检查托管连接与资源定义后重试。"}
				/>
			) : null}
		</div>
	);
}
