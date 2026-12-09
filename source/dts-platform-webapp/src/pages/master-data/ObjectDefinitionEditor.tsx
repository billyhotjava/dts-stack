import type { FormInstance, FormListFieldData } from "antd";
import { Alert, Button, Card, Form, Input, InputNumber, Select, Switch } from "antd";
import type {
	DefinitionComparison,
	DefinitionConditionOperator,
	ObjectCodeRule,
	ObjectDefinition,
	ObjectDefinitionField,
	ObjectDefinitionRule,
} from "@/api/services/masterDataDefinitionService";
import { CLASSIFICATION_LABELS_ZH, classificationRank } from "@/utils/classification";
import {
	codeRuleMaxSerialWidth,
	codeRulePrefixPattern,
	codeRuleValidationMessage,
	firstObjectCodeExample,
	normalizeCodeRulePrefix,
} from "./objectCodeRule";

type EditableField = Omit<ObjectDefinitionField, "allowedValues"> & { allowedValuesText?: string };
type EditableRule = {
	type: ObjectDefinitionRule["type"];
	field?: string;
	when?: { field?: string; op?: DefinitionConditionOperator; valuesText?: string };
	left?: string;
	op?: DefinitionComparison;
	right?: string;
	message?: string;
};
type DefinitionForm = Omit<ObjectDefinition, "fields" | "rules"> & {
	fields: EditableField[];
	rules: EditableRule[];
	objectCode?: string;
	automaticCode: boolean;
};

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

const conditionOperators = [
	{ value: "EQ", label: "等于" },
	{ value: "IN", label: "属于" },
	{ value: "NOT_EMPTY", label: "非空" },
];
const comparisonOperators = [
	{ value: "LT", label: "小于" },
	{ value: "LE", label: "小于等于" },
	{ value: "EQ", label: "等于" },
	{ value: "GE", label: "大于等于" },
	{ value: "GT", label: "大于" },
];
const classificationOptions = Object.entries(CLASSIFICATION_LABELS_ZH).map(([value, label]) => ({ value, label }));
const lines = (text?: string) =>
	text
		?.split(/\r?\n/)
		.map((value) => value.trim())
		.filter(Boolean) ?? [];
const declaredFields = (fields: EditableField[]) => fields.filter((field) => field?.code);
const fieldOptions = (fields: EditableField[]) =>
	declaredFields(fields).map(({ code, label }) => ({ value: code, label: label ? `${label}（${code}）` : code }));
const supportsRange = (dataType: EditableField["dataType"] | undefined) =>
	dataType === "INTEGER" || dataType === "DECIMAL" || dataType === "DATE";

function businessKeys(fields: EditableField[]) {
	return fields.filter(
		(field) =>
			field?.dataType === "STRING" &&
			field.required &&
			!field.reference &&
			(field.maxLength ?? 65) <= 64 &&
			lines(field.allowedValuesText).length === 0,
	);
}

function departments(fields: EditableField[]) {
	return fields.filter((field) => field?.dataType === "STRING" && field.required && field.reference === "ORGANIZATION");
}

function classifications(fields: EditableField[], minimum: string) {
	return fields.filter((field) => {
		if (field?.dataType !== "STRING" || field.reference) return false;
		const values = lines(field.allowedValuesText);
		return (
			values.length > 0 &&
			values.every((value) => classificationOptions.some((option) => option.value === value)) &&
			values.some((value) => (classificationRank(value) ?? 0) >= (classificationRank(minimum) ?? 1))
		);
	});
}

function initialRule(rule: ObjectDefinitionRule): EditableRule {
	if (rule.type === "COMPARE") return rule;
	const { values, ...when } = rule.when;
	return { ...rule, when: { ...when, valuesText: values?.map(String).join("\n") } };
}

