// Extracted from source/dts-platform-webapp/src/pages/data-modeling/prototype/fieldColumnPreferences.ts; SHA-256 e8d3e01be35b03921206070f1d7cc67b1630c857391a18558f91aaebf332b3bf
(function(){
const FIELD_COLUMN_LABELS = {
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
    actions: "操作"
};
function availableFieldColumns(dimension) {
    return [
        "seq",
        "name",
        "dataType",
        "displayName",
        ...dimension ? [
            "primaryKey",
            "nullable",
            "dimensionAttributeCode"
        ] : [
            "role",
            "allowNull"
        ],
        "standard",
        "securityLevel",
        "sourceFieldRef",
        "rawType",
        "lengthPrecision",
        "generationDefault",
        "referenceCode",
        "redundancy",
        "actions"
    ];
}
function defaultFieldColumns(dimension) {
    const available = availableFieldColumns(dimension);
    return {
        visible: [
            "seq",
            "name",
            "dataType",
            "displayName",
            ...dimension ? [
                "primaryKey",
                "nullable",
                "dimensionAttributeCode"
            ] : [
                "role",
                "allowNull"
            ],
            "actions"
        ],
        order: available
    };
}
function normalizeFieldColumnPreferences(raw, dimension) {
    const fallback = defaultFieldColumns(dimension), available = availableFieldColumns(dimension);
    if (!raw || typeof raw !== "object") return fallback;
    const value = raw;
    if (!Array.isArray(value.visible) || !Array.isArray(value.order)) return fallback;
    const valid = (items)=>Array.from(new Set(items.filter((v)=>typeof v === "string" && available.includes(v))));
    return {
        visible: Array.from(new Set([
            "name",
            ...valid(value.visible)
        ])),
        order: Array.from(new Set([
            ...valid(value.order),
            ...available
        ]))
    };
}
function moveFieldColumn(preferences, key, offset) {
    const index = preferences.order.indexOf(key), target = index + offset;
    if (index < 0 || target < 0 || target >= preferences.order.length) return preferences;
    const order = [
        ...preferences.order
    ];
    [order[index], order[target]] = [
        order[target],
        order[index]
    ];
    return {
        ...preferences,
        order
    };
}

window.DTS_FIELD_RULES={FIELD_COLUMN_LABELS:FIELD_COLUMN_LABELS,availableFieldColumns:availableFieldColumns,defaultFieldColumns:defaultFieldColumns,normalizeFieldColumnPreferences:normalizeFieldColumnPreferences,moveFieldColumn:moveFieldColumn};
}());
