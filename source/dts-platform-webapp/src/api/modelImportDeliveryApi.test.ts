import { beforeEach, describe, expect, it, vi } from "vitest";

const post = vi.hoisted(() => vi.fn());
vi.mock("@/api/apiClient", () => ({ default: { post } }));

import {
	commandImportDelivery,
	type ImportDeliveryCandidate,
	startImportDeliveryBuild,
} from "./modelImportDeliveryApi";
import type { MaterializationPlanPreview } from "./modelSpecApi";

beforeEach(() => {
	post.mockReset();
	post.mockResolvedValue({});
});
describe("import batch commands", () => {
	it("binds a reviewed subset to the candidate version and stable request key", async () => {
		const candidate = { id: "candidate", version: 7 } as ImportDeliveryCandidate;
		await commandImportDelivery("run", candidate, "APPROVE", "key", "确认范围", ["excluded"]);
		expect(post.mock.calls[0][0]).toMatchObject({
			url: "/modeling/model-spec-imports/run/delivery/candidate/APPROVE",
			data: { expectedVersion: 7, idempotencyKey: "key", reason: "确认范围", excludedModelIds: ["excluded"] },
		});
	});
	it("starts only the confirmed dependency plan in its target environment", async () => {
		const plan = {
			environment: "uat",
			planChecksum: "checksum",
			strategy: "WITH_MISSING_UPSTREAMS",
		} as MaterializationPlanPreview;
		await startImportDeliveryBuild("run", ["model"], plan, "key", "确认构建");
		expect(post.mock.calls[0][0].data).toEqual({
			environment: "uat",
			planChecksum: "checksum",
			strategy: "WITH_MISSING_UPSTREAMS",
			modelSpecIds: ["model"],
			idempotencyKey: "key",
			reason: "确认构建",
		});
	});
});
