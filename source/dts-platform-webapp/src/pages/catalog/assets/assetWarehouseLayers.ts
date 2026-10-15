/**
 * 资产治理"仓库分层"与数仓规划"数仓分层"的对照（S10DC-172）。
 *
 * 资产目录沿用 SOURCE/ODS/STG/DWD/DIM/DWS/ADS 粗粒度分层编码（后端 catalog 资产与血缘均以此存储），
 * 数仓规划使用 ODS_RAW/ODS_STANDARDIZED/STG/DWD/DWS/ADS 系统分层编码。两套编码暂不合并，
 * 这里给出唯一的对照表，资产侧选项与展示都带上中文名和对应的数仓规划分层，避免用户面对两套词表。
 */
export type AssetWarehouseLayerOption = {
	code: string;
	label: string;
	/** 对应数仓规划（WarehouseSystemLayerCode）分层；为空表示不在数仓规划分层内 */
	planningLayers: string[];
};

export const ASSET_WAREHOUSE_LAYERS: AssetWarehouseLayerOption[] = [
	{ code: "SOURCE", label: "来源层", planningLayers: [] },
	{ code: "ODS", label: "贴源层", planningLayers: ["ODS_RAW", "ODS_STANDARDIZED"] },
	{ code: "STG", label: "技术过渡层", planningLayers: ["STG"] },
	{ code: "DWD", label: "明细层", planningLayers: ["DWD"] },
	{ code: "DIM", label: "维度层", planningLayers: ["DWD"] },
	{ code: "DWS", label: "汇总层", planningLayers: ["DWS"] },
	{ code: "ADS", label: "应用层", planningLayers: ["ADS"] },
];

const BY_CODE = new Map(ASSET_WAREHOUSE_LAYERS.map((layer) => [layer.code, layer]));
const PLANNING_ALIAS: Record<string, string> = { ODS_RAW: "ODS", ODS_STANDARDIZED: "ODS" };

const normalize = (value: unknown) =>
	String(value ?? "")
		.trim()
		.toUpperCase();

/** 资产分层编码 → 资产分层定义；兼容直接写入的数仓规划编码（ODS_RAW 等）。 */
export function resolveAssetWarehouseLayer(value: unknown): AssetWarehouseLayerOption | undefined {
	const key = normalize(value);
	return BY_CODE.get(key) ?? BY_CODE.get(PLANNING_ALIAS[key] ?? "");
}

/** 展示用："明细层 · DWD"；未收录编码原样返回，空值返回 fallback。 */
export function assetWarehouseLayerLabel(value: unknown, fallback = "-"): string {
	const key = normalize(value);
	if (!key) return fallback;
	const layer = resolveAssetWarehouseLayer(key);
	return layer ? `${layer.label} · ${key}` : key;
}

/** 下拉选项：中文名 · 编码（对应数仓规划分层）。 */
export const ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS = ASSET_WAREHOUSE_LAYERS.map((layer) => ({
	value: layer.code,
	label: layer.planningLayers.length
		? `${layer.label} · ${layer.code}（数仓规划：${layer.planningLayers.join(" / ")}）`
		: `${layer.label} · ${layer.code}（源系统对象，不入数仓规划分层）`,
}));
