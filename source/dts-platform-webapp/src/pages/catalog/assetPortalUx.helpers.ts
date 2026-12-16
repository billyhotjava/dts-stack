import {
	GOVERNANCE_STATUS_DICT,
	governanceGapLabel,
	LIFECYCLE_STATUS_DICT,
	resolveEnumLabel,
} from "./assets/assetEnumLabels";

export type AssetReadinessInput = {
	classification?: string | null;
	domain?: string | null;
	domainId?: string | null;
	owner?: string | null;
	ownerDept?: string | null;
	lifecycleStatus?: string | null;
	governanceStatus?: string | null;
	matchStatus?: string | null;
	metadataSource?: string | null;
	legacyDatasetId?: string | null;
};

export type AssetReadinessState = "READY" | "WARNING" | "BLOCKED" | "FALLBACK";

export type AssetReadiness = {
	state: AssetReadinessState;
	label: string;
	color: string;
	reasons: string[];
};

const normalize = (value?: string | null) =>
	String(value || "")
		.trim()
		.toUpperCase();

// 失效生命周期取值。历史代码比较的 "DISABLED" 属治理状态而非生命周期，
// 且 "STALE" 不在 CatalogAssetLifecycleStatus 中，两者均不可达。
// 导出供 DatasetsPage / AssetDetailPage 等页面共享，避免各处重复字面量。
export const STALE_LIFECYCLE_STATUSES = new Set(["DEPRECATED", "ARCHIVED", "BLOCKED"]);

export function resolveAssetReadiness(asset: AssetReadinessInput): AssetReadiness {
	const classification = normalize(asset.classification);
	const lifecycleStatus = normalize(asset.lifecycleStatus);
	const governanceStatus = normalize(asset.governanceStatus);
	const matchStatus = normalize(asset.matchStatus);
	const metadataSource = normalize(asset.metadataSource);
	const reasons: string[] = [];

	if (!classification) reasons.push("资产访问策略尚未初始化");
	if (!asset.domain && !asset.domainId) reasons.push("缺少业务归属数据域");
	if (!asset.ownerDept && !asset.owner) reasons.push("缺少归属部门");

	if (STALE_LIFECYCLE_STATUSES.has(lifecycleStatus)) {
		return {
			state: "BLOCKED",
			label: "已失效",
			color: "red",
			reasons: ["资产生命周期已失效", ...reasons],
		};
	}

	if (governanceStatus === "PENDING_GOVERNANCE" || reasons.length > 0) {
		return {
			state: "BLOCKED",
			label: "治理阻断",
			color: "red",
			reasons,
		};
	}

	if (matchStatus && matchStatus !== "MATCHED" && matchStatus !== "DTS_NATIVE") {
		return {
			state: "WARNING",
			label: "待确认",
			color: "gold",
			reasons: ["资产映射需要人工确认"],
		};
	}

	if (metadataSource && metadataSource !== "DTS-CATALOG" && !asset.legacyDatasetId) {
		return {
			state: "FALLBACK",
			label: "主目录缓存",
			color: "blue",
			reasons: ["仅有主目录缓存，尚未沉淀为 DTS 治理资产"],
		};
	}

	return {
		state: "READY",
		label: "可引用",
		color: "green",
		reasons: [],
	};
}

/**
 * 资产合同不可引用（consumable=false）时给出中文原因（S10DC-172）。
 * 后端判定 consumable = 已启用 && 生命周期为 ACTIVE && 无治理缺口，
 * 因此"已治理但不可引用"只可能来自生命周期未生效或资产停用，需要明确说出来。
 */
export function resolveContractBlockingReasons(
	contract:
		| { missingGovernanceFields?: unknown; consumable?: unknown; lifecycleStatus?: unknown; governanceStatus?: unknown }
		| null
		| undefined,
	fallbackLifecycleStatus?: string | null,
): string[] {
	if (!contract) return [];
	const missing = Array.isArray(contract.missingGovernanceFields) ? contract.missingGovernanceFields : [];
	const reasons = Array.from(new Set(missing.map(governanceGapLabel)));
	if (reasons.length || contract.consumable !== false) return reasons;
	if (normalize(String(contract.governanceStatus ?? "")) === "DISABLED") return ["资产已停用，启用后才可被引用"];
	const lifecycle = normalize(String(contract.lifecycleStatus ?? fallbackLifecycleStatus ?? ""));
	if (lifecycle !== "ACTIVE") {
		const label = resolveEnumLabel(LIFECYCLE_STATUS_DICT, lifecycle, "未设置");
		return [`生命周期为“${label}”，需在生命周期管理中激活为“生效”后才可被引用`];
	}
	return [];
}

/** 治理状态编码 → 中文；空值返回 fallback。 */
export const governanceStatusText = (value?: string | null, fallback = "-") =>
	resolveEnumLabel(GOVERNANCE_STATUS_DICT, value, fallback);

export function buildAssetGrantUrl(asset: { assetType?: string | null; assetId?: string | null }) {
	const params = new URLSearchParams();
	params.set("action", "new");
	params.set("assetType", asset.assetType || "TABLE");
	if (asset.assetId) params.set("assetId", asset.assetId);
	return `/security/dataset-access-approval?${params.toString()}`;
}
