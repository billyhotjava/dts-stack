import type { FormInstance, FormListFieldData } from "antd";
import { Alert, Button, Card, Form, Input, InputNumber, Select, Switch } from "antd";
import type { ObjectDefinition, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";
import { CLASSIFICATION_LABELS_ZH } from "@/utils/classification";

type EditableField = Omit<ObjectDefinitionField, "allowedValues"> & { allowedValuesText?: string };
type DefinitionForm = Omit<ObjectDefinition, "fields"> & { fields: EditableField[]; objectCode?: string };

export const FIELD_TYPES = [
	{ value: "STRING", label: "文本" },
	{ value: "BOOLEAN", label: "是/否" },
	{ value: "DATE", label: "日期" },
	{ value: "INTEGER", label: "整数" },
	{ value: "DECIMAL", label: "小数" },
] as const;

export const FIELD_REFERENCES = [
	{ value: "ORGANIZATION", label: "组织机构" },
	{ value: "PERSON", label: "人员目录" },
] as const;

function DefinitionFieldEditor({ field, form }: { field: FormListFieldData; form: FormInstance<DefinitionForm> }) {
	const type = Form.useWatch(["fields", field.name, "dataType"], form);
	return (
		<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
			<Form.Item
				name={[field.name, "code"]}
				label="字段编码"
				rules={[
					{ required: true, whitespace: true, message: "请输入字段编码" },
					{ pattern: /^[a-z][a-z0-9_]*$/, message: "使用小写英文字母、数字和下划线，以字母开头" },
				]}
			>
				<Input maxLength={64} />
			</Form.Item>
			<Form.Item
				name={[field.name, "label"]}
				label="字段名称"
				rules={[{ required: true, whitespace: true, message: "请输入字段名称" }]}
			>
				<Input maxLength={120} />
			</Form.Item>
			<Form.Item name={[field.name, "dataType"]} label="字段类型" rules={[{ required: true }]}>
				<Select options={[...FIELD_TYPES]} />
			</Form.Item>
			<Form.Item name={[field.name, "maxLength"]} label="文本长度上限">
				<InputNumber className="w-full" disabled={type !== "STRING"} min={1} max={4096} precision={0} />
			</Form.Item>
			<Form.Item name={[field.name, "reference"]} label="引用目录">
				<Select allowClear disabled={type !== "STRING"} options={[...FIELD_REFERENCES]} placeholder="无引用" />
			</Form.Item>
			<Form.Item name={[field.name, "required"]} label="必填" valuePropName="checked">
				<Switch />
			</Form.Item>
			<Form.Item name={[field.name, "allowedValuesText"]} label="允许值" help="每行填写一个允许值。">
				<Input.TextArea autoSize={{ minRows: 2, maxRows: 5 }} disabled={type !== "STRING"} />
			</Form.Item>
			<Form.Item name={[field.name, "description"]} label="字段说明">
				<Input.TextArea autoSize={{ minRows: 2, maxRows: 5 }} maxLength={1000} />
			</Form.Item>
		</div>
	);
}

interface Props {
	definition: ObjectDefinition;
	saving: boolean;
	registering?: boolean;
	initialObjectCode?: string;
	project?: boolean;
	onSave: (definition: ObjectDefinition, objectCode?: string) => void;
	onCancel: () => void;
}

export function ProjectArchiveDefinitionEditor({
	definition,
	saving,
	registering,
	initialObjectCode,
	project = true,
	onSave,
	onCancel,
}: Props) {
	const [form] = Form.useForm<DefinitionForm>();
	const initialValues: DefinitionForm = {
		...definition,
		objectCode: initialObjectCode,
		minimumClassification: definition.minimumClassification ?? (project ? "SECRET" : "INTERNAL"),
		fields: definition.fields.map(({ allowedValues, ...field }) => ({
			...field,
			allowedValuesText: allowedValues?.join("\n"),
		})),
	};
	const submit = ({ name, description, businessKey, minimumClassification, fields, objectCode }: DefinitionForm) => {
		onSave(
			{
				name: name.trim(),
				description: description?.trim() || null,
				businessKey,
				minimumClassification,
				fields: fields.map(
					({ code, label, dataType, maxLength, required, reference, allowedValuesText, description }) => ({
						code,
						label: label.trim(),
						dataType,
						maxLength: dataType === "STRING" ? (maxLength ?? null) : null,
						required,
						reference: dataType === "STRING" ? (reference ?? null) : null,
						allowedValues:
							dataType === "STRING"
								? (allowedValuesText
										?.split(/\r?\n/)
										.map((value) => value.trim())
										.filter(Boolean) ?? [])
								: [],
						description: description?.trim() || null,
					}),
				),
			},
			objectCode,
		);
	};
	return (
		<Form form={form} layout="vertical" initialValues={initialValues} disabled={saving} onFinish={submit}>
			{registering && (
				<Form.Item
					name="objectCode"
					label="对象编码"
					rules={[
						{ required: true, message: "请输入对象编码" },
						{ pattern: /^[A-Z][A-Z0-9_]{0,63}$/, message: "使用大写英文字母、数字和下划线，以字母开头" },
					]}
				>
					<Input maxLength={64} />
				</Form.Item>
			)}
			<Form.Item name="name" label="对象名称" rules={[{ required: true, whitespace: true, message: "请输入对象名称" }]}>
				<Input maxLength={120} />
			</Form.Item>
			<Form.Item name="description" label="对象说明">
				<Input.TextArea rows={2} maxLength={1000} />
			</Form.Item>
			<Form.Item
				name="minimumClassification"
				label="最低数据密级"
				rules={[{ required: true, message: "请选择最低数据密级" }]}
			>
				<Select
					disabled={project}
					options={Object.entries(CLASSIFICATION_LABELS_ZH)
						.filter(([value]) => value !== "PUBLIC")
						.map(([value, label]) => ({ value, label }))}
				/>
			</Form.Item>
			<Form.Item
				name="businessKey"
				label="业务主键"
				rules={[
					{ required: true, message: "请输入业务主键对应的字段编码" },
					{ pattern: /^[a-z][a-z0-9_]{0,63}$/, message: "使用小写英文字母、数字和下划线，以字母开头" },
				]}
			>
				<Input aria-label="业务主键" maxLength={64} readOnly={!registering} />
			</Form.Item>
			<Form.List
				name="fields"
				rules={[
					{
						async validator(_, fields: EditableField[] = []) {
							if (new Set(fields.map(({ code }) => code)).size !== fields.length) {
								throw new Error("字段编码必须唯一");
							}
							const businessKey = form.getFieldValue("businessKey");
							const key = fields.find(({ code }) => code === businessKey);
							if (
								!key ||
								!key.required ||
								key.dataType !== "STRING" ||
								key.reference ||
								key.allowedValuesText?.trim() ||
								(key.maxLength ?? 65) > 64
							) {
								throw new Error("业务主键应为必填文本字段，最长 64 字符且不使用引用目录或允许值");
							}
							if (!project) return;
							const coreFields = ["project_model", "resp_dept_code", "classification"];
							if (
								coreFields.some(
									(code) =>
										!fields.some((field) => field.code === code && field.required && field.dataType === "STRING"),
								)
							) {
								throw new Error(`项目档案须包含必填文本字段 ${coreFields.join("、")}`);
							}
							if (fields.find(({ code }) => code === "resp_dept_code")?.reference !== "ORGANIZATION") {
								throw new Error("责任部门编码须引用组织机构目录");
							}
						},
					},
				]}
			>
				{(fields, { add, remove }, { errors }) => (
					<section aria-label="字段定义" className="space-y-3">
						<div className="flex items-center justify-between gap-2">
							<h3 className="m-0 text-base font-semibold">字段定义</h3>
							<Button
								disabled={saving || fields.length >= 100}
								onClick={() => add({ dataType: "STRING", required: false })}
							>
								新增字段
							</Button>
						</div>
						{errors.length > 0 && <Alert showIcon type="error" message={<Form.ErrorList errors={errors} />} />}
						{fields.map((field, index) => (
							<Card
								key={field.key}
								size="small"
								title={`字段 ${index + 1}`}
								extra={
									<Button type="link" danger size="small" onClick={() => remove(field.name)}>
										删除字段
									</Button>
								}
							>
								<DefinitionFieldEditor field={field} form={form} />
							</Card>
						))}
					</section>
				)}
			</Form.List>
			<div className="mt-4 flex flex-wrap gap-2">
				<Button type="primary" htmlType="submit" loading={saving}>
					保存草稿
				</Button>
				<Button onClick={onCancel}>取消编辑</Button>
			</div>
		</Form>
	);
}
