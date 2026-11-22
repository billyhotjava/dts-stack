// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

const api = vi.hoisted(() => ({
	scopes: vi.fn(),
	facts: vi.fn(),
}));

vi.mock("@/api/modelModuleFactsApi", () => ({
	getModelFactScopes: api.scopes,
	getModelModuleFacts: api.facts,
}));
vi.mock("./ModelOdsDraftEntry", () => ({ ModelOdsDraftEntry: () => null }));

import { ModelModuleFactsPanel } from "./ModelModuleFactsPanel";

const makeModel = (id: string, name: string, revision = 1) =>
	({
		id,
		planId: "plan-1",
		name,
		revision,
		checksum: `${id}-checksum-123456`,
		compatibilityMode: "CANONICAL",
		contractVersion: 2,
	}) as ModelSpecView;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	api.scopes.mockResolvedValue([{ environment: "dev", executionTargetKey: "default" }]);
	api.facts.mockImplementation(async (modelId: string) => ({
		scope: {
			environment: "dev",
			executionTargetKey: "default",
			model: { modelSpecId: modelId, revision: 1, checksum: `${modelId}-checksum-123456` },
		},
		implementation: { referenceStatus: "KNOWN", value: { reference: { revision: 2 } } },
		structure: {
			referenceStatus: "KNOWN",
			value: {
				verified: true,
				relationExists: true,
				matchesRequestedDefinition: true,
				model: { revision: 1 },
				physicalTarget: { databaseName: "warehouse", schemaName: "public", identifier: `tbl_${modelId}` },
			},
		},
		lastCommittedRun: { referenceStatus: "KNOWN", value: null },
		jobs: { referenceStatus: "KNOWN", value: { content: [], nextBeforeBindingId: null } },
		runs: { referenceStatus: "KNOWN", value: { content: [], nextBeforeRunId: null } },
		observedAt: "2026-11-22T10:00:00Z",
	}));
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

it("keeps single-model summary label without a model switcher", async () => {
	const model = makeModel("m1", "订单明细", 2);
	await act(async () => root.render(<ModelModuleFactsPanel model={model} />));

	const details = host.querySelectorAll("details");
	expect(details).toHaveLength(1);
	expect(host.querySelector("summary")?.textContent).toBe("各环节状态与版本记录");
	expect(api.scopes).not.toHaveBeenCalled();

	await act(async () => {
		details[0].open = true;
		details[0].dispatchEvent(new Event("toggle"));
	});
	expect(api.scopes).toHaveBeenCalledWith("m1");
	expect(host.querySelector('select[aria-label="查看模型"]')).toBeNull();
	expect(host.textContent).toContain("warehouse.public.tbl_m1");
});

it("merges multiple models into one disclosure with an on-demand model selector", async () => {
	const models = [makeModel("m1", "订单明细", 2), makeModel("m2", "项目付款", 3), makeModel("m3", "预算汇总", 1)];
	await act(async () => root.render(<ModelModuleFactsPanel model={models[0]} models={models} />));

	const details = host.querySelectorAll("details");
	expect(details).toHaveLength(1);
	expect(host.querySelector("summary")?.textContent).toBe("各环节状态与版本记录（共 3 个模型）");
	expect(api.scopes).not.toHaveBeenCalled();

	await act(async () => {
		details[0].open = true;
		details[0].dispatchEvent(new Event("toggle"));
	});
	expect(api.scopes).toHaveBeenCalledTimes(1);
	expect(api.scopes).toHaveBeenCalledWith("m1");
	expect(host.textContent).toContain("warehouse.public.tbl_m1");

	const selector = host.querySelector('select[aria-label="查看模型"]') as HTMLSelectElement;
	expect(selector).not.toBeNull();
	expect([...selector.options].map((option) => option.textContent)).toEqual([
		"订单明细（r2）",
		"项目付款（r3）",
		"预算汇总（r1）",
	]);

	await act(async () => {
		selector.value = "m2";
		selector.dispatchEvent(new Event("change", { bubbles: true }));
	});
	expect(api.scopes).toHaveBeenCalledWith("m2");
	expect(host.textContent).toContain("warehouse.public.tbl_m2");
});
