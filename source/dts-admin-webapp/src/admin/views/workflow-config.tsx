import { useMemo, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Switch, Table } from "antd";
import type { ColumnsType } from "antd/es/table";
import { ListFilter, Workflow } from "lucide-react";
import { adminApi } from "@/admin/api/adminApi";
import type { UpsertWorkflowTemplatePayload, WorkflowTemplateConfig, WorkflowStepConfig } from "@/admin/types";
import { EmptyState } from "@/components/empty-state";
import { Badge } from "@/ui/badge";
import { Button } from "antd";
import { Text } from "@/ui/typography";
import { toast } from "sonner";

type WorkflowTypeOption = { value: string; label: string; note: string };

const SINGLE_REVIEW_TYPES = [
	{ value: "INGESTION_STORAGE", label: "入湖存储审批", note: "接入任务逐表审批。" },
	{ value: "METADATA_CHANGE", label: "元数据变更审批", note: "采集、资产创建和发布等变更。" },
	{ value: "STANDARD_ATTACHMENT", label: "标准附件审批", note: "附件新增、替换和删除。" },
	{ value: "DATA_FILLING", label: "数据填报审核", note: "审核通过后写入目标表。" },
	{ value: "ASSET_LIFECYCLE", label: "资产生命周期审批", note: "归档、恢复和保留期等操作。" },
];

const WORKFLOW_TYPES: WorkflowTypeOption[] = [
	{ value: "DATASET_DATA_ACCESS", label: "数据资产访问审批", note: "适用于查询、预览与导出类数据访问申请。" },
	...SINGLE_REVIEW_TYPES,
	{ value: "REPORT_ACCESS", label: "报表访问审批", note: "用于报表与 BI 页面访问授权。" },
	{ value: "SCREEN_ACCESS", label: "大屏访问审批", note: "用于驾驶舱、大屏链接与现场展示授权。" },
	{ value: "API_ACCESS", label: "API 调用审批", note: "用于 API、服务集成与自动任务调用授权。" },
];

const OWNER_SCOPES = [
	{ value: "ANY", label: "通用" },
	{ value: "INST", label: "所级资产" },
	{ value: "DEPT", label: "部门资产" },
];

const CLASSIFICATION_LEVELS = [
	{ value: "公开", label: "公开" },
	{ value: "内部", label: "内部" },
	{ value: "秘密", label: "秘密" },
	{ value: "机密", label: "机密" },
];

const APPROVER_ROLES = [
	{ value: "ROLE_INST_LEADER", label: "所级领导（ROLE_INST_LEADER）" },
	{ value: "ROLE_DEPT_LEADER", label: "部门领导（ROLE_DEPT_LEADER）" },
];

function normalizeSteps(steps: WorkflowStepConfig[] | undefined): WorkflowStepConfig[] {
	const list = Array.isArray(steps) ? steps.filter(Boolean) : [];
	return list
		.filter((item) => Boolean(item?.approverRole?.trim()))
		.map((item, index) => ({
			stepOrder: index + 1,
			approverRole: String(item.approverRole).trim(),
			deptBinding: Boolean(item.deptBinding),
		}));
}

async function confirmDelete(name: string): Promise<boolean> {
	return await new Promise((resolve) => {
		Modal.confirm({
			title: "确认删除？",
			content: `将删除工作流配置「${name}」`,
			okText: "删除",
			okType: "danger",
			cancelText: "取消",
			onOk: () => resolve(true),
			onCancel: () => resolve(false),
		});
	});
}

