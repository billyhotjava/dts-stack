// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	apiGet: vi.fn(),
	apiPost: vi.fn(),
	toastSuccess: vi.fn(),
	toastError: vi.fn(),
}));

vi.mock("@/api/apiClient", () => ({
	default: {
		get: mocks.apiGet,
		post: mocks.apiPost,
	},
}));
vi.mock("sonner", () => ({
	toast: { success: mocks.toastSuccess, error: mocks.toastError },
}));

import { AssetLifecycleMetricsSection } from "./AssetLifecycleMetricsSection";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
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
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

describe("AssetLifecycleMetricsSection centralized approvals (GAP-14)", () => {
	it.each([
		{
			sourceKind: "LEGACY_REQUEST",
			requestType: "ARCHIVE",
			approved: true,
			expectedUrl: "/catalog/lifecycle/requests/req-1/decide",
			expectedData: { approved: true, notes: undefined },
		},
		{
			sourceKind: "CONTROL_ACTION",
			requestType: "TRASH",
			approved: true,
			expectedUrl: "/catalog/lifecycle/governance/actions/req-1/approve",
			expectedData: { notes: undefined },
		},
		{
			sourceKind: "CONTROL_ACTION",
			requestType: "STORE",
			approved: false,
			expectedUrl: "/catalog/lifecycle/governance/actions/req-1/reject",
			expectedData: { notes: undefined },
		},
		{
			sourceKind: "INGESTION_STORAGE",
			requestType: "INGESTION_STORAGE",
			approved: true,
			expectedUrl: "/ingestion/storage-approvals/req-1/decide",
			expectedData: { approved: true, notes: undefined },
		},
	])(
		"dispatches $sourceKind ($requestType, approved=$approved) to $expectedUrl",
		async ({ sourceKind, requestType, approved, expectedUrl, expectedData }) => {
			mocks.apiGet.mockImplementation(({ url }: { url: string }) => {
				if (url.includes("lifecycle-metrics")) {
					return Promise.resolve({ current: [], trends: [], days: 30 });
				}
				return Promise.resolve([
					{
						id: "req-1",
						datasetId: sourceKind === "INGESTION_STORAGE" ? null : "ds-1",
						datasetName: "订单表 · ods.ods_orders",
						ownerDept: "D01",
						requestType,
						status: "PENDING",
						previousLifecycleStatus: "UNAPPROVED",
						requestedLifecycleStatus: "STORAGE_APPROVED",
						createdBy: "alice",
						createdAt: "2026-12-05T00:00:00Z",
						sourceKind,
						taskId: sourceKind === "INGESTION_STORAGE" ? 88 : null,
						targetTable: sourceKind === "INGESTION_STORAGE" ? "ods.ods_orders" : null,
					},
				]);
			});
			mocks.apiPost.mockResolvedValueOnce({});

			await act(async () => {
				root.render(<AssetLifecycleMetricsSection />);
			});
			await act(async () => Promise.resolve());

			const actionLabel = approved ? "批准" : "驳回";
			const actionBtn = [...container.querySelectorAll("button")].find(
				(btn) => btn.textContent?.replace(/\s/g, "") === actionLabel,
			) as HTMLButtonElement;
			expect(actionBtn).toBeTruthy();
			await act(async () => actionBtn.click());

			const confirmLabel = approved ? "确认批准" : "确认驳回";
			const confirmBtn = [...document.querySelectorAll("button")].find(
				(btn) => btn.textContent?.replace(/\s/g, "") === confirmLabel,
			) as HTMLButtonElement;
			expect(confirmBtn).toBeTruthy();
			await act(async () => confirmBtn.click());
			await act(async () => Promise.resolve());

			expect(mocks.apiPost).toHaveBeenCalledWith(
				expect.objectContaining({
					url: expectedUrl,
					data: expectedData,
				}),
			);
		},
	);
});
