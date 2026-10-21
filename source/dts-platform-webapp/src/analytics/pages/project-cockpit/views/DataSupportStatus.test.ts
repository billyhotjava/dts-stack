import assert from "node:assert/strict";
import test from "node:test";
import { buildDataSupportSnapshot } from "./dataSupportView.helpers";

test("model readiness distinguishes data absence, installation, query and permission failures without exposing machine codes", () => {
	const states = [
		"READY",
		"EMPTY",
		"MODEL_NOT_INSTALLED",
		"QUERY_FAILED",
		"PERMISSION_DENIED",
		"UNRECOGNIZED_INTERNAL_CODE",
	];
	const snapshots = states.map((status) => buildDataSupportSnapshot("", { status }, null, [], [], []));
	for (let i = 0; i < states.length; i++) {
		assert.equal(snapshots[i].batchStatus, states[i]);
		assert.match(snapshots[i].batchStatusLabel, /[\u3400-\u9fff]/);
		assert.ok(!snapshots[i].batchStatusLabel.includes(states[i]));
	}
	assert.equal(new Set(snapshots.map((item) => item.batchStatusLabel)).size, states.length);
});