function saveRule(rule: EditableRule, fields: EditableField[]): ObjectDefinitionRule {
	if (rule.type === "COMPARE") {
		return { type: rule.type, left: rule.left!, op: rule.op!, right: rule.right!, message: rule.message!.trim() };
	}
	const when = rule.when!;
	const values = when.op === "NOT_EMPTY" ? [] : lines(when.valuesText);
	const isBoolean = fields.find(({ code }) => code === when.field)?.dataType === "BOOLEAN";
	return {
		type: rule.type,
		field: rule.field!,
		when: { field: when.field!, op: when.op!, values: isBoolean ? values.map((value) => value === "true") : values },
		message: rule.message!.trim(),
	};
}

function DefinitionFieldEditor({ field, value }: { field: FormListFieldData; value?: EditableField }) {
	const { dataType: type, maxLength, precision } = value ?? {};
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
			<Form.Item name={[field.name, "label"]} label="字段名称" rules={[{ required: true, whitespace: true }]}>
				<Input maxLength={120} />
			</Form.Item>
			<Form.Item name={[field.name, "dataType"]} label="字段类型" rules={[{ required: true }]}>
				<Select options={[...FIELD_TYPES]} />
			</Form.Item>
			<Form.Item name={[field.name, "required"]} label="必填" valuePropName="checked">
				<Switch />
			</Form.Item>
			{type === "STRING" && (
				<>
					<Form.Item name={[field.name, "maxLength"]} label="文本长度上限">
						<InputNumber className="w-full" min={1} max={4096} precision={0} />
					</Form.Item>
					<Form.Item name={[field.name, "reference"]} label="引用目录">
						<Select allowClear options={[...FIELD_REFERENCES]} placeholder="无引用" />
					</Form.Item>
					<Form.Item name={[field.name, "allowedValuesText"]} label="允许值" help="每行填写一个允许值。">
						<Input.TextArea autoSize={{ minRows: 2, maxRows: 5 }} />
					</Form.Item>
					<Form.Item
						name={[field.name, "pattern"]}
						label="正则格式"
						rules={[
							{
								async validator(_, pattern: string | undefined) {
									if (pattern && (maxLength == null || maxLength > 256)) {
										throw new Error("使用正则格式时，文本长度上限不能超过 256 字符。");
									}
								},
							},
						]}
					>
						<Input maxLength={128} />
					</Form.Item>
				</>
			)}
			{type === "DECIMAL" && (
				<>
					<Form.Item name={[field.name, "precision"]} label="精度">
						<InputNumber className="w-full" min={1} max={38} precision={0} />
					</Form.Item>
					<Form.Item name={[field.name, "scale"]} label="小数位" rules={[{ type: "number", max: precision ?? 38 }]}>
						<InputNumber className="w-full" min={0} max={precision ?? 38} precision={0} />
					</Form.Item>
				</>
			)}
			{supportsRange(type) && (
				<>
					<Form.Item name={[field.name, "minValue"]} label="最小值">
						<Input type={type === "DATE" ? "date" : "text"} />
					</Form.Item>
					<Form.Item name={[field.name, "maxValue"]} label="最大值">
						<Input type={type === "DATE" ? "date" : "text"} />
					</Form.Item>
				</>
			)}
			<Form.Item name={[field.name, "description"]} label="字段说明">
				<Input.TextArea autoSize={{ minRows: 2, maxRows: 5 }} maxLength={1000} />
			</Form.Item>
		</div>
	);
}

