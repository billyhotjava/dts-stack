export const FIELD_COLUMN_LABELS: Record<string, string> = {
	seq: "序号",
	name: "字段名称",
	dataType: "数据类型",
	displayName: "字段显示名",
	primaryKey: "主键",
	nullable: "非空",
	dimensionAttributeCode: "维度属性编码",
	role: "字段作用",
	allowNull: "允许为空",
	standard: "字段标准",
	securityLevel: "字段密级",
	sourceFieldRef: "来源字段",
	rawType: "原始物理类型",
	lengthPrecision: "长度 / 精度",
	generationDefault: "生成方式 / 默认值",
	referenceCode: "参考码表版本",
	redundancy: "冗余来源",
	actions: "操作",
};
export type FieldColumnPreferences = { visible: string[]; order: string[] };
export function availableFieldColumns(dimension: boolean): string[] {
	return [
		"seq",
		"name",
		"dataType",
		"displayName",
		...(dimension ? ["primaryKey", "nullable", "dimensionAttributeCode"] : ["role", "allowNull"]),
		"standard",
		"securityLevel",
		"sourceFieldRef",
		"rawType",
		"lengthPrecision",
		"generationDefault",
		"referenceCode",
		"redundancy",
		"actions",
	];
}
export function defaultFieldColumns(dimension: boolean): FieldColumnPreferences {
	const available = availableFieldColumns(dimension);
	return {
		visible: [
			"seq",
			"name",
			"dataType",
			"displayName",
			...(dimension ? ["primaryKey", "nullable", "dimensionAttributeCode"] : ["role", "allowNull"]),
			"actions",
		],
		order: available,
	};
}
export function normalizeFieldColumnPreferences(raw: unknown, dimension: boolean): FieldColumnPreferences {
	const fallback = defaultFieldColumns(dimension),
		available = availableFieldColumns(dimension);
	if (!raw || typeof raw !== "object") return fallback;
	const value = raw as Partial<FieldColumnPreferences>;
	if (!Array.isArray(value.visible) || !Array.isArray(value.order)) return fallback;
	const valid = (items: unknown[]) =>
		Array.from(new Set(items.filter((v): v is string => typeof v === "string" && available.includes(v))));
	return {
		visible: Array.from(new Set(["name", ...valid(value.visible)])),
		order: Array.from(new Set([...valid(value.order), ...available])),
	};
}
export function moveFieldColumn(
	preferences: FieldColumnPreferences,
	key: string,
	offset: number,
): FieldColumnPreferences {
	const index = preferences.order.indexOf(key),
		target = index + offset;
	if (index < 0 || target < 0 || target >= preferences.order.length) return preferences;
	const order = [...preferences.order];
	[order[index], order[target]] = [order[target], order[index]];
	return { ...preferences, order };
}
