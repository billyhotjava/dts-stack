import { DeleteOutlined, PlusOutlined } from "@ant-design/icons";
import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Form, Input, Modal, Radio, Select, Space, Switch, Table, Typography, message } from "antd";
import { useMemo, useState } from "react";
import {
	type FillFieldSpec,
	type FillFieldType,
	type FillForm,
	type FillTargetColumn,
	type FillTargetMode,
	createFillForm,
	updateFillForm,
	parseFillFormFields,
	listFillColumns,
	listFillSchemas,
	listFillSources,
	listFillTables,
} from "@/api/fillingApi";

const LOCAL = "local";
const types: { value: FillFieldType; label: string }[] = [
	{ value: "STRING", label: "文本" },
	{ value: "NUMBER", label: "数值" },
	{ value: "DATE", label: "日期" },
	{ value: "BOOLEAN", label: "布尔" },
	{ value: "ENUM", label: "枚举" },
];
type Draft = FillFieldSpec & { key: number; optionsText: string };
let sequence = 0;
function draft(field: FillFieldSpec): Draft {
	return { ...field, key: ++sequence, optionsText: field.options?.join(",") || "" };
}

export function fieldsFromColumns(columns: FillTargetColumn[]): FillFieldSpec[] {
	return columns
		.filter((column) => column.writable && column.type)
		.map((column) => ({
			name: column.name,
			label: column.label || column.name,
			type: column.type!,
			targetColumn: column.name,
			required: column.required,
		}));
}

export function mappingError(fields: FillFieldSpec[], columns: FillTargetColumn[]) {
	const used = new Set<string>();
	for (const field of fields) {
		const column = columns.find((c) => c.name === field.targetColumn && c.writable);
		if (!column) return "请为每个填报字段选择可写的目标列";
		if (used.has(column.name)) return "目标列重复映射：" + column.name;
		used.add(column.name);
		if (column.type !== (field.type === "ENUM" ? "STRING" : field.type))
			return "字段类型与目标列不匹配：" + column.name;
		if (column.required && !field.required) return "目标列必须设为必填：" + column.name;
	}
	const missing = columns.find((c) => c.required && !used.has(c.name));
	return missing ? "缺少必填目标列：" + missing.name : "";
}

function errorText(err: unknown) {
	const response = (err as { response?: { data?: { message?: string; detail?: string } } })?.response?.data;
	return (
		response?.detail || response?.message || (err instanceof Error ? err.message : "操作失败，请检查数据源和表结构")
	);
}