function DefinitionRuleEditor({
	field,
	form,
	fields,
	rule,
}: {
	field: FormListFieldData;
	form: FormInstance<DefinitionForm>;
	fields: EditableField[];
	rule?: EditableRule;
}) {
	const fieldByCode = (code?: string) => fields.find((candidate) => candidate?.code === code);
	const selectField = (options: EditableField[], label: string) => ({
		options: fieldOptions(options),
		showSearch: true,
		optionFilterProp: "label",
		placeholder: label,
	});
	const requireField = (options: EditableField[]) => [
		{
			required: true,
			async validator(_: unknown, code?: string) {
				if (!code || !options.some((candidate) => candidate?.code === code)) {
					throw new Error("请选择符合规则的字段。");
				}
			},
		},
	];
	const comparable = fields.filter((candidate) => supportsRange(candidate?.dataType));
	const comparableRight = comparable.filter((candidate) => candidate.dataType === fieldByCode(rule?.left)?.dataType);
	const unique = rule?.type === "UNIQUE_WHEN";
	const targetFields = unique ? fields.filter((candidate) => candidate?.dataType === "STRING") : fields;
	const conditions = fields.filter((candidate) => candidate?.code !== rule?.field);
	const op = rule?.when?.op;
	const conditionField = fieldByCode(rule?.when?.field);
	return (
		<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
			<Form.Item name={[field.name, "type"]} label="规则类型" rules={[{ required: true }]}>
				<Select
					options={[
						{ value: "REQUIRED_WHEN", label: "条件必填" },
						{ value: "UNIQUE_WHEN", label: "条件唯一" },
						{ value: "COMPARE", label: "字段比较" },
					]}
					onChange={(type) =>
						form.setFieldValue(["rules", field.name], {
							type,
							message: rule?.message,
							...(type === "COMPARE" ? { op: "GE" } : { when: { op: "EQ" } }),
						})
					}
				/>
			</Form.Item>
			{rule?.type === "COMPARE" ? (
				<>
					<Form.Item name={[field.name, "left"]} label="左侧字段" rules={requireField(comparable)}>
						<Select {...selectField(comparable, "选择数值或日期字段")} />
					</Form.Item>
					<Form.Item name={[field.name, "op"]} label="比较关系" rules={[{ required: true }]}>
						<Select options={comparisonOperators} />
					</Form.Item>
					<Form.Item name={[field.name, "right"]} label="右侧字段" rules={requireField(comparableRight)}>
						<Select {...selectField(comparableRight, "选择同类型字段")} />
					</Form.Item>
				</>
			) : (
				<>
					<Form.Item
						name={[field.name, "field"]}
						label={unique ? "唯一字段" : "必填字段"}
						rules={requireField(targetFields)}
					>
						<Select
							{...selectField(targetFields, unique ? "选择条件满足后不能重复的文本字段" : "选择条件满足后必填的字段")}
						/>
					</Form.Item>
					<Form.Item name={[field.name, "when", "field"]} label="条件字段" rules={requireField(conditions)}>
						<Select
							{...selectField(conditions, "选择触发条件的字段")}
							onChange={() => form.setFieldValue(["rules", field.name, "when", "valuesText"], undefined)}
						/>
					</Form.Item>
					<Form.Item name={[field.name, "when", "op"]} label="判断方式" rules={[{ required: true }]}>
						<Select options={conditionOperators} />
					</Form.Item>
					{op !== "NOT_EMPTY" && (
						<Form.Item
							name={[field.name, "when", "valuesText"]}
							label="条件值"
							help={conditionField?.dataType === "BOOLEAN" ? "填写 true 或 false。" : undefined}
							rules={[
								{
									required: true,
									async validator(_, text?: string) {
										const values = lines(text);
										if (!values.length || (op === "EQ" && values.length !== 1)) {
											throw new Error(op === "EQ" ? "请填写一个条件值。" : "请至少填写一个条件值。");
										}
										if (
											conditionField?.dataType === "BOOLEAN" &&
											values.some((value) => value !== "true" && value !== "false")
										) {
											throw new Error("是/否字段的条件值仅支持 true 或 false。");
										}
										const allowedValues = lines(conditionField?.allowedValuesText);
										if (allowedValues.length && values.some((value) => !allowedValues.includes(value))) {
											throw new Error("请使用条件字段已配置的允许值。");
										}
									},
								},
							]}
						>
							{op === "IN" ? <Input.TextArea rows={2} placeholder="每行填写一个值" /> : <Input />}
						</Form.Item>
					)}
				</>
			)}
			<Form.Item name={[field.name, "message"]} label="校验提示" rules={[{ required: true, whitespace: true }]}>
				<Input maxLength={200} />
			</Form.Item>
		</div>
	);
}

interface Props {
	definition: ObjectDefinition;
	saving: boolean;
	registering?: boolean;
	initialObjectCode?: string;
	lockedCodeRule?: ObjectCodeRule | null;
	onSave: (definition: ObjectDefinition, objectCode?: string) => void;
	onCancel: () => void;
}

