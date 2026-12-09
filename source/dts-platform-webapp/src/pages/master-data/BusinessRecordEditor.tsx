import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { Button, Form, Input, Select } from "antd";
import { useEffect, useState } from "react";
import type { BusinessRecordInput, BusinessRecordValues } from "@/api/services/masterDataBusinessService";
import type { ObjectDefinition, ObjectDefinitionField } from "@/api/services/masterDataDefinitionService";
import { listMasterDataOrganizations, listMasterDataPeople } from "@/api/services/masterDataService";
import { CLASSIFICATION_LABELS_ZH, classificationRank } from "@/utils/classification";
import { classificationLabel } from "@/utils/customerDisplayLabels";
import type { BusinessProblem } from "./BusinessActionError";
import { normalizeRecordValue, validateRecordField } from "./recordDefinitionValidation";

const referencePeoplePageSize = 50;

export function formatBusinessValue(value: BusinessRecordValues[string] | undefined, classification = false): string {
	if (typeof value === "boolean") return value ? "是" : "否";
	if (value == null || value === "") return "—";
	return classification ? classificationLabel(value, String(value)) : String(value);
}

function DirectoryField({
	field,
	queryKey,
	value,
	onChange,
	...control
}: {
	field: ObjectDefinitionField;
	queryKey: readonly unknown[];
	value?: string;
	onChange?: (value?: string) => void;
	id?: string;
	disabled?: boolean;
}) {
	const [open, setOpen] = useState(false);
	const [keyword, setKeyword] = useState("");
	const [search, setSearch] = useState("");
	const organization = field.reference === "ORGANIZATION";
	useEffect(() => {
		const timeout = window.setTimeout(() => setSearch(keyword.trim()), 250);
		return () => window.clearTimeout(timeout);
	}, [keyword]);
	const organizations = useQuery({
		queryKey: [...queryKey, "record-reference-organizations"],
		queryFn: ({ signal }) => listMasterDataOrganizations(signal, true),
		enabled: open && organization,
		retry: false,
	});
	const people = useInfiniteQuery({
		queryKey: [...queryKey, "record-reference-people", search],
		queryFn: ({ signal, pageParam }) =>
			listMasterDataPeople(
				{ page: pageParam, size: referencePeoplePageSize, keyword: search || undefined, referenceOnly: true },
				signal,
			),
		initialPageParam: 0,
		getNextPageParam: (last, pages) => (pages.length * referencePeoplePageSize < last.total ? pages.length : undefined),
		enabled: open && !organization,
		retry: false,
	});
	const choices = organization
		? organizations.data?.map(({ code, name }) => ({ value: code, label: name }))
		: people.data?.pages.flatMap(({ items }) =>
				items.map(({ personCode, name }) => ({ value: personCode, label: name })),
			);
	const options = (choices ?? []).flatMap(({ value: code, label }) =>
		code && (!field.allowedValues?.length || field.allowedValues.includes(code))
			? [{ value: code, label: label ? `${label}（${code}）` : code }]
			: [],
	);
	const query = organization ? organizations : people;
	return (
		<Select
			{...control}
			allowClear={!field.required}
			placeholder={organization ? "搜索组织机构" : "搜索人员姓名或编码"}
			showSearch
			optionFilterProp="label"
			filterOption={organization ? undefined : false}
			options={options}
			value={value}
			onChange={onChange}
			onDropdownVisibleChange={setOpen}
			onSearch={organization ? undefined : setKeyword}
			dropdownRender={
				organization || !people.hasNextPage
					? undefined
					: (menu) => (
							<>
								{menu}
								<Button
									type="link"
									loading={people.isFetchingNextPage}
									onMouseDown={(event) => event.preventDefault()}
									onClick={() => void people.fetchNextPage()}
								>
									加载更多人员
								</Button>
							</>
						)
			}
			loading={query.isFetching}
			notFoundContent={query.isError ? "目录加载失败，请重新打开重试" : undefined}
		/>
	);
}

