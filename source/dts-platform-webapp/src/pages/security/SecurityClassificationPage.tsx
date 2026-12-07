import { useEffect, useMemo, useState } from "react";
import Papa from "papaparse";
import { toast } from "sonner";
import { Alert, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Tabs, Tag, Typography } from "antd";
import type { ColumnsType } from "antd/es/table";
import { useSearchParams } from "react-router";
import {
	exportClassificationMapping,
	getClassificationMapping,
	getClassificationMaskingLinkage,
	getDatasetSecurityMapping,
	importClassificationMapping,
	replaceClassificationMapping,
	upsertDatasetSecurityMapping,
	validateClassificationMapping,
} from "@/api/platformApi";
import { PageHeader } from "@/components/page-header";
import { actionColumn, CompactTable } from "@/components/table";
import { useRouter } from "@/routes/hooks";
import { notifySecurityLinkageChanged, useSecurityDatasets } from "./securityData";
import { SECURITY_MASKING_PATH } from "./securityRoutes";

const { Text } = Typography;

type ClassificationRow = { id?: string; source?: string; sourceLevel?: string; platformLevel?: string };

type MappingValidationIssue = {
	row?: number;
	code?: string;
	message?: string;
	suggestion?: string;
	datasetName?: string;
	classification?: string;
};

type MappingValidationResult = {
	valid?: boolean;
	normalizedCount?: number;
	conflicts?: MappingValidationIssue[];
	warnings?: MappingValidationIssue[];
};

type DatasetLinkage = {
	datasetId?: string;
	datasetName?: string;
	classification?: string;
	requiresMasking?: boolean;
	maskingRuleCount?: number;
	conflict?: boolean;
	effectiveRules?: Array<{ id?: string; column?: string; function?: string; args?: string }>;
	suggestions?: string[];
};

