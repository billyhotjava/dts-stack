import { beforeEach, expect, it, vi } from "vitest";

const post = vi.hoisted(() => vi.fn());
vi.mock("@/api/apiClient", () => ({ default: { post } }));

import { approveReleaseCandidateReview } from "./modelSpecApi";

beforeEach(() => post.mockReset());

it("pins ordinary approval's optional exclusions to the same candidate version and request key", async () => {
	await approveReleaseCandidateReview("plan", { id: "candidate", version: 4 }, "request-key", "确认范围", ["excluded"]);
	expect(post).toHaveBeenCalledWith(
		expect.objectContaining({
			url: "/modeling/plans/plan/release-candidates/candidate/reviews/approve",
			headers: expect.objectContaining({ "Idempotency-Key": "request-key" }),
			data: { reason: "确认范围", excludedModelIds: ["excluded"] },
		}),
	);
});

it("keeps existing four-argument approvals valid", async () => {
	await approveReleaseCandidateReview("plan", { id: "candidate", version: 4 }, "request-key", "确认范围");
	expect(post.mock.calls[0][0].data).toEqual({ reason: "确认范围" });
});
