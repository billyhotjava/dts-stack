import assert from "node:assert/strict";
import test from "node:test";
import {
	buildIssueUpdatePayload,
	findRunIssue,
	isIssueAssigneeOrOwner,
	resolveClaimAssignee,
	runNeedsDisposition,
} from "./runIssueDisposition.ts";

test("finds only a QUALITY_RUN issue linked to the current run", () => {
	const issue = findRunIssue(
		[
			{ id: "1", sourceType: "QUALITY_RULE", sourceId: "run-7" },
			{ id: "2", sourceType: "QUALITY_RUN", sourceId: "run-7" },
		],
		"run-7",
	);
	assert.equal(issue?.id, "2");
});

test("healthy terminal runs do not require issue disposition", () => {
	assert.equal(runNeedsDisposition("PASSED"), false);
	assert.equal(runNeedsDisposition("SUCCESS"), false);
	assert.equal(runNeedsDisposition("SKIPPED"), false);
	assert.equal(runNeedsDisposition("QUEUED"), false);
	assert.equal(runNeedsDisposition("RUNNING"), false);
	assert.equal(runNeedsDisposition("FAILED"), true);
});

test("issue status updates preserve mutable metadata fields and omit immutable source identity", () => {
	const payload = buildIssueUpdatePayload(
		{
			id: "issue-1",
			sourceType: "QUALITY_RUN",
			sourceId: "run-7",
			datasetId: "dataset-3",
			title: "质量失败",
			status: "OPEN",
			severity: "HIGH",
			priority: "HIGH",
			dataLevel: "DATA_INTERNAL",
		},
		{ status: "IN_PROGRESS", assignedTo: "operator" },
	);
	assert.equal(payload.datasetId, "dataset-3");
	assert.equal(payload.title, "质量失败");
	assert.equal(payload.status, "IN_PROGRESS");
	assert.equal(payload.assignedTo, "operator");
	assert.equal("sourceId" in payload, false);
});

test("matches non-maintainer assignee, owner, or creator case-insensitively across user identifiers", () => {
	assert.equal(
		isIssueAssigneeOrOwner({ assignedTo: "Alice", owner: "bob", createdBy: "system" }, { username: "  alice " }),
		true,
	);
	assert.equal(
		isIssueAssigneeOrOwner({ assignedTo: undefined, owner: "carol@corp.com" }, { email: "CAROL@CORP.COM" }),
		true,
	);
	assert.equal(
		isIssueAssigneeOrOwner({ createdBy: "dave_login" }, { preferred_username: "DAVE_LOGIN" }),
		true,
	);
	assert.equal(
		isIssueAssigneeOrOwner({ owner: "Zhang San" }, { name: "zhang san" }),
		true,
	);
	assert.equal(
		isIssueAssigneeOrOwner({ assignedTo: "alice", owner: "bob", createdBy: "carol" }, { username: "mallory" }),
		false,
	);
});

test("resolveClaimAssignee supports non-maintainer self-claim on unassigned issues without reassigning others", () => {
	assert.equal(resolveClaimAssignee({ assignedTo: undefined }, { username: "alice" }, false), "alice");
	assert.equal(resolveClaimAssignee({ assignedTo: "  " }, { preferred_username: "bob" }, false), "bob");
	assert.equal(resolveClaimAssignee({ assignedTo: "bob" }, { username: "alice" }, false), "bob");
	assert.equal(resolveClaimAssignee({ assignedTo: "bob" }, { username: "admin" }, true), "admin");
});