export default function SecurityClassificationPage() {
	const router = useRouter();
	const [searchParams, setSearchParams] = useSearchParams();
	const { datasets } = useSecurityDatasets();

	const [classificationRows, setClassificationRows] = useState<ClassificationRow[]>([]);
	const [classificationDirty, setClassificationDirty] = useState(false);
	const [loading, setLoading] = useState(false);
	const [mappingModalOpen, setMappingModalOpen] = useState(false);
	const [mappingBatchModalOpen, setMappingBatchModalOpen] = useState(false);
	const [mappingBatchRaw, setMappingBatchRaw] = useState("");
	const [mappingBatchSubmitting, setMappingBatchSubmitting] = useState(false);
	const [editingMapping, setEditingMapping] = useState<ClassificationRow | null>(null);
	const [mappingForm] = Form.useForm<ClassificationRow>();
	const [selectedDataset, setSelectedDataset] = useState<string | undefined>(
		() => searchParams.get("datasetId") || undefined,
	);
	const [, setSecurityMapping] = useState<any>(null);
	const [securityForm] = Form.useForm();
	const [mappingValidation, setMappingValidation] = useState<MappingValidationResult | null>(null);
	const [validatingMapping, setValidatingMapping] = useState(false);
	const [datasetLinkage, setDatasetLinkage] = useState<DatasetLinkage | null>(null);

	const activeTab = searchParams.get("tab") === "datasetSecurity" ? "datasetSecurity" : "classification";
	const datasetOptions = useMemo(() => datasets.map((item) => ({ label: item.name, value: item.id })), [datasets]);

	const updateSearchParamState = (patch: { tab?: string; datasetId?: string }) => {
		const params = new URLSearchParams(searchParams);
		if (patch.tab === "datasetSecurity") {
			params.set("tab", "datasetSecurity");
		} else if (patch.tab === "classification") {
			params.delete("tab");
		}
		if ("datasetId" in patch) {
			if (patch.datasetId) {
				params.set("datasetId", patch.datasetId);
			} else {
				params.delete("datasetId");
			}
		}
		setSearchParams(params, { replace: true });
	};

	const loadMappings = async () => {
		try {
			const list = await getClassificationMapping();
			setClassificationRows(Array.isArray(list) ? (list as ClassificationRow[]) : []);
			setClassificationDirty(false);
			setMappingValidation(null);
		} catch (error: any) {
			toast.error(error?.message || "分类映射加载失败");
		}
	};

	const loadSecurityMapping = async (datasetId?: string) => {
		if (!datasetId) {
			setSecurityMapping(null);
			securityForm.resetFields();
			return;
		}
		try {
			const resp: any = await getDatasetSecurityMapping(datasetId);
			setSecurityMapping(resp || null);
			securityForm.setFieldsValue({
				dataLevelField: resp?.dataLevelField || "",
				deptField: resp?.deptField || "",
			});
		} catch {
			setSecurityMapping(null);
			securityForm.resetFields();
		}
	};

	const loadDatasetLinkage = async (datasetId?: string) => {
		if (!datasetId) {
			setDatasetLinkage(null);
			return;
		}
		try {
			const resp = (await getClassificationMaskingLinkage(datasetId)) as DatasetLinkage;
			setDatasetLinkage(resp || null);
		} catch {
			setDatasetLinkage(null);
		}
	};

	const runMappingValidation = async (silent = false) => {
		setValidatingMapping(true);
		try {
			const result = (await validateClassificationMapping(classificationRows)) as MappingValidationResult;
			setMappingValidation(result || null);
			if (!silent) {
				const conflicts = Array.isArray(result?.conflicts) ? result.conflicts.length : 0;
				const warnings = Array.isArray(result?.warnings) ? result.warnings.length : 0;
				if (conflicts > 0) {
					toast.error(`映射校验发现 ${conflicts} 个冲突`);
				} else if (warnings > 0) {
					toast.warning(`映射校验通过，存在 ${warnings} 条提示`);
				} else {
					toast.success("映射校验通过");
				}
			}
			return result;
		} catch (error: any) {
			if (!silent) {
				toast.error(error?.message || "映射校验失败");
			}
			return null;
		} finally {
			setValidatingMapping(false);
		}
	};

	useEffect(() => {
		setLoading(true);
		void loadMappings().finally(() => setLoading(false));
	}, []);

	useEffect(() => {
		void loadSecurityMapping(selectedDataset);
		void loadDatasetLinkage(selectedDataset);
	}, [selectedDataset]);

	useEffect(() => {
		const datasetId = searchParams.get("datasetId") || undefined;
		setSelectedDataset((prev) => (prev === datasetId ? prev : datasetId));
	}, [searchParams]);

	const openMappingModal = (row?: ClassificationRow) => {
		setEditingMapping(row || null);
		mappingForm.setFieldsValue({
			source: row?.source || "",
			sourceLevel: row?.sourceLevel || "",
			platformLevel: row?.platformLevel || "",
		});
		setMappingModalOpen(true);
	};

	const saveMappingRow = async () => {
		try {
			const values = await mappingForm.validateFields();
			if (editingMapping) {
				setClassificationRows((prev) => prev.map((row) => (row === editingMapping ? { ...row, ...values } : row)));
			} else {
				setClassificationRows((prev) => [...prev, { ...values }]);
			}
			setClassificationDirty(true);
			setMappingValidation(null);
			setMappingModalOpen(false);
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存失败");
		}
	};

	const deleteMappingRow = (row: ClassificationRow) => {
		setClassificationRows((prev) => prev.filter((item) => item !== row));
		setClassificationDirty(true);
		setMappingValidation(null);
	};

	const normalizeImportedMappingRows = (rows: Array<Record<string, any>>) =>
		rows
			.map((row) => ({
				source: String(row.source || row["来源系统"] || "").trim(),
				sourceLevel: String(row.sourceLevel || row.source_level || row["来源级别"] || "").trim(),
				platformLevel: String(row.platformLevel || row.platform_level || row["平台级别"] || "").trim(),
			}))
			.filter((row) => row.source && row.sourceLevel && row.platformLevel);

	const downloadClassificationMappingCsv = (rows: ClassificationRow[]) => {
		const csv = Papa.unparse(
			rows.map((row) => ({
				source: row.source || "",
				sourceLevel: row.sourceLevel || "",
				platformLevel: row.platformLevel || "",
			})),
		);
		const blob = new Blob(["\ufeff", csv], { type: "text/csv;charset=utf-8" });
		const url = URL.createObjectURL(blob);
		const link = document.createElement("a");
		link.href = url;
		link.download = "classification-mapping.csv";
		document.body.appendChild(link);
		link.click();
		document.body.removeChild(link);
		URL.revokeObjectURL(url);
	};

	const handleExportMappingBatch = async () => {
		try {
			const result: any = await exportClassificationMapping();
			const rows = Array.isArray(result)
				? result
				: Array.isArray(result?.content)
					? result.content
					: classificationRows;
			downloadClassificationMappingCsv(rows as ClassificationRow[]);
			toast.success("分类映射已导出");
		} catch (error: any) {
			toast.error(error?.message || "导出失败");
		}
	};

	const handleImportMappingBatch = async () => {
		if (!mappingBatchRaw.trim()) {
			toast.warning("请粘贴 CSV 内容");
			return;
		}
		setMappingBatchSubmitting(true);
		try {
			const parsed = Papa.parse<Record<string, string>>(mappingBatchRaw, {
				header: true,
				skipEmptyLines: true,
			});
			if (parsed.errors.length > 0) {
				toast.error(parsed.errors[0]?.message || "CSV 解析失败");
				return;
			}
			const rows = normalizeImportedMappingRows(parsed.data);
			if (rows.length === 0) {
				toast.error("未解析到有效映射，请检查表头 source/sourceLevel/platformLevel");
				return;
			}
			await importClassificationMapping(rows);
			toast.success(`已导入 ${rows.length} 条分类映射`);
			setMappingBatchModalOpen(false);
			setMappingBatchRaw("");
			await loadMappings();
			notifySecurityLinkageChanged();
			await loadDatasetLinkage(selectedDataset);
		} catch (error: any) {
			toast.error(error?.message || "批量导入失败");
		} finally {
			setMappingBatchSubmitting(false);
		}
	};

	const saveMappingAll = async () => {
		try {
			const validation = await runMappingValidation(true);
			const conflicts = Array.isArray(validation?.conflicts) ? validation?.conflicts : [];
			if (conflicts.length > 0) {
				toast.error("分类映射存在冲突，请先修复后再保存");
				return;
			}
			await replaceClassificationMapping(classificationRows);
			toast.success("分类映射已保存");
			setClassificationDirty(false);
			await loadMappings();
			notifySecurityLinkageChanged();
			await loadDatasetLinkage(selectedDataset);
		} catch (error: any) {
			toast.error(error?.message || "保存失败");
		}
	};

	const saveSecurityMapping = async () => {
		if (!selectedDataset) {
			toast.warning("请先选择数据集");
			return;
		}
		try {
			const values = await securityForm.validateFields();
			await upsertDatasetSecurityMapping(selectedDataset, values);
			toast.success("安全字段已保存");
			await loadSecurityMapping(selectedDataset);
			notifySecurityLinkageChanged();
			await loadDatasetLinkage(selectedDataset);
		} catch (error: any) {
			if (error?.errorFields) return;
			toast.error(error?.message || "保存失败");
		}
	};

	const classificationColumns: ColumnsType<ClassificationRow> = [
		{ title: "来源系统", dataIndex: "source", render: (v) => v || "-" },
		{ title: "来源级别", dataIndex: "sourceLevel", render: (v) => v || "-" },
		{ title: "平台级别", dataIndex: "platformLevel", render: (v) => <Tag>{v || "-"}</Tag> },
		actionColumn<ClassificationRow>(
			(record) => [
				{ key: "edit", label: "编辑", onClick: () => openMappingModal(record) },
				{ key: "delete", label: "删除", danger: true, onClick: () => deleteMappingRow(record) },
			],
			{ maxActions: 2, fixed: false },
		),
	];

	return (
		<div className="space-y-6">
			<PageHeader
				title="数据治理中心 / 分类分级"
				actions={
					<Space wrap>
						<Button type="primary" onClick={() => openMappingModal()}>
							新建分级
						</Button>
						<Button onClick={() => updateSearchParamState({ tab: "datasetSecurity", datasetId: selectedDataset })}>
							绑定资产
						</Button>
						<Button disabled title="当前安全策略接口未开放例外申请，请通过权限审批提交临时访问申请">
							申请例外
						</Button>
						<Button onClick={() => router.push("/governance/permission-audit")}>查看审计</Button>
					</Space>
				}
			/>
			<Card>
				<Tabs
					activeKey={activeTab}
					onChange={(key) => updateSearchParamState({ tab: key })}
					items={[
						{
							key: "classification",
							label: "分类映射",
							children: (
								<>
									<Space className="mb-3" wrap>
										<Button type="primary" onClick={() => openMappingModal()}>
											新增映射
										</Button>
										<Button loading={validatingMapping} onClick={() => void runMappingValidation()}>
											冲突预检
										</Button>
										<Button onClick={() => setMappingBatchModalOpen(true)}>批量导入</Button>
										<Button onClick={() => void handleExportMappingBatch()}>导出映射</Button>
										<Button type="default" disabled={!classificationDirty} onClick={() => void saveMappingAll()}>
											保存映射
										</Button>
									</Space>
									{mappingValidation ? (
										<Space direction="vertical" className="mb-3 w-full">
											<Alert
												type={
													Array.isArray(mappingValidation.conflicts) && mappingValidation.conflicts.length > 0
														? "error"
														: "success"
												}
												showIcon
												message={
													Array.isArray(mappingValidation.conflicts) && mappingValidation.conflicts.length > 0
														? `发现 ${mappingValidation.conflicts.length} 个冲突`
														: "映射校验通过"
												}
												description={`标准化后映射条数：${Number(mappingValidation.normalizedCount || 0)}`}
											/>
											{Array.isArray(mappingValidation.conflicts) && mappingValidation.conflicts.length > 0 ? (
												<div className="rounded border border-red-200 bg-red-50 p-3 text-xs text-red-700">
													{mappingValidation.conflicts.slice(0, 6).map((item, idx) => (
														<div key={`conflict-${idx}`}>
															{item.message || "映射冲突"}
															{item.suggestion ? `；建议：${item.suggestion}` : ""}
														</div>
													))}
												</div>
											) : null}
											{Array.isArray(mappingValidation.warnings) && mappingValidation.warnings.length > 0 ? (
												<div className="rounded border border-amber-200 bg-amber-50 p-3 text-xs text-amber-700">
													{mappingValidation.warnings.slice(0, 6).map((item, idx) => (
														<div key={`warning-${idx}`}>
															{item.message || "校验提示"}
															{item.suggestion ? `；建议：${item.suggestion}` : ""}
														</div>
													))}
												</div>
											) : null}
										</Space>
									) : null}
									<CompactTable
										rowKey={(record, idx) => record.id || `new-${idx}`}
										columns={classificationColumns}
										dataSource={classificationRows}
										loading={loading}
									/>
								</>
							),
						},
						{
							key: "datasetSecurity",
							label: "数据集安全字段",
							children: (
								<>
									<Space className="mb-3" align="center" wrap>
										<Text>选择数据集：</Text>
										<Select
											options={datasetOptions}
											value={selectedDataset}
											onChange={(datasetId) => {
												setSelectedDataset(datasetId);
												updateSearchParamState({ tab: "datasetSecurity", datasetId });
											}}
											style={{ minWidth: 240 }}
											allowClear
										/>
										<Button type="primary" onClick={() => void saveSecurityMapping()} disabled={!selectedDataset}>
											保存
										</Button>
									</Space>
									<Form form={securityForm} layout="vertical">
										<Form.Item label="密级字段" name="dataLevelField">
											<Input placeholder="例如 data_level" />
										</Form.Item>
										<Form.Item label="部门字段" name="deptField">
											<Input placeholder="例如 owner_dept" />
										</Form.Item>
									</Form>
									{selectedDataset && datasetLinkage ? (
										<Space direction="vertical" className="w-full">
											<Descriptions bordered size="small" column={1} title="密级与脱敏联动">
												<Descriptions.Item label="当前密级">{datasetLinkage.classification || "-"}</Descriptions.Item>
												<Descriptions.Item label="生效脱敏策略">
													{Number(datasetLinkage.maskingRuleCount || 0)} 条
												</Descriptions.Item>
												<Descriptions.Item label="规则明细">
													{Array.isArray(datasetLinkage.effectiveRules) && datasetLinkage.effectiveRules.length > 0
														? datasetLinkage.effectiveRules
																.slice(0, 5)
																.map((rule) => `${rule.column || "-"} -> ${rule.function || "-"}`)
																.join("；")
														: "未配置"}
												</Descriptions.Item>
											</Descriptions>
											{datasetLinkage.conflict ? (
												<Alert
													type="warning"
													showIcon
													message="当前密级与脱敏策略不一致"
													description={(datasetLinkage.suggestions || []).join("；") || "请补齐脱敏规则后重试。"}
													action={
														<Button
															size="small"
															onClick={() =>
																router.push(`${SECURITY_MASKING_PATH}?datasetId=${encodeURIComponent(selectedDataset)}`)
															}
														>
															前往脱敏管理
														</Button>
													}
												/>
											) : null}
										</Space>
									) : null}
								</>
							),
						},
					]}
				/>
			</Card>

			<Modal
				open={mappingModalOpen}
				title={editingMapping ? "编辑映射" : "新增映射"}
				onCancel={() => setMappingModalOpen(false)}
				onOk={() => void saveMappingRow()}
				okText="保存"
				destroyOnClose
			>
				<Form form={mappingForm} layout="vertical">
					<Form.Item label="来源系统" name="source" rules={[{ required: true, message: "请输入来源系统" }]}>
						<Input placeholder="例如 OM" />
					</Form.Item>
					<Form.Item label="来源级别" name="sourceLevel" rules={[{ required: true, message: "请输入来源级别" }]}>
						<Input placeholder="例如 P0" />
					</Form.Item>
					<Form.Item label="平台级别" name="platformLevel" rules={[{ required: true, message: "请输入平台级别" }]}>
						<Input placeholder="例如 PUBLIC" />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				open={mappingBatchModalOpen}
				title="批量导入映射"
				onCancel={() => setMappingBatchModalOpen(false)}
				onOk={() => void handleImportMappingBatch()}
				okText="导入"
				okButtonProps={{ loading: mappingBatchSubmitting }}
				destroyOnClose
			>
				<Space direction="vertical" className="w-full">
					<Input.TextArea
						rows={8}
						value={mappingBatchRaw}
						onChange={(event) => setMappingBatchRaw(event.target.value)}
						placeholder={"source,sourceLevel,platformLevel\nOM,P0,SECRET"}
					/>
				</Space>
			</Modal>
		</div>
	);
}
