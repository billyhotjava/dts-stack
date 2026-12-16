import { describe, expect, it } from "vitest";

import {
	buildAssetGrantUrl,
	governanceStatusText,
	resolveAssetReadiness,
	resolveContractBlockingReasons,
} from "./assetPortalUx.helpers";
import { ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS, assetWarehouseLayerLabel } from "./assets/assetWarehouseLayers";

describe("assetPortalUx helpers", () => {
	it("marks assets without required governance fields as blocked", () => {
		const readiness = resolveAssetReadiness({
			classification: "",
			domainId: undefined,
			ownerDept: "",
			governanceStatus: "PENDING_GOVERNANCE",
		});

		expect(readiness.state).toBe("BLOCKED");
		expect(readiness.reasons).toContain("资产访问策略尚未初始化");
		expect(readiness.reasons).toContain("缺少业务归属数据域");
		expect(readiness.reasons).toContain("缺少归属部门");
	});

	it("keeps OpenMetadata-only assets visible as fallback instead of ready", () => {
		const readiness = resolveAssetReadiness({
			classification: "INTERNAL",
			domainId: "domain-1",
			ownerDept: "D001",
			governanceStatus: "GOVERNED",
			matchStatus: "MATCHED",
			metadataSource: "openmetadata-cache",
		});

		expect(readiness.state).toBe("FALLBACK");
		expect(readiness.reasons).toContain("仅有主目录缓存，尚未沉淀为 DTS 治理资产");
	});

	it("treats DTS-native assets as resolved without an OpenMetadata mapping", () => {
		const readiness = resolveAssetReadiness({
			classification: "INTERNAL",
			domainId: "domain-1",
			ownerDept: "D001",
			governanceStatus: "GOVERNED",
			matchStatus: "DTS_NATIVE",
			metadataSource: "dts-catalog",
		});

		expect(readiness).toEqual({ state: "READY", label: "可引用", color: "green", reasons: [] });
	});

	it("builds an asset grant URL that deep-links into the new-request flow", () => {
		expect(buildAssetGrantUrl({ assetType: "TABLE", assetId: "dwd.project/detail" })).toBe(
			"/security/dataset-access-approval?action=new&assetType=TABLE&assetId=dwd.project%2Fdetail",
		);
	});
});

describe("失效生命周期判定", () => {
	it.each(["DEPRECATED", "ARCHIVED", "BLOCKED"])("%s 判为阻断态", (status) => {
		const readiness = resolveAssetReadiness({
			classification: "INTERNAL",
			domainId: "d1",
			ownerDept: "dept",
			lifecycleStatus: status,
			governanceStatus: "GOVERNED",
			matchStatus: "MATCHED",
		});
		expect(readiness.state).toBe("BLOCKED");
	});

	it("不再比较不可达的 DISABLED 生命周期值", () => {
		const readiness = resolveAssetReadiness({
			classification: "INTERNAL",
			domainId: "d1",
			ownerDept: "dept",
			lifecycleStatus: "DISABLED",
			governanceStatus: "GOVERNED",
			matchStatus: "MATCHED",
		});
		expect(readiness.state).toBe("READY");
	});

	it("translates contract governance gaps instead of showing field keys (S10DC-172)", () => {
		expect(
			resolveContractBlockingReasons({ missingGovernanceFields: ["warehouseLayer", "domain", "owner", "ownerDept"] }),
		).toEqual(["缺少仓库分层", "缺少业务归属数据域", "缺少归属部门或负责人"]);
		expect(resolveContractBlockingReasons({ missingGovernanceFields: ["somethingNew"] })).toEqual([
			"未知（SOMETHINGNEW）",
		]);
	});

	it("explains why a governed asset is still not referable (S10DC-172)", () => {
		expect(
			resolveContractBlockingReasons({
				missingGovernanceFields: [],
				consumable: false,
				governanceStatus: "GOVERNED",
				lifecycleStatus: "PENDING_GOVERNANCE",
			}),
		).toEqual(["生命周期为“待治理”，需在生命周期管理中激活为“生效”后才可被引用"]);
		expect(
			resolveContractBlockingReasons({ missingGovernanceFields: [], consumable: false, governanceStatus: "DISABLED" }),
		).toEqual(["资产已停用，启用后才可被引用"]);
		expect(resolveContractBlockingReasons({ missingGovernanceFields: [], consumable: true })).toEqual([]);
		expect(governanceStatusText("PENDING_DOMAIN")).toBe("待归域");
		expect(governanceStatusText("GOVERNED")).toBe("已治理");
	});

	it("maps asset warehouse layers onto the planning layer vocabulary (S10DC-172)", () => {
		expect(assetWarehouseLayerLabel("dwd")).toBe("明细层 · DWD");
		expect(assetWarehouseLayerLabel("ODS_RAW")).toBe("贴源层 · ODS_RAW");
		expect(assetWarehouseLayerLabel("")).toBe("-");
		const ods = ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS.find((option) => option.value === "ODS");
		expect(ods?.label).toBe("贴源层 · ODS（数仓规划：ODS_RAW / ODS_STANDARDIZED）");
		const dim = ASSET_WAREHOUSE_LAYER_SELECT_OPTIONS.find((option) => option.value === "DIM");
		expect(dim?.label).toContain("数仓规划：DWD");
	});
});
