import { beforeEach, describe, expect, it, vi } from "vitest";
import api from "@/api/apiClient";
import { getGovernanceControlPolicy } from "./governanceControlPolicyApi";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn() } }));

describe("governance control policy", () => {
	beforeEach(() => vi.clearAllMocks());
	it.each([true, false])("keeps the configured relaxed mode %s", async (relaxed) => {
		vi.mocked(api.get).mockResolvedValue({ relaxed });
		await expect(getGovernanceControlPolicy()).resolves.toEqual({ relaxed });
	});
	it.each([null, {}, { relaxed: "true" }])("rejects an invalid response %j", async (value) => {
		vi.mocked(api.get).mockResolvedValue(value);
		await expect(getGovernanceControlPolicy()).rejects.toThrow("治理管控配置无效");
	});
	it("propagates loading failure instead of choosing a mode", async () => {
		const failure = new Error("offline");
		vi.mocked(api.get).mockRejectedValue(failure);
		await expect(getGovernanceControlPolicy()).rejects.toBe(failure);
	});
});
