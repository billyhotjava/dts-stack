/** biome-ignore-all lint/suspicious/noArrayIndexKey: controlled ordered rows have no local state and must retain focus while their key text is edited. */

export type IndicatorCustomAttributeType = "STRING" | "NUMBER" | "BOOLEAN" | "DATE" | "ENUM";

export type IndicatorCustomAttribute = {
	key: string;
	label?: string | null;
	dataType: IndicatorCustomAttributeType;
	value?: string | null;
	required?: boolean | null;
	description?: string | null;
	enumOptions?: string[] | null;
};

export const CUSTOM_ATTRIBUTE_TYPES: readonly IndicatorCustomAttributeType[] = [
	"STRING",
	"NUMBER",
	"BOOLEAN",
	"DATE",
	"ENUM",
] as const;

export const CUSTOM_ATTRIBUTE_TYPE_LABELS: Record<IndicatorCustomAttributeType, string> = {
	STRING: "文本",
	NUMBER: "数值",
	BOOLEAN: "布尔",
	DATE: "日期",
	ENUM: "枚举",
};

const MAX_CUSTOM_ATTRIBUTES = 50;
const MAX_KEY_LENGTH = 64;
const MAX_LABEL_LENGTH = 128;
const MAX_VALUE_LENGTH = 2000;
const MAX_DESCRIPTION_LENGTH = 500;
const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?)?$/;

const trimToNull = (value: unknown): string | null => {
	const text = String(value ?? "").trim();
	return text ? text : null;
};

const cleanEnumOptions = (options: unknown): string[] | null => {
	if (!Array.isArray(options)) return null;
	const seen = new Set<string>();
	const cleaned: string[] = [];
	for (const raw of options) {
		const item = trimToNull(raw);
		if (!item || seen.has(item)) continue;
		seen.add(item);
		cleaned.push(item);
	}
	return cleaned.length ? cleaned : null;
};

export function normalizeIndicatorCustomAttributes(
	items: readonly IndicatorCustomAttribute[] | null | undefined,
): IndicatorCustomAttribute[] {
	if (!Array.isArray(items) || !items.length) return [];
	return items.map((item) => {
		const rawType = String(item?.dataType || "STRING")
			.trim()
			.toUpperCase();
		const dataType = (
			CUSTOM_ATTRIBUTE_TYPES.includes(rawType as IndicatorCustomAttributeType) ? rawType : "STRING"
		) as IndicatorCustomAttributeType;
		const value = trimToNull(item?.value);
		const normalizedValue =
			dataType === "BOOLEAN" && value && ["true", "false"].includes(value.toLowerCase()) ? value.toLowerCase() : value;
		const enumOptions = dataType === "ENUM" ? cleanEnumOptions(item?.enumOptions) : null;
		return {
			key: String(item?.key ?? "").trim(),
			label: trimToNull(item?.label),
			dataType,
			value: normalizedValue,
			required: Boolean(item?.required),
			description: trimToNull(item?.description),
			...(enumOptions ? { enumOptions } : {}),
		};
	});
}

export function validateIndicatorCustomAttributes(
	items: readonly IndicatorCustomAttribute[] | null | undefined,
): string[] {
	if (!Array.isArray(items) || !items.length) return [];
	const issues: string[] = [];
	if (items.length > MAX_CUSTOM_ATTRIBUTES) {
		issues.push(`自定义扩展属性数量不能超过 ${MAX_CUSTOM_ATTRIBUTES} 项`);
		return issues;
	}
	const seenKeys = new Set<string>();
	for (let index = 0; index < items.length; index += 1) {
		const item = items[index];
		const key = String(item?.key ?? "").trim();
		const rowName = key || `第 ${index + 1} 项`;
		if (!key) {
			issues.push(`自定义扩展属性（${rowName}）的属性键不能为空`);
			continue;
		}
		if (key.length > MAX_KEY_LENGTH) {
			issues.push(`自定义扩展属性 [${key}] 属性键长度不能超过 ${MAX_KEY_LENGTH} 个字符`);
		}
		const lowerKey = key.toLowerCase();
		if (seenKeys.has(lowerKey)) {
			issues.push(`自定义扩展属性键重复：${key}`);
		} else {
			seenKeys.add(lowerKey);
		}
		const label = trimToNull(item?.label);
		if (label && label.length > MAX_LABEL_LENGTH) {
			issues.push(`自定义扩展属性 [${key}] 名称长度不能超过 ${MAX_LABEL_LENGTH} 个字符`);
		}
		const description = trimToNull(item?.description);
		if (description && description.length > MAX_DESCRIPTION_LENGTH) {
			issues.push(`自定义扩展属性 [${key}] 说明长度不能超过 ${MAX_DESCRIPTION_LENGTH} 个字符`);
		}
		const dataType = String(item?.dataType || "STRING")
			.trim()
			.toUpperCase();
		if (!CUSTOM_ATTRIBUTE_TYPES.includes(dataType as IndicatorCustomAttributeType)) {
			issues.push(`自定义扩展属性 [${key}] 数据类型无效`);
			continue;
		}
		const value = trimToNull(item?.value);
		if (value && value.length > MAX_VALUE_LENGTH) {
			issues.push(`自定义扩展属性 [${key}] 属性值长度不能超过 ${MAX_VALUE_LENGTH} 个字符`);
		}
		if (item?.required && !value) {
			issues.push(`自定义扩展属性 [${key}] 为必填项，属性值不能为空`);
			continue;
		}
		if (!value) continue;
		if (dataType === "NUMBER") {
			if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(value) || !Number.isFinite(Number(value))) {
				issues.push(`自定义扩展属性 [${key}] 必须为合法数值`);
			}
		} else if (dataType === "BOOLEAN") {
			if (!["true", "false"].includes(value.toLowerCase())) {
				issues.push(`自定义扩展属性 [${key}] 必须为布尔值（true/false）`);
			}
		} else if (dataType === "DATE") {
			if (!ISO_DATE_RE.test(value) || Number.isNaN(Date.parse(value))) {
				issues.push(`自定义扩展属性 [${key}] 必须为合法日期（如 YYYY-MM-DD）`);
			}
		} else if (dataType === "ENUM") {
			const options = cleanEnumOptions(item?.enumOptions);
			if (options && options.length > 0 && !options.includes(value)) {
				issues.push(`自定义扩展属性 [${key}] 的值不在枚举可选范围内`);
			}
		}
	}
	return issues;
}