type Props = { editing: FillForm | null; onClose: () => void; onSaved: () => void };
export function FillFormEditor({ editing, onClose, onSaved }: Props) {
	const [form] = Form.useForm();
	const [mode, setMode] = useState<FillTargetMode>(editing?.targetMode || "CREATE");
	const [sourceId, setSource] = useState(editing?.targetSourceId || undefined);
	const [schema, setSchema] = useState(editing?.targetSchema || "ods");
	const [table, setTable] = useState(editing?.targetTable || "");
	const [saving, setSaving] = useState(false);
	const existing = mode === "EXISTING";
	const [drafts, setDrafts] = useState<Draft[] | undefined>(() =>
		editing
			? parseFillFormFields(editing.fieldsJson).map((f) => draft({ ...f, targetColumn: f.targetColumn || f.name }))
			: [
					draft({ name: "biz_name", label: "业务名称", type: "STRING", required: true }),
					draft({ name: "amount", label: "金额", type: "NUMBER", required: false }),
				],
	);
	const sources = useQuery({ queryKey: ["fill-sources"], queryFn: listFillSources, retry: false });
	const schemas = useQuery({
		queryKey: ["fill-schemas", sourceId],
		queryFn: () => listFillSchemas(sourceId),
		retry: false,
	});
	const tables = useQuery({
		queryKey: ["fill-tables", sourceId, schema],
		queryFn: () => listFillTables(sourceId, schema),
		enabled: existing && !!schema,
		retry: false,
	});
	const columns = useQuery({
		queryKey: ["fill-columns", sourceId, schema, table],
		queryFn: () => listFillColumns(sourceId, schema, table),
		enabled: existing && !!table,
		retry: false,
	});
	const generated = useMemo(() => fieldsFromColumns(columns.data || []).map(draft), [columns.data]);
	const rows = drafts ?? generated;
	const loadError =
		(sourceId && sources.error) || schemas.error || (existing && (tables.error || (table && columns.error)));
	const writeable = (columns.data || []).filter((c) => c.writable);
	const issue = existing && columns.data ? mappingError(rows, columns.data) : "";
	const patch = (key: number, changes: Partial<Draft>) =>
		setDrafts(rows.map((row) => (row.key === key ? { ...row, ...changes } : row)));
	const changeTarget = () => {
		if (existing) {
			setTable("");
			setDrafts(undefined);
		}
	};

	const save = async () => {
		const names = rows.map((row) => row.name.trim().toLowerCase());
		if (!table.trim() || !schema || rows.length === 0 || names.some((n) => !n)) {
			message.error("请填写目标表和填报字段标识");
			return;
		}
		if (new Set(names).size !== names.length) {
			message.error("填报字段标识不能重复");
			return;
		}
		if (issue || (existing && !columns.data)) {
			message.error(issue || "请先读取已有表结构");
			return;
		}
		setSaving(true);
		try {
			const values = form.getFieldsValue();
			const fields = rows.map((row, i) => ({
				name: names[i],
				label: row.label.trim() || names[i],
				type: row.type,
				required: row.required,
				targetColumn: existing ? row.targetColumn : undefined,
				options:
					row.type === "ENUM"
						? row.optionsText
								.split(/[,，]/)
								.map((x) => x.trim())
								.filter(Boolean)
						: [],
				defaultValue: row.defaultValue,
			}));
			const payload = {
				name: values.name.trim(),
				description: values.description?.trim() || "",
				targetSchema: schema,
				targetTable: table.trim(),
				targetSourceId: sourceId || null,
				targetMode: mode,
				fields,
			};
			if (editing) await updateFillForm(editing.id, payload);
			else await createFillForm({ ...payload, code: values.code.trim() });
		} catch (err) {
			message.error(errorText(err));
			return;
		} finally {
			setSaving(false);
		}
		message.success(editing ? "填报表单已更新" : "填报表单已创建");
		onClose();
		onSaved();
	};

	return (
		<Modal
			title={editing ? "编辑填报表单" : "新建填报表单"}
			open
			onCancel={onClose}
			onOk={() => form.submit()}
			okText="保存表单"
			confirmLoading={saving}
			width={1040}
			okButtonProps={{
				disabled: Boolean(loadError || issue || (existing && (!table || columns.isFetching || !rows.length))),
			}}
		>
			<Form form={form} layout="vertical" onFinish={() => void save()} initialValues={editing || {}}>
				<div className="grid gap-x-4 md:grid-cols-2">
					<Form.Item
						name="code"
						label="表单编码"
						rules={[{ required: true, whitespace: true, message: "请输入表单编码" }]}
					>
						<Input disabled={!!editing} placeholder="例如：MONTHLY_BUDGET" />
					</Form.Item>
					<Form.Item
						name="name"
						label="表单名称"
						rules={[{ required: true, whitespace: true, message: "请输入表单名称" }]}
					>
						<Input placeholder="例如：月度预算填报表" />
					</Form.Item>
				</div>
				<Form.Item label="写入方式">
					<Radio.Group
						value={mode}
						optionType="button"
						buttonStyle="solid"
						onChange={(e) => {
							const next = e.target.value;
							setMode(next);
							setTable("");
							setDrafts(
								next === "EXISTING"
									? undefined
									: rows.length
										? rows
										: [draft({ name: "", label: "", type: "STRING", required: false })],
							);
						}}
						options={[
							{ label: "新建 ODS 表", value: "CREATE" },
							{ label: "写入已有 ODS 表", value: "EXISTING" },
						]}
					/>
				</Form.Item>
				<div className="grid gap-x-4 md:grid-cols-3">
					<Form.Item label="目标数据源" required>
						<Select
							showSearch
							optionFilterProp="label"
							value={sourceId || LOCAL}
							loading={sources.isFetching}
							onChange={(value) => {
								setSource(value === LOCAL ? undefined : value);
								setSchema("ods");
								changeTarget();
							}}
							options={[
								{ value: LOCAL, label: "平台数据库" },
								...(sources.data || []).map((source) => ({ value: source.id, label: source.name })),
							]}
						/>
					</Form.Item>
					<Form.Item label="目标 Schema" required>
						<Select
							showSearch
							value={schema}
							loading={schemas.isFetching}
							onChange={(value) => {
								setSchema(value);
								changeTarget();
							}}
							options={Array.from(new Set(["ods", ...(schemas.data || [])])).map((value) => ({ value, label: value }))}
						/>
					</Form.Item>
					<Form.Item label={existing ? "已有 ODS 表" : "新表名称"} required>
						{existing ? (
							<Select
								showSearch
								value={table || undefined}
								loading={tables.isFetching}
								placeholder="搜索并选择目标表"
								notFoundContent="当前 Schema 下没有可写的表"
								options={(tables.data || []).map((value) => ({ value, label: value }))}
								onChange={(value) => {
									setTable(value);
									setDrafts(undefined);
								}}
							/>
						) : (
							<Input
								placeholder="例如：ods_project_info"
								value={table}
								onChange={(e) => setTable(e.target.value)}
								maxLength={63}
							/>
						)}
					</Form.Item>
				</div>
				{loadError || sources.error ? (
					<Alert type="error" showIcon message={errorText(loadError || sources.error)} />
				) : (
					<Alert
						type={issue ? "warning" : "info"}
						showIcon
						message={
							issue ||
							(existing
								? "选择表后自动读取可写列。审核通过后追加数据，不改动已有表结构和历史记录。"
								: "发布表单时创建目标表。已发布的填报表可同步新增字段。")
						}
					/>
				)}
				<Form.Item name="description" label="表单说明" className="mt-3">
					<Input placeholder="用途或填报规范说明（可选）" />
				</Form.Item>
			</Form>
			<div className="mb-2 flex items-center justify-between">
				<Typography.Text strong>填报字段设计（{rows.length}）</Typography.Text>
				<Space>
					{existing && table && (
						<Button
							size="small"
							loading={columns.isFetching}
							onClick={async () => {
								const refreshed = await columns.refetch();
								if (refreshed.isSuccess) setDrafts(fieldsFromColumns(refreshed.data).map(draft));
							}}
						>
							重新生成字段
						</Button>
					)}
					<Button
						size="small"
						icon={<PlusOutlined />}
						disabled={existing && !writeable.length}
						onClick={() => setDrafts([...rows, draft({ name: "", label: "", type: "STRING", required: false })])}
					>
						新增字段
					</Button>
				</Space>
			</div>
			<Table<Draft>
				size="small"
				pagination={false}
				scroll={{ x: existing ? 940 : 740, y: 320 }}
				rowKey="key"
				loading={existing && columns.isFetching}
				dataSource={rows}
				locale={{ emptyText: existing && !table ? "请选择已有 ODS 表" : "暂无可写字段" }}
				columns={[
					{
						title: "字段标识",
						width: 146,
						render: (_, row) => (
							<Input
								size="small"
								placeholder="col_name"
								value={row.name}
								onChange={(e) => patch(row.key, { name: e.target.value })}
							/>
						),
					},
					{
						title: "中文名称",
						width: 144,
						render: (_, row) => (
							<Input
								size="small"
								placeholder="显示名称"
								value={row.label}
								onChange={(e) => patch(row.key, { label: e.target.value })}
							/>
						),
					},
					...(existing
						? [
								{
									title: "目标列",
									width: 208,
									render: (_: unknown, row: Draft) => (
										<Select
											size="small"
											className="w-full"
											showSearch
											placeholder="选择目标列"
											value={row.targetColumn}
											options={writeable.map((c) => ({
												value: c.name,
												label: c.name + " · " + c.sqlType + (c.required ? " *" : ""),
											}))}
											onChange={(value) => {
												const column = writeable.find((c) => c.name === value)!;
												patch(row.key, {
													targetColumn: value,
													type: column.type!,
													required: column.required || row.required,
												});
											}}
										/>
									),
								},
							]
						: []),
					{
						title: "字段类型",
						width: 112,
						render: (_, row) => (
							<Select
								className="w-full"
								size="small"
								value={row.type}
								options={types}
								onChange={(type) => patch(row.key, { type })}
							/>
						),
					},
					{
						title: "必填",
						width: 64,
						render: (_, row) => (
							<Switch size="small" checked={row.required} onChange={(required) => patch(row.key, { required })} />
						),
					},
					{
						title: "枚举选项（逗号分隔）",
						width: 165,
						render: (_, row) =>
							row.type === "ENUM" ? (
								<Input
									size="small"
									value={row.optionsText}
									onChange={(e) => patch(row.key, { optionsText: e.target.value })}
								/>
							) : (
								"—"
							),
					},
					{
						title: "删除",
						width: 58,
						render: (_, row) => (
							<Button
								type="text"
								size="small"
								danger
								icon={<DeleteOutlined />}
								disabled={rows.length <= 1}
								onClick={() => setDrafts(rows.filter((r) => r.key !== row.key))}
							/>
						),
					},
				]}
			/>
		</Modal>
	);
}
