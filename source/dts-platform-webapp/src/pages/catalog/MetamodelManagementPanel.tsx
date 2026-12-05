import {
	Alert,
	App,
	Badge,
	Button,
	Card,
	Form,
	Input,
	InputNumber,
	Modal,
	Select,
	Space,
	Spin,
	Switch,
	Tabs,
	Tag,
	Typography,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { type ReactNode, useCallback, useEffect, useMemo, useState } from "react";
import {
	type AssetCustomAttributesView,
	type AssetCustomRelationView,
	createAssetCustomRelation,
	createMetamodelAttribute,
	createMetamodelRelation,
	createMetamodelType,
	deleteAssetCustomRelation,
	deleteMetamodelAttribute,
	deleteMetamodelRelation,
	deleteMetamodelType,
	getAssetCustomAttributes,
	listAssetCustomRelations,
	listMetamodelAttributes,
	listMetamodelRelations,
	listMetamodelTypes,
	type MetamodelAttribute,
	type MetamodelRelation,
	type MetamodelType,
	saveAssetCustomAttributes,
	updateMetamodelAttribute,
	updateMetamodelRelation,
	updateMetamodelType,
} from "@/api/metamodelApi";
import { EmptyState } from "@/components/empty-state";
import { CompactTable } from "@/components/table";
import { actionColumn } from "@/components/table/RowActions";

const { Text } = Typography;

const CATEGORY_OPTIONS = [
	{ label: "全部分类", value: "ALL" },
	{ label: "技术元数据 (TECHNICAL)", value: "TECHNICAL" },
	{ label: "业务元数据 (BUSINESS)", value: "BUSINESS" },
	{ label: "操作元数据 (OPERATIONAL)", value: "OPERATIONAL" },
];

const CATEGORY_FORM_OPTIONS = CATEGORY_OPTIONS.filter((opt) => opt.value !== "ALL");

const CATEGORY_TAG_MAP: Record<string, { label: string; color: string }> = {
	TECHNICAL: { label: "技术元数据", color: "blue" },
	BUSINESS: { label: "业务元数据", color: "purple" },
	OPERATIONAL: { label: "操作元数据", color: "cyan" },
};

const VALUE_TYPE_OPTIONS = [
	{ label: "文本 (STRING)", value: "STRING" },
	{ label: "数值 (NUMBER)", value: "NUMBER" },
	{ label: "布尔 (BOOLEAN)", value: "BOOLEAN" },
	{ label: "日期 (DATE)", value: "DATE" },
	{ label: "枚举 (ENUM)", value: "ENUM" },
	{ label: "引用 (REF)", value: "REF" },
];

const VALUE_TYPE_COLOR_MAP: Record<string, string> = {
	STRING: "default",
	NUMBER: "geekblue",
	BOOLEAN: "cyan",
	DATE: "orange",
	ENUM: "purple",
	REF: "green",
};

const CARDINALITY_OPTIONS = [
	{ label: "一对一 (ONE_TO_ONE)", value: "ONE_TO_ONE" },
	{ label: "一对多 (ONE_TO_MANY)", value: "ONE_TO_MANY" },
	{ label: "多对一 (MANY_TO_ONE)", value: "MANY_TO_ONE" },
	{ label: "多对多 (MANY_TO_MANY)", value: "MANY_TO_MANY" },
];

function parseEnumOptions(raw?: string | null): string[] {
	if (!raw) return [];
	try {
		const parsed = JSON.parse(raw);
		if (!Array.isArray(parsed)) return [];
		return parsed.map((item) => String(item ?? "").trim()).filter(Boolean);
	} catch {
		return [];
	}
}

function extractErrorMessage(err: unknown, fallback: string): string {
	const candidate = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
	return candidate?.response?.data?.message || candidate?.message || fallback;
}

export interface MetamodelManagementPanelProps {
	canManage: boolean;
}

export function MetamodelManagementPanel({ canManage }: MetamodelManagementPanelProps) {
	const { message: toast } = App.useApp();
	const [subTab, setSubTab] = useState<string>("types");

	const [types, setTypes] = useState<MetamodelType[]>([]);
	const [typesLoading, setTypesLoading] = useState(false);
	const [categoryFilter, setCategoryFilter] = useState<string>("ALL");
	const [typeKeyword, setTypeKeyword] = useState<string>("");

	const [attributes, setAttributes] = useState<MetamodelAttribute[]>([]);
	const [attrsLoading, setAttrsLoading] = useState(false);
	const [attrTypeFilter, setAttrTypeFilter] = useState<string>("ALL");

	const [relations, setRelations] = useState<MetamodelRelation[]>([]);
	const [relsLoading, setRelsLoading] = useState(false);
	const [relTypeFilter, setRelTypeFilter] = useState<string>("ALL");

	// Type modal state
	const [typeModalOpen, setTypeModalOpen] = useState(false);
	const [editingType, setEditingType] = useState<MetamodelType | null>(null);
	const [typeSaving, setTypeSaving] = useState(false);
	const [typeForm] = Form.useForm();

	// Attribute modal state
	const [attrModalOpen, setAttrModalOpen] = useState(false);
	const [editingAttr, setEditingAttr] = useState<MetamodelAttribute | null>(null);
	const [attrSaving, setAttrSaving] = useState(false);
	const [attrForm] = Form.useForm();
	const [enumDraftItems, setEnumDraftItems] = useState<string[]>([]);
	const [enumOptionInput, setEnumOptionInput] = useState<string>("");
	const watchedValueType = Form.useWatch("valueType", attrForm);

	// Relation modal state
	const [relModalOpen, setRelModalOpen] = useState(false);
	const [editingRel, setEditingRel] = useState<MetamodelRelation | null>(null);
	const [relSaving, setRelSaving] = useState(false);
	const [relForm] = Form.useForm();

	const loadTypes = useCallback(async () => {
		setTypesLoading(true);
		try {
			const data = await listMetamodelTypes(categoryFilter === "ALL" ? undefined : { category: categoryFilter });
			setTypes(Array.isArray(data) ? data : []);
		} catch (err) {
			toast.error(extractErrorMessage(err, "加载元模型类型失败"));
		} finally {
			setTypesLoading(false);
		}
	}, [categoryFilter, toast]);

	const loadAttributes = useCallback(async () => {
		setAttrsLoading(true);
		try {
			const data = await listMetamodelAttributes(attrTypeFilter === "ALL" ? undefined : { typeCode: attrTypeFilter });
			setAttributes(Array.isArray(data) ? data : []);
		} catch (err) {
			toast.error(extractErrorMessage(err, "加载属性定义失败"));
		} finally {
			setAttrsLoading(false);
		}
	}, [attrTypeFilter, toast]);

	const loadRelations = useCallback(async () => {
		setRelsLoading(true);
		try {
			const data = await listMetamodelRelations(relTypeFilter === "ALL" ? undefined : { typeCode: relTypeFilter });
			setRelations(Array.isArray(data) ? data : []);
		} catch (err) {
			toast.error(extractErrorMessage(err, "加载关系定义失败"));
		} finally {
			setRelsLoading(false);
		}
	}, [relTypeFilter, toast]);

	useEffect(() => {
		void loadTypes();
	}, [loadTypes]);

	useEffect(() => {
		if (subTab === "attributes") {
			void loadAttributes();
		} else if (subTab === "relations") {
			void loadRelations();
		}
	}, [subTab, loadAttributes, loadRelations]);

	const typeOptions = useMemo(
		() =>
			types.map((item) => ({
				label: `${item.name} (${item.code})`,
				value: item.code,
			})),
		[types],
	);

	const filteredTypes = useMemo(() => {
		const q = typeKeyword.trim().toLowerCase();
		if (!q) return types;
		return types.filter(
			(item) =>
				item.code.toLowerCase().includes(q) ||
				item.name.toLowerCase().includes(q) ||
				String(item.description || "")
					.toLowerCase()
					.includes(q),
		);
	}, [typeKeyword, types]);

	// Type modal handlers
	const openCreateTypeModal = () => {
		setEditingType(null);
		typeForm.resetFields();
		typeForm.setFieldsValue({ category: "BUSINESS", enabled: true });
		setTypeModalOpen(true);
	};

	const openEditTypeModal = (record: MetamodelType) => {
		setEditingType(record);
		typeForm.setFieldsValue({
			code: record.code,
			name: record.name,
			category: record.category,
			parentTypeCode: record.parentTypeCode || undefined,
			description: record.description || "",
			enabled: record.enabled,
		});
		setTypeModalOpen(true);
	};

	const handleSaveType = async () => {
		try {
			const values = await typeForm.validateFields();
			setTypeSaving(true);
			const payload = {
				code: values.code ? String(values.code).trim().toUpperCase() : undefined,
				name: String(values.name).trim(),
				category: values.category,
				parentTypeCode: values.parentTypeCode || "",
				description: values.description || "",
				enabled: values.enabled !== false,
			};
			if (editingType) {
				await updateMetamodelType(editingType.id, payload);
				toast.success("元模型类型已更新");
			} else {
				await createMetamodelType(payload);
				toast.success("元模型类型已创建");
			}
			setTypeModalOpen(false);
			await loadTypes();
		} catch (err: unknown) {
			if ((err as { errorFields?: unknown })?.errorFields) return;
			toast.error(extractErrorMessage(err, "保存元模型类型失败"));
		} finally {
			setTypeSaving(false);
		}
	};

	const handleDeleteType = async (record: MetamodelType) => {
		try {
			await deleteMetamodelType(record.id);
			toast.success(`已删除元模型类型 ${record.code}`);
			await loadTypes();
		} catch (err) {
			toast.error(extractErrorMessage(err, "删除元模型类型失败"));
		}
	};

	// Attribute modal handlers
	const openCreateAttrModal = () => {
		setEditingAttr(null);
		attrForm.resetFields();
		attrForm.setFieldsValue({
			typeCode: attrTypeFilter !== "ALL" ? attrTypeFilter : types[0]?.code || "TABLE",
			valueType: "STRING",
			required: false,
			sortOrder: 0,
			enabled: true,
		});
		setEnumDraftItems([]);
		setEnumOptionInput("");
		setAttrModalOpen(true);
	};

	const openEditAttrModal = (record: MetamodelAttribute) => {
		setEditingAttr(record);
		attrForm.setFieldsValue({
			typeCode: record.typeCode,
			attrKey: record.attrKey,
			attrName: record.attrName,
			valueType: record.valueType,
			required: record.required,
			defaultValue: record.defaultValue || "",
			description: record.description || "",
			sortOrder: record.sortOrder ?? 0,
			enabled: record.enabled,
		});
		setEnumDraftItems(parseEnumOptions(record.enumOptionsJson));
		setEnumOptionInput("");
		setAttrModalOpen(true);
	};

	const addEnumOptionsFromInput = () => {
		const raw = enumOptionInput.trim();
		if (!raw) return;
		const parts = raw
			.split(/[,，\n]+/)
			.map((s) => s.trim())
			.filter(Boolean);
		if (!parts.length) return;
		setEnumDraftItems((prev) => {
			const next = prev.slice();
			for (const item of parts) {
				if (next.indexOf(item) === -1) {
					next.push(item);
				}
			}
			return next;
		});
		setEnumOptionInput("");
	};

	const removeEnumOption = (target: string) => {
		setEnumDraftItems((prev) => prev.filter((item) => item !== target));
	};

	const handleSaveAttribute = async () => {
		try {
			const values = await attrForm.validateFields();
			if (values.valueType === "ENUM" && enumDraftItems.length === 0) {
				toast.warning("ENUM 类型属性至少需要配置一个枚举选项");
				return;
			}
			setAttrSaving(true);
			const payload = {
				typeCode: values.typeCode,
				attrKey: String(values.attrKey).trim(),
				attrName: String(values.attrName).trim(),
				valueType: values.valueType,
				required: Boolean(values.required),
				enumOptionsJson: values.valueType === "ENUM" ? JSON.stringify(enumDraftItems) : null,
				defaultValue: values.defaultValue ? String(values.defaultValue).trim() : "",
				description: values.description || "",
				sortOrder: typeof values.sortOrder === "number" ? values.sortOrder : 0,
				enabled: values.enabled !== false,
			};
			if (editingAttr) {
				await updateMetamodelAttribute(editingAttr.id, payload);
				toast.success("属性定义已更新");
			} else {
				await createMetamodelAttribute(payload);
				toast.success("属性定义已创建");
			}
			setAttrModalOpen(false);
			await loadAttributes();
		} catch (err: unknown) {
			if ((err as { errorFields?: unknown })?.errorFields) return;
			toast.error(extractErrorMessage(err, "保存属性定义失败"));
		} finally {
			setAttrSaving(false);
		}
	};

	const handleDeleteAttribute = async (record: MetamodelAttribute) => {
		try {
			await deleteMetamodelAttribute(record.id);
			toast.success(`已删除属性 ${record.attrKey}`);
			await loadAttributes();
		} catch (err) {
			toast.error(extractErrorMessage(err, "删除属性定义失败"));
		}
	};

	// Relation modal handlers
	const openCreateRelModal = () => {
		setEditingRel(null);
		relForm.resetFields();
		relForm.setFieldsValue({
			sourceTypeCode: types[0]?.code || "TABLE",
			targetTypeCode: types.find((t) => t.code === "REPORT")?.code || types[0]?.code || "TABLE",
			cardinality: "MANY_TO_MANY",
			directional: true,
			enabled: true,
		});
		setRelModalOpen(true);
	};

	const openEditRelModal = (record: MetamodelRelation) => {
		setEditingRel(record);
		relForm.setFieldsValue({
			code: record.code,
			name: record.name,
			sourceTypeCode: record.sourceTypeCode,
			targetTypeCode: record.targetTypeCode,
			cardinality: record.cardinality,
			directional: record.directional,
			description: record.description || "",
			enabled: record.enabled,
		});
		setRelModalOpen(true);
	};

	const handleSaveRelation = async () => {
		try {
			const values = await relForm.validateFields();
			setRelSaving(true);
			const payload = {
				code: values.code ? String(values.code).trim().toUpperCase() : undefined,
				name: String(values.name).trim(),
				sourceTypeCode: values.sourceTypeCode,
				targetTypeCode: values.targetTypeCode,
				cardinality: values.cardinality || "MANY_TO_MANY",
				directional: values.directional !== false,
				description: values.description || "",
				enabled: values.enabled !== false,
			};
			if (editingRel) {
				await updateMetamodelRelation(editingRel.id, payload);
				toast.success("关系定义已更新");
			} else {
				await createMetamodelRelation(payload);
				toast.success("关系定义已创建");
			}
			setRelModalOpen(false);
			await loadRelations();
		} catch (err: unknown) {
			if ((err as { errorFields?: unknown })?.errorFields) return;
			toast.error(extractErrorMessage(err, "保存关系定义失败"));
		} finally {
			setRelSaving(false);
		}
	};

	const handleDeleteRelation = async (record: MetamodelRelation) => {
		try {
			await deleteMetamodelRelation(record.id);
			toast.success(`已删除关系 ${record.code}`);
			await loadRelations();
		} catch (err) {
			toast.error(extractErrorMessage(err, "删除关系定义失败"));
		}
	};

	const typeColumns: ColumnsType<MetamodelType> = useMemo(() => {
		const cols: ColumnsType<MetamodelType> = [
			{
				title: "类型编码",
				dataIndex: "code",
				width: 170,
				render: (code: string, row: MetamodelType) => (
					<Space size={6}>
						<Text code>{code}</Text>
						{row.builtin ? <Badge status="processing" text="内置" /> : <Tag>自定义</Tag>}
					</Space>
				),
			},
			{ title: "类型名称", dataIndex: "name", width: 150 },
			{
				title: "分类",
				dataIndex: "category",
				width: 120,
				render: (cat: string) => {
					const meta = CATEGORY_TAG_MAP[cat] || { label: cat, color: "default" };
					return <Tag color={meta.color}>{meta.label}</Tag>;
				},
			},
			{
				title: "父类型",
				dataIndex: "parentTypeCode",
				width: 130,
				render: (val?: string | null) => (val ? <Tag>{val}</Tag> : <Text type="secondary">-</Text>),
			},
			{
				title: "状态",
				dataIndex: "enabled",
				width: 90,
				render: (enabled: boolean) => <Tag color={enabled ? "green" : "default"}>{enabled ? "启用" : "停用"}</Tag>,
			},
			{
				title: "说明",
				dataIndex: "description",
				width: 260,
				render: (desc?: string | null) => desc || <Text type="secondary">-</Text>,
			},
		];
		if (canManage) {
			cols.push(
				actionColumn<MetamodelType>(
					(row) => [
						{
							key: "edit",
							label: "编辑",
							onClick: () => openEditTypeModal(row),
						},
						{
							key: "delete",
							label: "删除",
							danger: true,
							disabled: row.builtin,
							tooltip: row.builtin ? "内置元模型类型受保护，不允许删除" : undefined,
							confirm: row.builtin ? undefined : `确定删除元模型类型「${row.name} (${row.code})」？`,
							onClick: () => void handleDeleteType(row),
						},
					],
					{ maxActions: 2 },
				),
			);
		}
		return cols;
	}, [canManage]);

	const attributeColumns: ColumnsType<MetamodelAttribute> = useMemo(() => {
		const cols: ColumnsType<MetamodelAttribute> = [
			{
				title: "所属类型",
				dataIndex: "typeCode",
				width: 130,
				render: (val: string) => <Tag color="blue">{val}</Tag>,
			},
			{
				title: "属性键",
				dataIndex: "attrKey",
				width: 150,
				render: (val: string) => <Text code>{val}</Text>,
			},
			{ title: "属性名称", dataIndex: "attrName", width: 150 },
			{
				title: "值类型",
				dataIndex: "valueType",
				width: 110,
				render: (val: string) => <Tag color={VALUE_TYPE_COLOR_MAP[val] || "default"}>{val}</Tag>,
			},
			{
				title: "必填",
				dataIndex: "required",
				width: 80,
				render: (req: boolean) => (req ? <Tag color="red">必填</Tag> : <Tag>选填</Tag>),
			},
			{
				title: "枚举项 / 默认值",
				key: "options",
				width: 220,
				render: (_: unknown, row: MetamodelAttribute) => {
					const opts = parseEnumOptions(row.enumOptionsJson);
					return (
						<Space size={4} wrap>
							{opts.length > 0
								? opts.map((opt) => (
										<Tag key={opt} color="purple">
											{opt}
										</Tag>
									))
								: null}
							{row.defaultValue ? <Text type="secondary">默认: {row.defaultValue}</Text> : null}
							{!opts.length && !row.defaultValue ? <Text type="secondary">-</Text> : null}
						</Space>
					);
				},
			},
			{ title: "排序", dataIndex: "sortOrder", width: 70 },
			{
				title: "状态",
				dataIndex: "enabled",
				width: 85,
				render: (enabled: boolean) => <Tag color={enabled ? "green" : "default"}>{enabled ? "启用" : "停用"}</Tag>,
			},
		];
		if (canManage) {
			cols.push(
				actionColumn<MetamodelAttribute>(
					(row) => [
						{
							key: "edit",
							label: "编辑",
							onClick: () => openEditAttrModal(row),
						},
						{
							key: "delete",
							label: "删除",
							danger: true,
							confirm: `确定删除属性「${row.attrName} (${row.attrKey})」？`,
							onClick: () => void handleDeleteAttribute(row),
						},
					],
					{ maxActions: 2 },
				),
			);
		}
		return cols;
	}, [canManage]);

	const relationColumns: ColumnsType<MetamodelRelation> = useMemo(() => {
		const cols: ColumnsType<MetamodelRelation> = [
			{
				title: "关系编码",
				dataIndex: "code",
				width: 170,
				render: (val: string) => <Text code>{val}</Text>,
			},
			{ title: "关系名称", dataIndex: "name", width: 150 },
			{
				title: "源类型 → 目标类型",
				key: "endpoints",
				width: 210,
				render: (_: unknown, row: MetamodelRelation) => (
					<Space size={4}>
						<Tag color="blue">{row.sourceTypeCode}</Tag>
						<span>{row.directional ? "→" : "↔"}</span>
						<Tag color="purple">{row.targetTypeCode}</Tag>
					</Space>
				),
			},
			{
				title: "基数",
				dataIndex: "cardinality",
				width: 140,
				render: (val: string) => <Tag>{val}</Tag>,
			},
			{
				title: "方向性",
				dataIndex: "directional",
				width: 90,
				render: (dir: boolean) => <Tag color={dir ? "geekblue" : "cyan"}>{dir ? "有向" : "无向"}</Tag>,
			},
			{
				title: "状态",
				dataIndex: "enabled",
				width: 85,
				render: (enabled: boolean) => <Tag color={enabled ? "green" : "default"}>{enabled ? "启用" : "停用"}</Tag>,
			},
			{
				title: "说明",
				dataIndex: "description",
				width: 220,
				render: (desc?: string | null) => desc || <Text type="secondary">-</Text>,
			},
		];
		if (canManage) {
			cols.push(
				actionColumn<MetamodelRelation>(
					(row) => [
						{
							key: "edit",
							label: "编辑",
							onClick: () => openEditRelModal(row),
						},
						{
							key: "delete",
							label: "删除",
							danger: true,
							confirm: `确定删除元模型关系「${row.name} (${row.code})」？`,
							onClick: () => void handleDeleteRelation(row),
						},
					],
					{ maxActions: 2 },
				),
			);
		}
		return cols;
	}, [canManage]);

	const parentTypeOptions = useMemo(
		() =>
			types
				.filter((t) => !editingType || t.code !== editingType.code)
				.map((t) => ({ label: `${t.name} (${t.code})`, value: t.code })),
		[types, editingType],
	);

	return (
		<Card>
			<Tabs
				activeKey={subTab}
				onChange={setSubTab}
				items={[
					{
						key: "types",
						label: `元模型类型 (${types.length})`,
						children: (
							<Space direction="vertical" size={12} className="w-full">
								<Space wrap className="w-full justify-between">
									<Space wrap>
										<Select
											value={categoryFilter}
											onChange={setCategoryFilter}
											options={CATEGORY_OPTIONS}
											style={{ width: 210 }}
										/>
										<Input.Search
											allowClear
											value={typeKeyword}
											onChange={(e) => setTypeKeyword(e.target.value)}
											placeholder="按编码、名称或说明搜索"
											style={{ width: 240 }}
										/>
										<Button onClick={() => void loadTypes()}>刷新</Button>
									</Space>
									{canManage ? (
										<Button type="primary" onClick={openCreateTypeModal}>
											新增元模型类型
										</Button>
									) : null}
								</Space>
								<Spin spinning={typesLoading}>
									{filteredTypes.length ? (
										<CompactTable
											rowKey={(row: MetamodelType) => row.id}
											columns={typeColumns}
											dataSource={filteredTypes}
											scroll={{ x: 960 }}
											pagination={{ pageSize: 15, showSizeChanger: true }}
										/>
									) : (
										<EmptyState title="暂无元模型类型" description="请调整筛选条件或新增自定义元模型类型。" />
									)}
								</Spin>
							</Space>
						),
					},
					{
						key: "attributes",
						label: `属性定义 (${attributes.length})`,
						children: (
							<Space direction="vertical" size={12} className="w-full">
								<Space wrap className="w-full justify-between">
									<Space wrap>
										<Select
											value={attrTypeFilter}
											onChange={setAttrTypeFilter}
											options={[{ label: "全部元模型类型", value: "ALL" }, ...typeOptions]}
											style={{ width: 220 }}
										/>
										<Button onClick={() => void loadAttributes()}>刷新</Button>
									</Space>
									{canManage ? (
										<Button type="primary" onClick={openCreateAttrModal}>
											新增属性定义
										</Button>
									) : null}
								</Space>
								<Spin spinning={attrsLoading}>
									{attributes.length ? (
										<CompactTable
											rowKey={(row: MetamodelAttribute) => row.id}
											columns={attributeColumns}
											dataSource={attributes}
											scroll={{ x: 1000 }}
											pagination={{ pageSize: 15, showSizeChanger: true }}
										/>
									) : (
										<EmptyState title="暂无属性定义" description="可为内置或自定义元模型类型添加扩展属性。" />
									)}
								</Spin>
							</Space>
						),
					},
					{
						key: "relations",
						label: `关系定义 (${relations.length})`,
						children: (
							<Space direction="vertical" size={12} className="w-full">
								<Space wrap className="w-full justify-between">
									<Space wrap>
										<Select
											value={relTypeFilter}
											onChange={setRelTypeFilter}
											options={[{ label: "全部元模型类型", value: "ALL" }, ...typeOptions]}
											style={{ width: 220 }}
										/>
										<Button onClick={() => void loadRelations()}>刷新</Button>
									</Space>
									{canManage ? (
										<Button type="primary" onClick={openCreateRelModal}>
											新增关系定义
										</Button>
									) : null}
								</Space>
								<Spin spinning={relsLoading}>
									{relations.length ? (
										<CompactTable
											rowKey={(row: MetamodelRelation) => row.id}
											columns={relationColumns}
											dataSource={relations}
											scroll={{ x: 1000 }}
											pagination={{ pageSize: 15, showSizeChanger: true }}
										/>
									) : (
										<EmptyState title="暂无关系定义" description="定义跨元模型类型间的语义关系，可用于血缘与影响分析扩展。" />
									)}
								</Spin>
							</Space>
						),
					},
				]}
			/>

			{/* Type Create / Edit Modal */}
			<Modal
				title={editingType ? `编辑元模型类型：${editingType.code}` : "新增元模型类型"}
				open={typeModalOpen}
				confirmLoading={typeSaving}
				okText="保存"
				cancelText="取消"
				destroyOnClose
				onOk={() => void handleSaveType()}
				onCancel={() => !typeSaving && setTypeModalOpen(false)}
			>
				<Form form={typeForm} layout="vertical">
					<Form.Item
						name="code"
						label="类型编码"
						rules={[
							{ required: true, message: "请输入类型编码" },
							{ pattern: /^[A-Za-z][A-Za-z0-9_-]{0,63}$/, message: "以字母开头，仅含字母、数字、下划线或短横线" },
						]}
					>
						<Input placeholder="如 DATA_MART、FEATURE_VIEW" disabled={Boolean(editingType?.builtin)} />
					</Form.Item>
					<Form.Item name="name" label="类型名称" rules={[{ required: true, message: "请输入类型名称" }]}>
						<Input placeholder="如 特征视图" maxLength={128} />
					</Form.Item>
					<Form.Item name="category" label="元模型分类" rules={[{ required: true, message: "请选择分类" }]}>
						<Select options={CATEGORY_FORM_OPTIONS} />
					</Form.Item>
					<Form.Item name="parentTypeCode" label="父元模型类型（可选）">
						<Select allowClear placeholder="选择父类型以继承属性" options={parentTypeOptions} />
					</Form.Item>
					<Form.Item name="description" label="说明">
						<Input.TextArea rows={3} placeholder="描述该元模型类型的适用范围" />
					</Form.Item>
					<Form.Item name="enabled" label="启用状态" valuePropName="checked">
						<Switch checkedChildren="启用" unCheckedChildren="停用" />
					</Form.Item>
				</Form>
			</Modal>

			{/* Attribute Create / Edit Modal */}
			<Modal
				title={editingAttr ? `编辑属性定义：${editingAttr.attrKey}` : "新增属性定义"}
				open={attrModalOpen}
				confirmLoading={attrSaving}
				okText="保存"
				cancelText="取消"
				destroyOnClose
				onOk={() => void handleSaveAttribute()}
				onCancel={() => !attrSaving && setAttrModalOpen(false)}
			>
				<Form form={attrForm} layout="vertical">
					<Form.Item name="typeCode" label="所属元模型类型" rules={[{ required: true, message: "请选择所属类型" }]}>
						<Select options={typeOptions} placeholder="选择元模型类型" />
					</Form.Item>
					<Form.Item
						name="attrKey"
						label="属性键 (attrKey)"
						rules={[
							{ required: true, message: "请输入属性键" },
							{ pattern: /^[A-Za-z][A-Za-z0-9_.-]{0,63}$/, message: "以字母开头，仅含字母、数字、下划线、短横线或点号" },
						]}
					>
						<Input placeholder="如 slaTier、retentionDays" />
					</Form.Item>
					<Form.Item name="attrName" label="属性名称" rules={[{ required: true, message: "请输入属性名称" }]}>
						<Input placeholder="如 服务保障等级" maxLength={128} />
					</Form.Item>
					<Form.Item name="valueType" label="值类型" rules={[{ required: true, message: "请选择值类型" }]}>
						<Select options={VALUE_TYPE_OPTIONS} />
					</Form.Item>
					{watchedValueType === "ENUM" ? (
						<Form.Item label="枚举选项列表" required>
							<Space direction="vertical" size={8} className="w-full">
								<Space.Compact className="w-full">
									<Input
										value={enumOptionInput}
										onChange={(e) => setEnumOptionInput(e.target.value)}
										onPressEnter={(e) => {
											e.preventDefault();
											addEnumOptionsFromInput();
										}}
										placeholder="输入枚举值，支持逗号分隔批量添加"
									/>
									<Button onClick={addEnumOptionsFromInput}>添加选项</Button>
								</Space.Compact>
								<Space size={[4, 6]} wrap>
									{enumDraftItems.length ? (
										enumDraftItems.map((opt) => (
											<Tag key={opt} closable color="purple" onClose={() => removeEnumOption(opt)}>
												{opt}
											</Tag>
										))
									) : (
										<Text type="secondary">尚未添加枚举选项</Text>
									)}
								</Space>
							</Space>
						</Form.Item>
					) : null}
					<Form.Item name="defaultValue" label="默认值（可选）">
						<Input placeholder="需与所选值类型一致" />
					</Form.Item>
					<Space size={16} wrap>
						<Form.Item name="required" label="是否必填" valuePropName="checked">
							<Switch checkedChildren="必填" unCheckedChildren="选填" />
						</Form.Item>
						<Form.Item name="sortOrder" label="排序号">
							<InputNumber min={0} max={9999} style={{ width: 120 }} />
						</Form.Item>
						<Form.Item name="enabled" label="启用状态" valuePropName="checked">
							<Switch checkedChildren="启用" unCheckedChildren="停用" />
						</Form.Item>
					</Space>
					<Form.Item name="description" label="说明">
						<Input.TextArea rows={2} placeholder="属性填写说明与校验口径" />
					</Form.Item>
				</Form>
			</Modal>

			{/* Relation Create / Edit Modal */}
			<Modal
				title={editingRel ? `编辑关系定义：${editingRel.code}` : "新增关系定义"}
				open={relModalOpen}
				confirmLoading={relSaving}
				okText="保存"
				cancelText="取消"
				destroyOnClose
				onOk={() => void handleSaveRelation()}
				onCancel={() => !relSaving && setRelModalOpen(false)}
			>
				<Form form={relForm} layout="vertical">
					<Form.Item
						name="code"
						label="关系编码"
						rules={[
							{ required: true, message: "请输入关系编码" },
							{ pattern: /^[A-Za-z][A-Za-z0-9_-]{0,63}$/, message: "以字母开头，仅含字母、数字、下划线或短横线" },
						]}
					>
						<Input placeholder="如 FEEDS_REPORT、SERVES_API" />
					</Form.Item>
					<Form.Item name="name" label="关系名称" rules={[{ required: true, message: "请输入关系名称" }]}>
						<Input placeholder="如 供给报表" maxLength={128} />
					</Form.Item>
					<Form.Item name="sourceTypeCode" label="源元模型类型" rules={[{ required: true, message: "请选择源类型" }]}>
						<Select options={typeOptions} />
					</Form.Item>
					<Form.Item name="targetTypeCode" label="目标元模型类型" rules={[{ required: true, message: "请选择目标类型" }]}>
						<Select options={typeOptions} />
					</Form.Item>
					<Form.Item name="cardinality" label="关系基数" rules={[{ required: true, message: "请选择基数" }]}>
						<Select options={CARDINALITY_OPTIONS} />
					</Form.Item>
					<Space size={24}>
						<Form.Item name="directional" label="是否有向" valuePropName="checked">
							<Switch checkedChildren="有向" unCheckedChildren="无向" />
						</Form.Item>
						<Form.Item name="enabled" label="启用状态" valuePropName="checked">
							<Switch checkedChildren="启用" unCheckedChildren="停用" />
						</Form.Item>
					</Space>
					<Form.Item name="description" label="说明">
						<Input.TextArea rows={2} placeholder="描述关系语义及影响分析用途" />
					</Form.Item>
				</Form>
			</Modal>
		</Card>
	);
}

export interface AssetCustomAttributesDrawerProps {
	open: boolean;
	assetId?: string | null;
	assetName?: string | null;
	defaultTypeCode?: string | null;
	canManage: boolean;
	onClose: () => void;
}

export function AssetCustomAttributesDrawer({
	open,
	assetId,
	assetName,
	defaultTypeCode,
	canManage,
	onClose,
}: AssetCustomAttributesDrawerProps) {
	const { message: toast } = App.useApp();
	const [loading, setLoading] = useState(false);
	const [saving, setSaving] = useState(false);
	const [types, setTypes] = useState<MetamodelType[]>([]);
	const [relations, setRelations] = useState<MetamodelRelation[]>([]);
	const [selectedTypeCode, setSelectedTypeCode] = useState<string>("TABLE");
	const [view, setView] = useState<AssetCustomAttributesView | null>(null);
	const [customRelations, setCustomRelations] = useState<AssetCustomRelationView[]>([]);
	const [attrForm] = Form.useForm();
	const [relForm] = Form.useForm();
	const [addingRel, setAddingRel] = useState(false);

	const loadDrawerData = useCallback(
		async (targetAssetId: string, typeCode?: string) => {
			setLoading(true);
			try {
				const [typeList, relList, attrView, assetRels] = await Promise.all([
					listMetamodelTypes({ enabledOnly: true }),
					listMetamodelRelations({ enabledOnly: true }),
					getAssetCustomAttributes(targetAssetId, typeCode),
					listAssetCustomRelations(targetAssetId),
				]);
				setTypes(Array.isArray(typeList) ? typeList : []);
				setRelations(Array.isArray(relList) ? relList : []);
				setView(attrView || null);
				setCustomRelations(Array.isArray(assetRels) ? assetRels : []);
				if (attrView?.typeCode) {
					setSelectedTypeCode(attrView.typeCode);
				}
				const initialValues: Record<string, unknown> = {};
				const rawValues = attrView?.values || {};
				for (const def of attrView?.definitions || []) {
					const val = rawValues[def.attrKey];
					if (def.valueType === "BOOLEAN") {
						initialValues[def.attrKey] = val === true ? "true" : val === false ? "false" : undefined;
					} else {
						initialValues[def.attrKey] = val !== undefined && val !== null ? val : undefined;
					}
				}
				attrForm.setFieldsValue(initialValues);
			} catch (err) {
				toast.error(extractErrorMessage(err, "加载资产扩展属性失败"));
			} finally {
				setLoading(false);
			}
		},
		[attrForm, toast],
	);

	useEffect(() => {
		if (!open || !assetId) return;
		const initialType = String(defaultTypeCode || "TABLE").toUpperCase();
		setSelectedTypeCode(initialType);
		attrForm.resetFields();
		relForm.resetFields();
		void loadDrawerData(assetId, initialType);
	}, [open, assetId, defaultTypeCode, attrForm, relForm, loadDrawerData]);

	const handleTypeSwitch = (nextType: string) => {
		setSelectedTypeCode(nextType);
		attrForm.resetFields();
		if (assetId) {
			void loadDrawerData(assetId, nextType);
		}
	};

	const handleSaveAttrs = async () => {
		if (!assetId) return;
		try {
			const formValues = await attrForm.validateFields();
			const payloadValues: Record<string, unknown> = {};
			for (const def of view?.definitions || []) {
				const raw = formValues[def.attrKey];
				if (raw === undefined || raw === null || raw === "") {
					continue;
				}
				if (def.valueType === "BOOLEAN") {
					payloadValues[def.attrKey] = raw === "true" || raw === true;
				} else {
					payloadValues[def.attrKey] = raw;
				}
			}
			setSaving(true);
			await saveAssetCustomAttributes(assetId, {
				typeCode: selectedTypeCode,
				values: payloadValues,
			});
			toast.success("资产扩展属性已保存");
			await loadDrawerData(assetId, selectedTypeCode);
		} catch (err: unknown) {
			if ((err as { errorFields?: unknown })?.errorFields) return;
			toast.error(extractErrorMessage(err, "保存资产扩展属性失败"));
		} finally {
			setSaving(false);
		}
	};

	const handleAddRelation = async () => {
		if (!assetId) return;
		try {
			const vals = await relForm.validateFields();
			setAddingRel(true);
			const direction = vals.direction || "OUTGOING";
			await createAssetCustomRelation(assetId, {
				relationCode: vals.relationCode,
				sourceAssetId: direction === "OUTGOING" ? assetId : String(vals.peerAssetId).trim(),
				targetAssetId: direction === "OUTGOING" ? String(vals.peerAssetId).trim() : assetId,
			});
			toast.success("自定义资产关系已创建");
			relForm.resetFields();
			await loadDrawerData(assetId, selectedTypeCode);
		} catch (err: unknown) {
			if ((err as { errorFields?: unknown })?.errorFields) return;
			toast.error(extractErrorMessage(err, "创建自定义资产关系失败"));
		} finally {
			setAddingRel(false);
		}
	};

	const handleDeleteRelation = async (instanceId: string) => {
		if (!assetId) return;
		try {
			await deleteAssetCustomRelation(assetId, instanceId);
			toast.success("已移除资产关系");
			await loadDrawerData(assetId, selectedTypeCode);
		} catch (err) {
			toast.error(extractErrorMessage(err, "移除资产关系失败"));
		}
	};

	const relationInstanceColumns: ColumnsType<AssetCustomRelationView> = useMemo(() => {
		const cols: ColumnsType<AssetCustomRelationView> = [
			{
				title: "关系",
				key: "relation",
				width: 150,
				render: (_: unknown, row: AssetCustomRelationView) => (
					<Space direction="vertical" size={2}>
						<span>{row.relationName}</span>
						<Text code>{row.relationCode}</Text>
					</Space>
				),
			},
			{
				title: "方向",
				dataIndex: "directionRelativeToAsset",
				width: 90,
				render: (dir: string) => (
					<Tag color={dir === "OUTGOING" ? "blue" : dir === "INCOMING" ? "green" : "cyan"}>
						{dir === "OUTGOING" ? "出边" : dir === "INCOMING" ? "入边" : "双向"}
					</Tag>
				),
			},
			{
				title: "关联资产 ID",
				key: "peer",
				width: 220,
				render: (_: unknown, row: AssetCustomRelationView) => {
					const peerId = row.sourceAssetId === assetId ? row.targetAssetId : row.sourceAssetId;
					const peerType = row.sourceAssetId === assetId ? row.targetTypeCode : row.sourceTypeCode;
					return (
						<Space direction="vertical" size={2}>
							<Text code>{peerId}</Text>
							{peerType ? <Tag>{peerType}</Tag> : null}
						</Space>
					);
				},
			},
		];
		if (canManage) {
			cols.push(
				actionColumn<AssetCustomRelationView>(
					(row) => [
						{
							key: "delete",
							label: "移除",
							danger: true,
							confirm: "确定移除该条自定义资产关系？",
							onClick: () => void handleDeleteRelation(row.id),
						},
					],
					{ maxActions: 1 },
				),
			);
		}
		return cols;
	}, [assetId, canManage]);

	if (!open) return null;

	return (
		<Card
			data-testid="metamodel-custom-attributes-panel"
			title={assetName ? `元模型扩展属性与关系：${assetName}` : "元模型扩展属性与关系"}
			extra={<Button onClick={onClose}>返回资产列表</Button>}
		>
			<Spin spinning={loading}>
				<Tabs
					defaultActiveKey="attrs"
					items={[
						{
							key: "attrs",
							label: "扩展属性",
							children: (
								<Space direction="vertical" size={16} className="w-full">
									<Space wrap>
										<Text type="secondary">元模型类型：</Text>
										<Select
											value={selectedTypeCode}
											onChange={handleTypeSwitch}
											style={{ width: 240 }}
											options={types.map((t) => ({ label: `${t.name} (${t.code})`, value: t.code }))}
										/>
									</Space>
									{view && view.definitions.length > 0 ? (
										<Form form={attrForm} layout="vertical" disabled={!canManage}>
											{view.definitions.map((def) => {
												const rules = def.required ? [{ required: true, message: `请填写 ${def.attrName}` }] : [];
												let control: ReactNode = <Input placeholder={def.description || `请输入 ${def.attrName}`} />;
												if (def.valueType === "NUMBER") {
													control = <InputNumber className="w-full" placeholder={def.description || "请输入数值"} />;
												} else if (def.valueType === "BOOLEAN") {
													control = (
														<Select
															allowClear
															placeholder="请选择布尔值"
															options={[
																{ label: "是 (true)", value: "true" },
																{ label: "否 (false)", value: "false" },
															]}
														/>
													);
												} else if (def.valueType === "DATE") {
													control = <Input placeholder="YYYY-MM-DD（如 2026-12-02）" />;
												} else if (def.valueType === "ENUM") {
													const enumOpts = parseEnumOptions(def.enumOptionsJson);
													control = (
														<Select
															allowClear
															placeholder="请选择枚举项"
															options={enumOpts.map((opt) => ({ label: opt, value: opt }))}
														/>
													);
												}
												return (
													<Form.Item
														key={def.attrKey}
														name={def.attrKey}
														label={
															<Space size={6}>
																<span>{def.attrName}</span>
																<Tag color={VALUE_TYPE_COLOR_MAP[def.valueType] || "default"}>{def.valueType}</Tag>
															</Space>
														}
														extra={def.description || undefined}
														rules={rules}
													>
														{control}
													</Form.Item>
												);
											})}
											{canManage ? (
												<Button type="primary" loading={saving} onClick={() => void handleSaveAttrs()}>
													保存扩展属性
												</Button>
											) : null}
										</Form>
									) : (
										<Alert
											type="info"
											showIcon
											message={`类型 ${selectedTypeCode} 暂未定义启用的扩展属性`}
											description="可前往「元模型管理 → 属性定义」为该类型配置自定义属性。"
										/>
									)}
								</Space>
							),
						},
						{
							key: "relations",
							label: `自定义关系 (${customRelations.length})`,
							children: (
								<Space direction="vertical" size={16} className="w-full">
									{canManage ? (
										<Form form={relForm} layout="vertical">
											<Space wrap align="start" className="w-full">
												<Form.Item
													name="relationCode"
													label="关系定义"
													rules={[{ required: true, message: "请选择关系" }]}
													style={{ minWidth: 200 }}
												>
													<Select
														placeholder="选择关系类型"
														options={relations.map((r) => ({
															label: `${r.name} (${r.code})`,
															value: r.code,
														}))}
													/>
												</Form.Item>
												<Form.Item name="direction" label="方向" initialValue="OUTGOING" style={{ width: 120 }}>
													<Select
														options={[
															{ label: "当前 → 目标", value: "OUTGOING" },
															{ label: "源 → 当前", value: "INCOMING" },
														]}
													/>
												</Form.Item>
												<Form.Item
													name="peerAssetId"
													label="关联资产 UUID"
													rules={[{ required: true, message: "请输入关联资产 UUID" }]}
													style={{ minWidth: 240 }}
												>
													<Input placeholder="输入目标/源资产 UUID" />
												</Form.Item>
											</Space>
											<Button type="primary" loading={addingRel} onClick={() => void handleAddRelation()}>
												绑定自定义关系
											</Button>
										</Form>
									) : null}
									{customRelations.length ? (
										<CompactTable
											rowKey={(row: AssetCustomRelationView) => row.id}
											columns={relationInstanceColumns}
											dataSource={customRelations}
											pagination={false}
										/>
									) : (
										<EmptyState title="暂无自定义关系" description="尚未为该资产建立扩展元模型关系。" />
									)}
								</Space>
							),
						},
					]}
				/>
			</Spin>
		</Card>
	);
}

export default MetamodelManagementPanel;