export default function WorkflowConfigView() {
	const queryClient = useQueryClient();
	const [workflowType, setWorkflowType] = useState<string>(WORKFLOW_TYPES[0]?.value ?? "DATASET_DATA_ACCESS");
	const [enabledOnly, setEnabledOnly] = useState(false);
	const [modalOpen, setModalOpen] = useState(false);
	const [modalLoading, setModalLoading] = useState(false);
	const [editing, setEditing] = useState<WorkflowTemplateConfig | null>(null);
	const [form] = Form.useForm<UpsertWorkflowTemplatePayload>();
	const selectedType = Form.useWatch("workflowType", form) || workflowType;
	const singleReview = SINGLE_REVIEW_TYPES.some((type) => type.value === selectedType);
	const supportsAuto = singleReview || selectedType === "DATASET_DATA_ACCESS";

	const { data = [], isFetching, refetch } = useQuery({
		queryKey: ["admin", "workflow-templates", workflowType, enabledOnly],
		queryFn: () => adminApi.getWorkflowTemplates(workflowType, enabledOnly),
		enabled: Boolean(workflowType),
	});

	const columns: ColumnsType<WorkflowTemplateConfig> = useMemo(
		() => [
			{ title: "名称", dataIndex: "name", key: "name", width: 260, ellipsis: true },
			{
				title: "启用状态",
				dataIndex: "enabled",
				key: "enabled",
				width: 110,
				render: (value?: boolean) => (
					<Badge variant={value ? "success" : "outline"} className="rounded-full px-2.5 py-1">
						{value ? "启用中" : "已停用"}
					</Badge>
				),
			},
			{
				title: "优先级",
				dataIndex: "priority",
				key: "priority",
				width: 100,
				render: (value?: number) => value ?? 0,
			},
			{
				title: "资产范围",
				dataIndex: "ownerScope",
				key: "ownerScope",
				width: 140,
				render: (value?: string) => {
					const label = OWNER_SCOPES.find((item) => item.value === value)?.label ?? value ?? "通用";
					return <Badge variant="info" className="rounded-full px-2.5 py-1">{label}</Badge>;
				},
			},
			{
				title: "密级范围",
				key: "classification",
				width: 180,
				render: (_, record) => {
					const min = record.classificationMin?.trim();
					const max = record.classificationMax?.trim();
					if (!min && !max) {
						return <span className="text-muted-foreground">不限</span>;
					}
					if (min && max) {
						return `${min} ~ ${max}`;
					}
					return min || max || "-";
				},
			},
			{
				title: "审批链",
				key: "steps",
				render: (_, record) => {
					const steps = Array.isArray(record.steps) ? record.steps : [];
					if (!steps.length) {
						return <span className="text-muted-foreground">无审核节点</span>;
					}
					return (
						<div className="flex flex-col gap-1.5">
							{steps.map((step) => (
								<div key={`${record.id}-${step.stepOrder}`} className="text-sm">
									<span className="font-medium">{step.stepOrder}. {step.approverRole}</span>
									{step.deptBinding ? <span className="text-muted-foreground">（绑定部门）</span> : null}
								</div>
							))}
						</div>
					);
				},
			},
			{
				title: "操作",
				key: "actions",
				width: 180,
				fixed: "right",
				align: "right",
				render: (_, record) => (
					<div className="flex items-center justify-end gap-2">
						<Button
							size="small"
							type="default"
							onClick={() => {
								setEditing(record);
								form.setFieldsValue({
									workflowType: record.workflowType,
									name: record.name,
									enabled: record.enabled ?? true,
									priority: record.priority ?? 0,
									ownerScope: record.ownerScope ?? "ANY",
									classificationMin: record.classificationMin ?? undefined,
									classificationMax: record.classificationMax ?? undefined,
									steps: (record.steps ?? []).map((step) => ({
										stepOrder: step.stepOrder,
										approverRole: step.approverRole,
										deptBinding: Boolean(step.deptBinding),
									})),
								});
								setModalOpen(true);
							}}
						>
							编辑
						</Button>
						<Button
							size="small"
							danger
							type="primary"
							onClick={async () => {
								const confirmed = await confirmDelete(record.name);
								if (!confirmed) {
									return;
								}
								try {
									await adminApi.deleteWorkflowTemplate(record.id);
									toast.success("已删除");
									queryClient.invalidateQueries({ queryKey: ["admin", "workflow-templates"] });
								} catch (error: any) {
									toast.error(error?.message || "删除失败");
								}
							}}
						>
							删除
						</Button>
					</div>
				),
			},
		],
		[form, queryClient],
	);

	const openCreateModal = () => {
		setEditing(null);
		form.resetFields();
		form.setFieldsValue({
			workflowType,
			enabled: true,
			priority: 0,
			ownerScope: "ANY",
			steps:
				SINGLE_REVIEW_TYPES.some((type) => type.value === workflowType) || workflowType === "DATASET_DATA_ACCESS"
					? []
					: [{ stepOrder: 1, approverRole: "ROLE_INST_LEADER", deptBinding: false }],
		});
		setModalOpen(true);
	};

	const handleSave = async () => {
		const values = await form.validateFields();
		const payload: UpsertWorkflowTemplatePayload = {
			workflowType: String(values.workflowType || "").trim(),
			name: String(values.name || "").trim(),
			enabled: Boolean(values.enabled),
			priority: typeof values.priority === "number" ? values.priority : 0,
			ownerScope: singleReview ? "ANY" : values.ownerScope || "ANY",
			classificationMin: singleReview ? undefined : values.classificationMin || undefined,
			classificationMax: singleReview ? undefined : values.classificationMax || undefined,
			steps: normalizeSteps(values.steps || []).map((step) => (singleReview ? { ...step, deptBinding: false } : step)),
		};
		if (!payload.workflowType || !payload.name) {
			toast.error("请填写工作流类型与名称");
			return;
		}
		if (singleReview && (payload.steps?.length ?? 0) > 1) {
			toast.error("该工作流仅支持一个审核节点，请移除多余节点");
			return;
		}
		if (!supportsAuto && !payload.steps?.length) {
			toast.error("至少需要配置一个审批节点");
			return;
		}

		setModalLoading(true);
		try {
			if (editing?.id) {
				await adminApi.updateWorkflowTemplate(editing.id, payload);
				toast.success("已保存");
			} else {
				await adminApi.createWorkflowTemplate(payload);
				toast.success("已创建");
			}
			setModalOpen(false);
			queryClient.invalidateQueries({ queryKey: ["admin", "workflow-templates"] });
		} catch (error: any) {
			toast.error(error?.message || "保存失败");
		} finally {
			setModalLoading(false);
		}
	};

	return (
		<div className="space-y-4">
			<Card
				title={"工作流配置"}
				extra={
					<>
						<Button type="default" onClick={() => refetch()}>
							<ListFilter className="h-4 w-4" />
							刷新列表
						</Button>
						<Button type="primary" onClick={openCreateModal}>
							<Workflow className="h-4 w-4" />
							新增配置
						</Button>
					</>
				}
			>
				<div className="flex flex-wrap items-center gap-2 mb-4">
					<Select
						style={{ width: 240 }}
						options={WORKFLOW_TYPES.map(({ value, label }) => ({ value, label }))}
						value={workflowType}
						onChange={(value) => setWorkflowType(value)}
					/>
					<div className="flex items-center gap-2 rounded-2xl border border-border/70 bg-background/80 px-3 py-2">
						<span className="text-sm text-muted-foreground">{"仅显示启用"}</span>
						<Switch checked={enabledOnly} onChange={setEnabledOnly} />
					</div>
				</div>

				<Table
					rowKey="id"
					columns={columns}
					dataSource={data}
					loading={isFetching}
					scroll={{ x: 1100 }}
					pagination={{ pageSize: 20, showSizeChanger: true }}
					locale={{
						emptyText: (
							<EmptyState
								compact
								title={"当前筛选下没有工作流模板"}
								description={"先创建模板，或切换到其他审批入口查看既有配置。"}
							/>
						),
					}}
				/>
			</Card>

			<Card title={"匹配说明"}>
				<div className="grid gap-3 xl:grid-cols-3">
					{[
						"同一种工作流类型下，优先级高的模板会优先匹配。",
						"部门资产场景建议启用“绑定部门”，减少跨组织审批误派。",
						"报表、大屏和 API 模板可先配置，等业务入口接入后直接生效。",
					].map((item) => (
						<div key={item} className="rounded-[22px] border border-border/70 bg-muted/35 px-4 py-4 text-sm leading-6 text-muted-foreground">
							{item}
						</div>
					))}
				</div>
			</Card>

			<Modal
				open={modalOpen}
				title={editing ? "编辑审批工作流" : "新增审批工作流"}
				onCancel={() => setModalOpen(false)}
				onOk={handleSave}
				confirmLoading={modalLoading}
				width={860}
				okText={"保存"}
				cancelText={"取消"}
			>
				<Form form={form} layout="vertical">
					<div className="grid grid-cols-1 gap-4 md:grid-cols-2">
						<Form.Item name="workflowType" label={"工作流类型"} rules={[{ required: true, message: "请选择工作流类型" }]}>
							<Select options={WORKFLOW_TYPES.map(({ value, label }) => ({ value, label }))} disabled={Boolean(editing)} />
						</Form.Item>
						<Form.Item name="name" label={"名称"} rules={[{ required: true, message: "请输入名称" }]}>
							<Input placeholder={"如：部门资产-秘密及以上"} />
						</Form.Item>
						<Form.Item name="enabled" label={"启用"} valuePropName="checked">
							<Switch />
						</Form.Item>
						<Form.Item name="priority" label={"优先级"}>
							<InputNumber min={0} style={{ width: "100%" }} />
						</Form.Item>
						<Form.Item hidden={singleReview} name="ownerScope" label={"资产范围"}>
							<Select options={OWNER_SCOPES} />
						</Form.Item>
						<Form.Item hidden={singleReview} name="classificationMin" label={"密级下限（可选）"}>
							<Select allowClear options={CLASSIFICATION_LEVELS} placeholder={"不限"} />
						</Form.Item>
						<Form.Item hidden={singleReview} name="classificationMax" label={"密级上限（可选）"}>
							<Select allowClear options={CLASSIFICATION_LEVELS} placeholder={"不限"} />
						</Form.Item>
					</div>

					<Form.List name="steps">
						{(fields, { add, remove }) => (
							<div className="space-y-3">
								<div className="flex items-center justify-between">
									<Text variant="body2" className="font-semibold">
										{"审批节点（按顺序执行）"}
									</Text>
									<Button
										size="small"
										type="default"
										disabled={singleReview && fields.length >= 1}
										onClick={() =>
											add({ stepOrder: fields.length + 1, approverRole: "ROLE_DEPT_LEADER", deptBinding: true })
										}
									>
										{"新增节点"}
									</Button>
								</div>
								{fields.length === 0 ? (
									<Text variant="body3">{supportsAuto ? "未配置审核节点，提交后由系统自动通过。" : "暂无节点。"}</Text>
								) : null}
								{fields.map((field, index) => (
									<div key={field.key} className="rounded-2xl border border-border/70 p-4">
										<div className="flex items-center justify-between gap-3">
											<Text variant="body2" className="font-semibold">
												{"第"} {index + 1} {"节点"}
											</Text>
											<Button size="small" type="text" onClick={() => remove(field.name)}>
												{"删除"}
											</Button>
										</div>
										<Space direction="vertical" style={{ width: "100%" }} size="middle">
											<Form.Item
												{...field}
												name={[field.name, "approverRole"]}
												label={"审批角色"}
												rules={[{ required: true, message: "请选择审批角色" }]}
											>
												<Select options={APPROVER_ROLES} placeholder={"选择审批角色"} showSearch optionFilterProp="label" />
											</Form.Item>
											<Form.Item
												{...field}
												hidden={singleReview}
												name={[field.name, "deptBinding"]}
												valuePropName="checked"
											>
												<Checkbox>{"绑定资产部门（部门领导节点建议勾选）"}</Checkbox>
											</Form.Item>
										</Space>
									</div>
								))}
							</div>
						)}
					</Form.List>

					<div className="mt-4 rounded-2xl bg-muted/40 p-4 text-sm leading-6 text-muted-foreground">
						{singleReview
							? "可设置一个审核角色。原有业务权限、密级及双人复核要求仍然生效。"
							: "按角色和节点顺序审批，无需指定具体人员。"}
					</div>
				</Form>
			</Modal>
		</div>
	);
}
