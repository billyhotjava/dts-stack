// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelStructureChangePlan } from "@/api/modelStructureChangePlanApi";

const api = vi.hoisted(() => ({ confirm: vi.fn() }));
vi.mock("@/api/modelStructureChangePlanApi", () => ({ confirmModelStructureOwnership: api.confirm }));
import { ModelStructureOwnershipAction } from "./ModelStructureOwnershipAction";

let root: Root;
let container: HTMLDivElement;
let confirmed: ReturnType<typeof vi.fn>;
const request = {
	environment: "prod",
	executionTargetKey: "warehouse",
	selections: [{ publicationId: "publication-2", implementationRevision: 3, implementationChecksum: "b".repeat(64) }],
};
function plan(expiresAt = new Date(Date.now() + 300000).toISOString()): ModelStructureChangePlan {
	return {
		schemaVersion: 1,
		planId: "plan-1",
		environment: "prod",
		executionTargetKey: "warehouse",
		checksum: "a".repeat(64),
		observedAt: new Date().toISOString(),
		expiresAt,
		metadataOnly: true,
		entries: [
			{
				publicationId: "publication-2",
				definition: { modelSpecId: "model-1", revision: 2, checksum: "c".repeat(64) },
				implementationRevision: 3,
				implementationChecksum: "b".repeat(64),
				ddlOwner: "MODEL_DEPLOYED",
				target: {
					physicalTargetKey: "physical-key",
					assetType: "DATASET",
					assetKey: "asset-key",
					dataSourceId: "source-1",
					databaseName: "warehouse",
					schemaName: "dwd",
					identifier: "payments",
					objectId: 42,
				},
				expectedFingerprint: "d".repeat(64),
				action: "REVIEW_OWNERSHIP",
				changes: [],
				reasons: [],
				migration: null,
				observedAt: new Date().toISOString(),
				sourceObservationId: "observation-1",
				ownershipConfirmationId: null,
				canConfirmOwnership: true,
				retainedJobs: [],
			},
		],
	};
}
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	confirmed = vi.fn();
	api.confirm.mockResolvedValue({ confirmationId: "confirmation-1", modelSpecId: "model-1", replayed: false });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.clearAllMocks();
});
async function mount(value = plan()) {
	await act(async () =>
		root.render(
			<ModelStructureOwnershipAction plan={value} entry={value.entries[0]} request={request} onConfirmed={confirmed} />,
		),
	);
}
async function reason(value: string) {
	const field = container.querySelector("textarea") as HTMLTextAreaElement;
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(field, value);
		field.dispatchEvent(new Event("input", { bubbles: true }));
		field.dispatchEvent(new Event("change", { bubbles: true }));
	});
}
const button = () => container.querySelector("button") as HTMLButtonElement;
async function acknowledge() {
	await act(async () => (container.querySelector('input[type="checkbox"]') as HTMLInputElement).click());
}

it("requires both a review reason and an explicit ownership acknowledgement", async () => {
	await mount();
	expect(button().disabled).toBe(true);
	await reason("已核对数据源、实表及维护责任");
	expect(button().disabled).toBe(true);
	await acknowledge();
	expect(button().disabled).toBe(false);
	expect(api.confirm).not.toHaveBeenCalled();
	await act(async () => button().click());
	expect(api.confirm).toHaveBeenCalledWith(
		"plan-1",
		expect.objectContaining({
			modelSpecId: "model-1",
			preview: request,
			expectedPlanChecksum: "a".repeat(64),
			ownershipConfirmed: true,
		}),
	);
	expect(confirmed).toHaveBeenCalledWith("confirmation-1");
});
it("reuses the same command identity after a lost response but creates another identity for changed evidence", async () => {
	await mount();
	await reason("已核对本模型实际表及维护责任");
	await acknowledge();
	api.confirm.mockRejectedValueOnce(new Error("连接中断"));
	await act(async () => button().click());
	expect(confirmed).not.toHaveBeenCalled();
	await act(async () => button().click());
	expect(api.confirm.mock.calls[0]).toEqual(api.confirm.mock.calls[1]);
	await reason("补充核对原数据库与历史观测记录");
	await act(async () => button().click());
	expect(api.confirm.mock.calls[2][1].idempotencyKey).not.toBe(api.confirm.mock.calls[1][1].idempotencyKey);
});
it("requires a new preview when the reviewed plan has expired", async () => {
	await mount(plan(new Date(Date.now() - 1000).toISOString()));
	await reason("已核对实际目标和维护责任");
	await acknowledge();
	await act(async () => button().click());
	expect(api.confirm).not.toHaveBeenCalled();
	expect(confirmed).not.toHaveBeenCalled();
	expect(container.textContent).toContain("计划已过期");
});
