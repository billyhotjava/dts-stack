import { expect, it } from "vitest";
import type { ReleaseCandidateWorkbench } from "@/api/modelSpecApi";
import { resolveMaterializationBuildAction } from "./modelReleaseCandidateScope";

const failed = (code: string, allowedActions: string[]) =>
	({
		candidate: { id: "candidate", status: "BUILD_FAILED" },
		primaryBlocker: { code, message: "" },
		allowedActions,
	}) as unknown as ReleaseCandidateWorkbench;

it("replaces a candidate whose own SQL was rejected instead of retrying it", () => {
	expect(
		resolveMaterializationBuildAction(
			failed("MODEL_RELEASE_CANDIDATE_MODEL_CHANGE_REQUIRED", ["CANCEL_CANDIDATE"]),
			true,
			true,
		),
	).toBe("CANCEL_AND_CREATE");
});

it("keeps retry for other build failures and offers nothing when only cancel remains", () => {
	expect(
		resolveMaterializationBuildAction(
			failed("MODEL_RELEASE_CANDIDATE_BUILD_FAILED", ["RETRY_BUILD", "CANCEL_CANDIDATE"]),
			true,
			true,
		),
	).toBe("RETRY_BUILD");
	expect(resolveMaterializationBuildAction(failed("OTHER", ["CANCEL_CANDIDATE"]), true, true)).toBeNull();
});