export function IndicatorCustomAttributesFields({
	values,
	onChange,
}: {
	values: { customAttributes?: IndicatorCustomAttribute[] | null };
	onChange: (nextCustomAttributes: IndicatorCustomAttribute[]) => void;
}) {
	const items = Array.isArray(values.customAttributes) ? values.customAttributes : [];

	const updateRow = (index: number, patch: Partial<IndicatorCustomAttribute>) => {
		onChange(items.map((item, i) => (i === index ? { ...item, ...patch } : item)));
	};

	const removeRow = (index: number) => {
		onChange(items.filter((_, i) => i !== index));
	};

	const addRow = () => {
		onChange([
			...items,
			{
				key: "",
				label: "",
				dataType: "STRING",
				value: "",
				required: false,
				description: "",
			},
		]);
	};

	return (
		<section className="dmx-metric-section dmx-custom-attributes" aria-label="自定义扩展属性">
			<h3>自定义扩展属性</h3>
			<p className="dmx-capability-note">
				按业务需求动态配置扩展元数据属性（支持文本、数值、布尔、日期、枚举类型），随指标版本快照同步保存与回滚。
			</p>
			{items.length ? (
				<div className="dmx-custom-attr-list">
					{items.map((item, index) => {
						const dataType = (item.dataType || "STRING") as IndicatorCustomAttributeType;
						const rawEnumOptions = Array.isArray(item.enumOptions) ? item.enumOptions : [];
						const selectableEnumOptions = Array.from(
							new Set(rawEnumOptions.map((option) => option.trim()).filter(Boolean)),
						);
						return (
							<div key={index} className="dmx-custom-attr-row">
								<div className="dmx-custom-attr-grid">
									<label>
										<span className="required">属性键</span>
										<input
											aria-label="属性键"
											maxLength={MAX_KEY_LENGTH}
											onChange={(event) => updateRow(index, { key: event.target.value })}
											placeholder="例如 sla_tier"
											value={item.key || ""}
										/>
									</label>
									<label>
										<span>属性名称</span>
										<input
											aria-label="属性名称"
											maxLength={MAX_LABEL_LENGTH}
											onChange={(event) => updateRow(index, { label: event.target.value })}
											placeholder="例如 SLA等级"
											value={item.label || ""}
										/>
									</label>
									<label>
										<span>数据类型</span>
										<select
											aria-label="数据类型"
											onChange={(event) => {
												const nextType = event.target.value as IndicatorCustomAttributeType;
												updateRow(index, {
													dataType: nextType,
													value: nextType === dataType ? item.value : "",
													enumOptions: nextType === "ENUM" ? rawEnumOptions : null,
												});
											}}
											value={dataType}
										>
											{CUSTOM_ATTRIBUTE_TYPES.map((type) => (
												<option key={type} value={type}>
													{CUSTOM_ATTRIBUTE_TYPE_LABELS[type]}
												</option>
											))}
										</select>
									</label>
									<label className="dmx-custom-attr-checkbox">
										<input
											aria-label="是否必填"
											checked={Boolean(item.required)}
											onChange={(event) => updateRow(index, { required: event.target.checked })}
											type="checkbox"
										/>
										<span>必填</span>
									</label>
									<label>
										<span className={item.required ? "required" : ""}>属性值</span>
										{dataType === "BOOLEAN" ? (
											<select
												aria-label="属性值"
												onChange={(event) => updateRow(index, { value: event.target.value })}
												value={String(item.value || "")}
											>
												<option value="">请选择</option>
												<option value="true">是 (true)</option>
												<option value="false">否 (false)</option>
											</select>
										) : dataType === "DATE" ? (
											<input
												aria-label="属性值"
												onChange={(event) => updateRow(index, { value: event.target.value })}
												type="date"
												value={String(item.value || "")}
											/>
										) : dataType === "NUMBER" ? (
											<input
												aria-label="属性值"
												onChange={(event) => updateRow(index, { value: event.target.value })}
												placeholder="请输入数值"
												step="any"
												type="number"
												value={String(item.value || "")}
											/>
										) : dataType === "ENUM" && selectableEnumOptions.length > 0 ? (
											<select
												aria-label="属性值"
												onChange={(event) => updateRow(index, { value: event.target.value })}
												value={String(item.value || "")}
											>
												<option value="">请选择枚举值</option>
												{selectableEnumOptions.map((option) => (
													<option key={option} value={option}>
														{option}
													</option>
												))}
												{item.value && !selectableEnumOptions.includes(item.value) ? (
													<option value={item.value}>{item.value}</option>
												) : null}
											</select>
										) : (
											<input
												aria-label="属性值"
												maxLength={MAX_VALUE_LENGTH}
												onChange={(event) => updateRow(index, { value: event.target.value })}
												placeholder={dataType === "ENUM" ? "请输入枚举值" : "请输入属性值"}
												type="text"
												value={String(item.value || "")}
											/>
										)}
									</label>
									<label>
										<span>说明</span>
										<input
											aria-label="说明"
											maxLength={MAX_DESCRIPTION_LENGTH}
											onChange={(event) => updateRow(index, { description: event.target.value })}
											placeholder="属性业务说明（选填）"
											value={item.description || ""}
										/>
									</label>
									{dataType === "ENUM" ? (
										<label className="dmx-custom-attr-enum-options">
											<span>枚举选项</span>
											<input
												aria-label="枚举选项"
												onChange={(event) =>
													updateRow(index, {
														enumOptions: event.target.value ? event.target.value.split(",") : [],
													})
												}
												placeholder="多个选项用英文逗号分隔，如 P0,P1,P2"
												value={rawEnumOptions.join(",")}
											/>
										</label>
									) : null}
								</div>
								<button
									className="dmx-custom-attr-remove"
									onClick={() => removeRow(index)}
									type="button"
								>
									删除属性
								</button>
							</div>
						);
					})}
				</div>
			) : (
				<p className="dmx-custom-attr-empty">暂未配置自定义扩展属性。</p>
			)}
			<button
				className="dmx-custom-attr-add"
				disabled={items.length >= MAX_CUSTOM_ATTRIBUTES}
				onClick={addRow}
				type="button"
			>
				添加自定义属性
			</button>
		</section>
	);
}