function fieldInput(field: ObjectDefinitionField, disabled: boolean, queryKey: readonly unknown[]) {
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
	if (field.reference) return <DirectoryField field={field} queryKey={queryKey} disabled={disabled} />;
	if (field.allowedValues?.length) {
		return (
			<Select
				allowClear={!field.required}
				disabled={disabled}
				options={field.allowedValues.map((value) => ({ value, label: value }))}
			/>
		);
	}
	if (field.dataType === "DATE") {
		return (
			<Input readOnly={disabled} type="date" min={field.minValue ?? undefined} max={field.maxValue ?? undefined} />
		);
	}
	if (field.dataType === "DECIMAL" || field.dataType === "INTEGER") {
		return (
			<Input readOnly={disabled} inputMode={field.dataType === "DECIMAL" ? "decimal" : "numeric"} maxLength={78} />
		);
	}
	return <Input readOnly={disabled} maxLength={field.maxLength ?? undefined} />;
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
	queryKey,
	problem,
	onSave,
	onCancel,
}: {
	definition: ObjectDefinition;
	initialValues?: BusinessRecordInput;
	classificationOptions: { value: string; label: string }[];
	lockedKey: boolean;
	busy: boolean;
	queryKey: readonly unknown[];
	problem?: BusinessProblem;
	onSave: (input: BusinessRecordInput) => void;
	onCancel: () => void;
}) {
	const [form] = Form.useForm<BusinessRecordInput>();
	const classificationField = definition.fields.find(({ code }) => code === definition.classificationField);
	const automaticBusinessKey = !lockedKey && Boolean(definition.codeRule);
	useEffect(() => {
		if (problem?.code !== "MDM_RECORD_INVALID_VALUES" || !problem.field || !problem.detail) return;
		const field = definition.fields.find(({ code }) => code === problem.field);
		if (field) {
			const name: ["classification"] | ["values", string] =
				field.code === classificationField?.code ? ["classification"] : ["values", field.code];
			form.setFields([{ name, errors: [problem.detail] }]);
			form.scrollToField(name);
		}
	}, [problem, definition.fields, classificationField, form]);

	const valuePath = (code: string) => (code === classificationField?.code ? ["classification"] : ["values", code]);
	return (
		<Form<BusinessRecordInput>
			form={form}
			layout="vertical"
			initialValues={initialValues}
			scrollToFirstError
			disabled={busy}
			onFinish={({ values = {}, classification }) => {
				const result: BusinessRecordValues = {};
				for (const { code, dataType } of definition.fields) {
					if (automaticBusinessKey && code === definition.businessKey) continue;
					const value = normalizeRecordValue(code === classificationField?.code ? classification : values[code]);
					result[code] = value != null && (dataType === "INTEGER" || dataType === "DECIMAL") ? String(value) : value;
				}
				onSave({ values: result, classification });
			}}
		>
			<div className="grid min-w-0 grid-cols-1 gap-x-4 sm:grid-cols-2">
				<Form.Item
					name="classification"
					label={classificationField?.label ?? "数据密级"}
					rules={[{ required: true, message: "请选择数据密级" }]}
				>
					<Select options={classificationOptions} />
				</Form.Item>
				{definition.fields
					.filter(({ code }) => code !== classificationField?.code)
					.map((field) =>
						automaticBusinessKey && field.code === definition.businessKey ? (
							<Form.Item key={field.code} label={field.label}>
								<span>保存草稿后自动生成</span>
							</Form.Item>
						) : (
							<Form.Item
								key={field.code}
								name={["values", field.code]}
								label={field.label}
								extra={field.pattern ? `格式要求：${field.pattern}` : undefined}
								required={field.required || field.code === definition.businessKey}
								dependencies={(definition.rules ?? []).flatMap((rule) => {
									if (rule.type === "REQUIRED_WHEN" && rule.field === field.code) return [valuePath(rule.when.field)];
									if (rule.type === "COMPARE" && rule.left === field.code) return [valuePath(rule.right)];
									return [];
								})}
								rules={[
									({ getFieldValue }) => ({
										async validator(_, value: BusinessRecordValues[string] | undefined) {
											const message = validateRecordField(definition, field, value, (code) =>
												getFieldValue(valuePath(code)),
											);
											if (message) throw new Error(message);
										},
									}),
								]}
							>
								{fieldInput(field, lockedKey && field.code === definition.businessKey, queryKey)}
							</Form.Item>
						),
					)}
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
