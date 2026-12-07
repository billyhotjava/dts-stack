import { useEffect, useMemo, useState } from "react";
import { Button, Card, Form, Input, Modal, Select, Space, Tabs, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useSearchParams } from "react-router";
import { toast } from "sonner";
import { createMaskingRule, deleteMaskingRule, listMaskingRules, updateMaskingRule } from "@/api/platformApi";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable } from "@/components/table";
import { useRouter } from "@/routes/hooks";
import { BatchMaskingJobsPanel } from "./BatchMaskingJobsPanel";
import { MASKING_FUNCTIONS, notifySecurityLinkageChanged, useSecurityDatasets } from "./securityData";
import { SECURITY_SENSITIVE_DETECTION_PATH } from "./securityRoutes";

type MaskingRule = {
	id?: string;
	dataset?: { id?: string; name?: string } | null;
	column?: string;
	function?: string;
	args?: string;
};

export default function SecurityMaskingPage() {
	const router = useRouter();
	const [searchParams, setSearchParams] = useSearchParams();
	const { datasets } = useSecurityDatasets();

	const [maskingRules, setMaskingRules] = useState<MaskingRule[]>([]);
	const [loading, setLoading] = useState(false);
	const [maskingModalOpen, setMaskingModalOpen] = useState(false);
	const [editingMasking, setEditingMasking] = useState<MaskingRule | null>(null);
	const [maskingForm] = Form.useForm<MaskingRule & { datasetId?: string }>();

	const activeTab = searchParams.get("view") === "batch" ? "batch" : "rules";
	const datasetFilter = searchParams.get("datasetId") || undefined;
	const datasetOptions = useMemo(() => datasets.map((item) => ({ label: item.name, value: item.id })), [datasets]);

	const filteredMaskingRules = useMemo(() => {
		if (!datasetFilter) return maskingRules;
		return maskingRules.filter((rule) => rule.dataset?.id === datasetFilter);
	}, [datasetFilter, maskingRules]);

	const loadMaskingRules = async () => {
		setLoading(true);
		try {
			const list = await listMaskingRules();
			setMaskingRules(Array.isArray(list) ? (list as MaskingRule[]) : []);
		} catch (error: any) {
			toast.error(error?.message || "脱敏规则加载失败");
		} finally {
			setLoading(false);
		}
	};

	useEffect(() => {
		void loadMaskingRules();
	}, []);

	const openMaskingModal = (row?: MaskingRule) => {
		setEditingMasking(row || null);
		maskingForm.setFieldsValue({
			datasetId: row?.dataset?.id || datasetFilter || undefined,
			column: row?.column || "",
			function: row?.function || "",
			args: row?.args || "",
		});
		setMaskingModalOpen(true);
	};

	const saveMasking = async () => {
		try {
			const values = await maskingForm.validateFields();
			const payload: any = {
				dataset: values.datasetId ? { id: values.datasetId } : null,
				column: values.column,
				function: values.function,
				args: values.args,
			};
			if (editingMasking?.id) {
				await updateMaskingRule(editingMasking.id, payload);
				toast.success("脱敏规则已更新");
			} else {
				await createMaskingRule(payload);
				toast.success("脱敏规则已新增");
			}
			setMaskingModalOpen(false);
			await loadMaskingRules();
			notifySecurityLinkageChanged();
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存失败");
		}
	};

	const removeMasking = async (id?: string) => {
		if (!id) return;
		try {
			await deleteMaskingRule(id);
			toast.success("已删除脱敏规则");
			await loadMaskingRules();
			notifySecurityLinkageChanged();
		} catch (error: any) {
			toast.error(error?.message || "删除失败");
		}
	};

	const maskingColumns: ColumnsType<MaskingRule> = [
		{
			title: "数据集",
			dataIndex: ["dataset", "id"],
			render: (value) => datasets.find((d) => d.id === value)?.name || value || "-",
		},
		{ title: "字段", dataIndex: "column", render: (v) => v || "-" },
		{ title: "函数", dataIndex: "function", render: (v) => <Tag>{v || "-"}</Tag> },
		{ title: "参数", dataIndex: "args", render: (v) => v || "-" },
		actionColumn<MaskingRule>(
			(record) => [
				{ key: "edit", label: "编辑", onClick: () => openMaskingModal(record) },
				{ key: "delete", label: "删除", danger: true, onClick: () => void removeMasking(record.id) },
			],
			{ maxActions: 2, fixed: false },
		),
	];

	const handleTabChange = (key: string) => {
		const params = new URLSearchParams(searchParams);
		if (key === "batch") {
			params.set("view", "batch");
		} else {
			params.delete("view");
		}
		setSearchParams(params, { replace: true });
	};

	const handleDatasetFilterChange = (value?: string) => {
		const params = new URLSearchParams(searchParams);
		if (value) {
			params.set("datasetId", value);
		} else {
			params.delete("datasetId");
		}
		setSearchParams(params, { replace: true });
	};

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据治理中心 / 脱敏管理"
				actions={
					<Space wrap>
						<Button type="primary" onClick={() => openMaskingModal()}>
							新增脱敏规则
						</Button>
						<Button onClick={() => router.push(SECURITY_SENSITIVE_DETECTION_PATH)}>敏感字段识别</Button>
						<Button onClick={() => router.push("/governance/permission-audit")}>查看审计</Button>
					</Space>
				}
			/>
			<Card>
				<Tabs
					activeKey={activeTab}
					onChange={handleTabChange}
					items={[
						{
							key: "rules",
							label: "脱敏规则",
							children: (
								<>
									<Space className="mb-3" wrap>
										<Select
											allowClear
											showSearch
											optionFilterProp="label"
											placeholder="按数据集筛选脱敏规则"
											style={{ minWidth: 240 }}
											options={datasetOptions}
											value={datasetFilter}
											onChange={handleDatasetFilterChange}
										/>
										<Button type="primary" onClick={() => openMaskingModal()}>
											新增规则
										</Button>
									</Space>
									<CompactTable
										rowKey={(record) => record.id || record.column || "mask"}
										columns={maskingColumns}
										dataSource={filteredMaskingRules}
										loading={loading}
									/>
								</>
							),
						},
						{
							key: "batch",
							label: "批量脱敏任务",
							children: <BatchMaskingJobsPanel datasets={datasets} />,
						},
					]}
				/>
			</Card>

			<Modal
				open={maskingModalOpen}
				title={editingMasking ? "编辑脱敏规则" : "新增脱敏规则"}
				onCancel={() => setMaskingModalOpen(false)}
				onOk={() => void saveMasking()}
				okText="保存"
				destroyOnClose
			>
				<Form form={maskingForm} layout="vertical">
					<Form.Item label="数据集" name="datasetId">
						<Select options={datasetOptions} allowClear />
					</Form.Item>
					<Form.Item label="字段" name="column" rules={[{ required: true, message: "请输入字段名" }]}>
						<Input placeholder="例如 mobile_no" />
					</Form.Item>
					<Form.Item label="脱敏函数" name="function" rules={[{ required: true, message: "请选择函数" }]}>
						<Select options={MASKING_FUNCTIONS} />
					</Form.Item>
					<Form.Item label="参数" name="args">
						<Input placeholder="可选" />
					</Form.Item>
				</Form>
			</Modal>
		</div>
	);
}
