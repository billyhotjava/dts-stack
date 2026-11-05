// @vitest-environment jsdom

import { webcrypto } from "node:crypto";
import { Modal, message } from "antd";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import { AssetLifecycleWorkbenchDrawer } from "./AssetLifecycleWorkbenchDrawer";
import type { AssetRow } from "./assetPageShared";

const api = vi.hoisted(() => ({
	policy: vi.fn(),
	submit: vi.fn(),
	approve: vi.fn(),
	reject: vi.fn(),
	load: vi.fn(),
	workspace: {
		classification: { sealed: true, snapshotId: "seal-1", snapshotVersion: 3, effectiveLevel: "INTERNAL" },
		lifecycle: { lifecycleStatus: "ACTIVE", trash: undefined as { status: string } | undefined },
		actions: [],
	},
}));
vi.mock("@/api/governanceControlPolicyApi", () => ({ getGovernanceControlPolicy: api.policy }));
vi.mock("@/api/platformApi", async (original) => ({
	...(await original<typeof import("@/api/platformApi")>()),
	submitCatalogLifecycleAction: api.submit,
	approveCatalogLifecycleAction: api.approve,
	rejectCatalogLifecycleAction: api.reject,
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("@/components/table", () => ({ CompactTable: () => null, actionColumn: () => ({}) }));
vi.mock("./useAssetLifecycleWorkspace", () => ({
	useAssetLifecycleWorkspace: () => ({
		workspace: api.workspace,
		metrics: null,
		issues: [],
		loading: false,
		load: api.load,
		activeTab: "lifecycle",
		setActiveTab: vi.fn(),
	}),
}));
const asset = {
	id: "dataset-1",
	legacyDatasetId: "dataset-1",
	metadataSource: "dts-catalog",
	assetKey: "dataset:1",
	name: "专利登记",
} as AssetRow;
let root: Root;
let container: HTMLDivElement;
let modal: Parameters<typeof Modal.confirm>[0] | undefined;

beforeAll(() => {
	Object.defineProperty(window.crypto, "subtle", { configurable: true, value: webcrypto.subtle });
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
			dispatchEvent: () => false,
		}),
	});
});
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	api.policy.mockReset().mockResolvedValue({ relaxed: true });
	api.submit.mockReset().mockResolvedValue({ status: "EXECUTED" });
	api.workspace.lifecycle.lifecycleStatus = "ACTIVE";
	api.workspace.lifecycle.trash = undefined;
	modal = undefined;
	vi.spyOn(Modal, "confirm").mockImplementation((options) => {
		modal = options;
		return { destroy: vi.fn(), update: vi.fn() };
	});
	vi.spyOn(message, "success").mockImplementation(() => (() => {}) as ReturnType<typeof message.success>);
	vi.spyOn(message, "error").mockImplementation(() => (() => {}) as ReturnType<typeof message.error>);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	document.body.innerHTML = "";
	vi.restoreAllMocks();
});
async function renderDrawer() {
	await act(async () => root.render(<AssetLifecycleWorkbenchDrawer open asset={asset} onClose={vi.fn()} />));
}
function button(label: string) {
	return Array.from(document.body.querySelectorAll<HTMLButtonElement>("button")).find(
		(node) => node.textContent?.replace(/\s/g, "") === label.replace(/\s/g, ""),
	);
}
async function click(label: string) {
	const node = button(label);
	expect(node, label).toBeDefined();
	await act(async () => node?.click());
}

it("confirms a relaxed action without mandatory approval text and submits the unchanged asset pins", async () => {
	await renderDrawer();
	await click("归档");
	expect(modal?.okText).toBe("确认并执行");
	await act(async () => {
		await modal?.onOk?.();
	});
	expect(api.submit).toHaveBeenCalledWith(
		expect.objectContaining({
			datasetId: "dataset-1",
			actionType: "ARCHIVE",
			sealId: "seal-1",
			sealVersion: 3,
			reason: "",
		}),
	);
	expect(api.submit.mock.calls[0][0].payloadChecksum).toMatch(/^[a-f0-9]{64}$/);
	expect(api.approve).not.toHaveBeenCalled();
	expect(message.success).toHaveBeenCalledWith(expect.stringContaining("已执行"));
});

it("requires an explicit irreversible confirmation before permanent destruction and permits cancellation", async () => {
	api.workspace.lifecycle.lifecycleStatus = "TRASHED";
	api.workspace.lifecycle.trash = { status: "DESTRUCTION_CANDIDATE" };
	await renderDrawer();
	await click("永久销毁");
	expect(modal?.okText).toBe("确认永久销毁");
	expect(modal?.okButtonProps?.danger).toBe(true);
	expect(renderToStaticMarkup(<>{modal?.content}</>)).toContain("不可恢复");
	expect(renderToStaticMarkup(<>{modal?.content}</>)).not.toContain("双重审批");
	await act(async () => {
		modal?.onCancel?.();
	});
	expect(api.submit).not.toHaveBeenCalled();
});

it("keeps the strict-mode approval wording when the server policy requires it", async () => {
	api.policy.mockResolvedValue({ relaxed: false });
	await renderDrawer();
	await click("申请归档");
	expect(modal?.okText).toBe("提交审批");
	expect(document.body.textContent).toContain("审批与回收站");
	expect(api.submit).not.toHaveBeenCalled();
});

it("shows a policy-read failure and disables submission instead of assuming relaxed mode", async () => {
	api.policy.mockRejectedValue(new Error("policy unavailable"));
	await renderDrawer();
	expect(document.body.textContent).toContain("处理策略读取失败");
	const action = button("申请归档") || button("归档");
	expect(action).toBeDefined();
	expect(action?.disabled).toBe(true);
	await act(async () => action?.click());
	expect(modal).toBeUndefined();
	expect(api.submit).not.toHaveBeenCalled();
});