export function ObjectDefinitionEditor({
	definition,
	saving,
	registering,
	initialObjectCode,
	lockedCodeRule,
	onSave,
	onCancel,
}: Props) {
	const [form] = Form.useForm<DefinitionForm>();
	const fields = Form.useWatch("fields", form) ?? [];
	const rules = Form.useWatch("rules", form) ?? [];
	const minimumClassification = Form.useWatch("minimumClassification", form) ?? "INTERNAL";
	const initialCodeRule = lockedCodeRule === undefined ? definition.codeRule : lockedCodeRule;
	const automaticCode = Form.useWatch("automaticCode", form) ?? Boolean(initialCodeRule);
	const codeRule = Form.useWatch("codeRule", form) ?? initialCodeRule;
	const keyCode = Form.useWatch("businessKey", form) ?? definition.businessKey;
	const keyField = fields.find(({ code }) => code === keyCode);
	const codeExample =
		codeRule && !codeRuleValidationMessage(codeRule, keyField) ? firstObjectCodeExample(codeRule) : undefined;
	const initialValues: DefinitionForm = {
		...definition,
		objectCode: initialObjectCode,
		automaticCode: Boolean(initialCodeRule),
		codeRule: initialCodeRule,
		minimumClassification: definition.minimumClassification ?? "INTERNAL",
		fields: definition.fields.map(({ allowedValues, ...field }) => ({
			...field,
			allowedValuesText: allowedValues?.join("\n"),
		})),
		rules: (definition.rules ?? []).map(initialRule),
	};
	const submit = ({
		fields,
		rules,
		objectCode,
		name,
		description,
		automaticCode,
		codeRule,
		...roles
	}: DefinitionForm) => {
		const rule =
			lockedCodeRule !== undefined
				? lockedCodeRule
				: automaticCode && codeRule
					? { ...codeRule, prefix: normalizeCodeRulePrefix(codeRule.prefix) }
					: definition.codeRule === undefined
						? undefined
						: null;
		onSave(
			{
				...roles,
				...(rule === undefined ? {} : { codeRule: rule }),
				name: name.trim(),
				description: description?.trim() || null,
				classificationField: roles.classificationField || null,
				fields: fields.map(({ allowedValuesText, ...field }) => {
					const string = field.dataType === "STRING";
					const decimal = field.dataType === "DECIMAL";
					const range = supportsRange(field.dataType);
					return {
						...field,
						label: field.label.trim(),
						maxLength: string ? (field.maxLength ?? null) : null,
						reference: string ? (field.reference ?? null) : null,
						allowedValues: string ? lines(allowedValuesText) : [],
						description: field.description?.trim() || null,
						precision: decimal ? (field.precision ?? null) : null,
						scale: decimal ? (field.scale ?? null) : null,
						minValue: range ? field.minValue?.trim() || null : null,
						maxValue: range ? field.maxValue?.trim() || null : null,
						pattern: string ? field.pattern || null : null,
					};
				}),
				rules: rules.map((rule) => saveRule(rule, fields)),
			},
			objectCode,
		);
	};
	const roleOptions = [
		{
			name: "businessKey",
			label: "业务主键",
			choices: businessKeys(fields),
			required: true,
			hint: "选择无引用、无允许值且最长 64 字符的必填文本字段",
		},
		{
			name: "ownerDepartmentField",
			label: "归口部门字段",
			choices: departments(fields),
			required: true,
			hint: "选择引用组织机构的必填文本字段",
		},
		{
			name: "classificationField",
			label: "密级字段",
			choices: classifications(fields, minimumClassification),
			required: false,
			hint: "选择允许值为平台密级编码的文本字段",
		},
	] as const;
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
			<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
				<Form.Item name="minimumClassification" label="最低数据密级" rules={[{ required: true }]}>
					<Select options={classificationOptions.filter(({ value }) => value !== "PUBLIC")} />
				</Form.Item>
				{roleOptions.map(({ name, label, choices, required, hint }) => (
					<Form.Item
						key={name}
						name={name}
						label={label}
						rules={[
							{
								required,
								async validator(_, code?: string) {
									if ((!code && required) || (code && !choices.some(({ code: option }) => option === code))) {
										throw new Error(hint);
									}
								},
							},
						]}
					>
						<Select allowClear={!required} options={fieldOptions(choices)} placeholder={hint} />
					</Form.Item>
				))}
			</div>
			<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
				<Form.Item
					name="automaticCode"
					label="自动取号"
					valuePropName="checked"
					extra={lockedCodeRule !== undefined ? "首次发布后编码方式和取号规则已锁定。" : undefined}
				>
					<Switch disabled={saving || lockedCodeRule !== undefined} />
				</Form.Item>
				{automaticCode && (
					<>
						<Form.Item
							name={["codeRule", "prefix"]}
							label="固定前缀"
							rules={[
								{ whitespace: true, required: true, message: "请输入固定前缀。" },
								{
									pattern: codeRulePrefixPattern,
									transform: (value: string | undefined) => value?.trim(),
									message: "前缀须以英文字母或数字开头，可使用 . _ : / -。",
								},
							]}
						>
							<Input maxLength={63} disabled={saving || lockedCodeRule !== undefined} />
						</Form.Item>
						<Form.Item
							name={["codeRule", "serialWidth"]}
							label="流水位数"
							rules={[
								{
									required: true,
									async validator(_, width?: number) {
										const next = form.getFieldValue("codeRule");
										const key = form.getFieldValue("businessKey");
										const fields: EditableField[] | undefined = form.getFieldValue("fields");
										const field = fields?.find((candidate) => candidate.code === key);
										const error = codeRuleValidationMessage({ prefix: next?.prefix, serialWidth: width }, field);
										if (error) throw new Error(error);
									},
								},
							]}
						>
							<InputNumber
								className="w-full"
								min={1}
								max={codeRuleMaxSerialWidth}
								disabled={saving || lockedCodeRule !== undefined}
							/>
						</Form.Item>
						{codeExample && <Form.Item label="编码示例">{codeExample}</Form.Item>}
					</>
				)}
			</div>
			<Form.List
				name="fields"
				rules={[
					{
						async validator(_, values: EditableField[] = []) {
							const codes = declaredFields(values).map(({ code }) => code);
							if (new Set(codes).size !== codes.length) throw new Error("字段编码必须唯一");
						},
					},
				]}
			>
				{(items, { add, remove }, { errors }) => (
					<section aria-label="字段定义" className="space-y-3">
						<div className="flex items-center justify-between gap-2">
							<h3 className="m-0 text-base font-semibold">字段定义</h3>
							<Button
								disabled={saving || items.length >= 100}
								onClick={() => add({ dataType: "STRING", required: false })}
							>
								新增字段
							</Button>
						</div>
						{errors.length > 0 && <Alert showIcon type="error" message={<Form.ErrorList errors={errors} />} />}
						{items.map((field, index) => (
							<Card
								key={field.key}
								size="small"
								title={fields[index]?.label || `字段 ${index + 1}`}
								extra={
									<Button type="link" danger size="small" onClick={() => remove(field.name)}>
										删除字段
									</Button>
								}
							>
								<DefinitionFieldEditor field={field} value={fields[index]} />
							</Card>
						))}
					</section>
				)}
			</Form.List>
			<Form.List name="rules">
				{(items, { add, remove }) => (
					<section aria-label="校验规则" className="mt-4 space-y-3">
						<div className="flex items-center justify-between gap-2">
							<h3 className="m-0 text-base font-semibold">校验规则</h3>
							<Button
								disabled={saving || items.length >= 50}
								onClick={() => add({ type: "REQUIRED_WHEN", when: { op: "EQ" } })}
							>
								新增规则
							</Button>
						</div>
						{items.map((field, index) => (
							<Card
								key={field.key}
								size="small"
								title={`规则 ${index + 1}`}
								extra={
									<Button type="link" danger size="small" onClick={() => remove(field.name)}>
										删除规则
									</Button>
								}
							>
								<DefinitionRuleEditor field={field} form={form} fields={fields} rule={rules[index]} />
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
