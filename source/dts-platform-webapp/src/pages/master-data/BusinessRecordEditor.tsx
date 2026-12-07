import { Button, Form, Input, InputNumber, Select } from "antd";
import type { BusinessRecordInput, BusinessRecordValues } from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";
import { CLASSIFICATION_LABELS_ZH, classificationRank } from "@/utils/classification";
import { classificationLabel } from "@/utils/customerDisplayLabels";

export function formatBusinessValue(code: string, value: BusinessRecordValues[string] | undefined): string {
	if (typeof value === "boolean") return value ? "是" : "否";
	if (value == null || value === "") return "—";
	return code === "classification" ? classificationLabel(value, String(value)) : String(value);
}

function fieldInput(field: ObjectDefinitionField, disabled: boolean) {
	if (field.dataType === "BOOLEAN") {
		return (
			<Select<boolean, { value: boolean; label: string }>
				allowClear={!field.required}
				disabled={disabled}
				options={[
					{ value: true, label: "是" },
					{ value: false, label: "否" },
				]}
			/>
		);
	}
	if (field.dataType === "INTEGER") {
		return <InputNumber className="w-full" precision={0} min={Number.MIN_SAFE_INTEGER} max={Number.MAX_SAFE_INTEGER} />;
	}
	if (field.dataType === "DECIMAL") {
		return <InputNumber<string> className="w-full" stringMode />;
	}
	if (field.allowedValues?.length) {
		return (
			<Select
				allowClear={!field.required}
				disabled={disabled}
				options={field.allowedValues.map((value) => ({ value, label: formatBusinessValue(field.code, value) }))}
			/>
		);
	}
	return (
		<Input
			readOnly={disabled}
			type={field.dataType === "DATE" ? "date" : "text"}
			maxLength={field.maxLength ?? undefined}
			placeholder={
				field.reference === "ORGANIZATION"
					? "请输入部门编码"
					: field.reference === "PERSON"
						? "请输入人员编码"
						: undefined
			}
		/>
	);
}

export function recordClassificationOptions(minimum: string, maximum: string | null) {
	const minRank = classificationRank(minimum);
	const maxRank = classificationRank(maximum ?? undefined);
	if (minRank == null || maxRank == null) return [];
	return Object.entries(CLASSIFICATION_LABELS_ZH).flatMap(([value, label]) => {
		const rank = classificationRank(value);
		return rank != null && rank >= minRank && rank <= maxRank ? [{ value, label }] : [];
	});
}

export function BusinessRecordEditor({
	definition,
	initialValues,
	classificationOptions,
	lockedKey,
	busy,
	onSave,
	onCancel,
}: {
	definition: ObjectDefinition;
	initialValues?: BusinessRecordInput;
	classificationOptions: { value: string; label: string }[];
	lockedKey: boolean;
	busy: boolean;
	onSave: (input: BusinessRecordInput) => void;
	onCancel: () => void;
}) {
	return (
		<Form<BusinessRecordInput>
			layout="vertical"
			initialValues={initialValues}
			disabled={busy}
			onFinish={({ values, classification }) => {
				const result: BusinessRecordValues = {};
				for (const { code } of definition.fields) {
					const value = code === "classification" ? classification : values[code];
					result[code] = typeof value === "string" ? value.trim() || null : (value ?? null);
				}
				onSave({ values: result, classification });
			}}
		>
			<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
				<Form.Item name="classification" label="数据密级" rules={[{ required: true, message: "请选择数据密级" }]}>
					<Select options={classificationOptions} />
				</Form.Item>
				{definition.fields
					.filter((field) => field.code !== "classification")
					.map((field) => (
						<Form.Item
							key={field.code}
							name={["values", field.code]}
							label={field.label}
							rules={[
								{
									required: field.required || field.code === definition.businessKey,
									type: field.dataType === "BOOLEAN" ? "boolean" : field.dataType === "INTEGER" ? "integer" : "string",
									whitespace: field.dataType === "STRING",
									message: `请填写${field.label}`,
								},
							]}
						>
							{fieldInput(field, lockedKey && field.code === definition.businessKey)}
						</Form.Item>
					))}
			</div>
			<div className="flex flex-wrap gap-2">
				<Button type="primary" htmlType="submit" loading={busy}>
					保存草稿
				</Button>
				<Button onClick={onCancel}>取消编辑</Button>
			</div>
		</Form>
	);
}
