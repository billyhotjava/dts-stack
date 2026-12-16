import { describe, expect, it } from "vitest";
import { describeAssetContractError } from "./assetContractError";

const httpError = (status: number, detail: string) => ({ response: { status, data: { detail } } });

describe("describeAssetContractError (S10DC-169)", () => {
	it("explains that an unclassified intake asset needs classification first", () => {
		const result = describeAssetContractError(
			httpError(403, '403 FORBIDDEN "ASSET_CONTRACT_PENDING_CLASSIFICATION: 资产尚未完成定级"'),
		);
		expect(result.kind).toBe("PENDING_CLASSIFICATION");
		expect(result.message).toContain("尚未初始化");
	});

	it("separates a missing asset from a masked permission denial", () => {
		expect(describeAssetContractError(httpError(404, '404 NOT_FOUND "资产不存在"')).kind).toBe("NOT_FOUND");
		expect(describeAssetContractError(httpError(404, '404 NOT_FOUND "资产不存在或无权访问"')).kind).toBe("FORBIDDEN");
		expect(describeAssetContractError(httpError(403, "Forbidden")).kind).toBe("FORBIDDEN");
	});

	it("falls back to a retryable failure for network and server errors", () => {
		expect(describeAssetContractError(new Error("Network Error")).kind).toBe("FAILED");
		expect(describeAssetContractError(httpError(500, "boom")).kind).toBe("FAILED");
	});
});