const formatAttributeValue = (item: IndicatorCustomAttribute): string => {
	const value = trimToNull(item.value);
	if (!value) return "—";
	if (item.dataType === "BOOLEAN") {
		if (value.toLowerCase() === "true") return "是 (true)";
		if (value.toLowerCase() === "false") return "否 (false)";
	}
	return value;
};

export function IndicatorCustomAttributesDetail({
	attributes,
}: {
	attributes?: readonly IndicatorCustomAttribute[] | null;
}) {
	if (!attributes || !attributes.length) return null;
	return (
		<section className="dmx-metric-section dmx-custom-attributes-detail" aria-label="自定义扩展属性明细">
			<h3>自定义扩展属性明细（{attributes.length}）</h3>
			<div className="dmx-custom-attr-table-wrap">
				<table className="dmx-custom-attr-table">
					<thead>
						<tr>
							<th>属性键</th>
							<th>属性名称</th>
							<th>数据类型</th>
							<th>是否必填</th>
							<th>属性值</th>
							<th>说明</th>
						</tr>
					</thead>
					<tbody>
						{attributes.map((item) => (
							<tr key={item.key}>
								<td>
									<code>{item.key}</code>
								</td>
								<td>{item.label || "—"}</td>
								<td>{CUSTOM_ATTRIBUTE_TYPE_LABELS[item.dataType] || item.dataType}</td>
								<td>{item.required ? "是" : "否"}</td>
								<td>{formatAttributeValue(item)}</td>
								<td>{item.description || "—"}</td>
							</tr>
						))}
					</tbody>
				</table>
			</div>
		</section>
	);
}
