import { expect, it, vi } from "vitest";

const { post } = vi.hoisted(() => ({ post: vi.fn() }));
vi.mock("./apiClient", () => ({ default: { post } }));

import { startReleaseProgressBuild } from "./modelReleaseProgressApi";

it("posts the selected scope and intent to the coordinated build endpoint", async () => {
	const result = { started: false, structureBuild: null, progress: { summary: "试算中 2 个" } };
	post.mockResolvedValue(result);
	const scope = {
		environment: "dev",
		modelSpecIds: ["ods", "dim", "dwd"],
		expectedVersions: ["ods", "dim", "dwd"].map((modelSpecId) => ({
			modelSpecId,
			revision: 1,
			implementationRevision: 1,
		})),
		strategy: "WITH_MISSING_UPSTREAMS" as const,
	};

	expect(await startReleaseProgressBuild("plan /1", "intent-1", scope)).toBe(result);
	expect(post).toHaveBeenCalledWith({
		url: "/modeling/plans/plan%20%2F1/release-candidates/progress/build",
		headers: { "Idempotency-Key": "intent-1" },
		data: scope,
		timeout: 120000,
		_skipErrorToast: true,
	});
});
