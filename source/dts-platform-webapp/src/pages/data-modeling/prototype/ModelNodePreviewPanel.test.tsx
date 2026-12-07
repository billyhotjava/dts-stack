// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const createModelNodePreviewMock = vi.fn();
const getModelNodePreviewMock = vi.fn();
const cancelModelNodePreviewMock = vi.fn();
const getNodePreviewBatchMock = vi.fn();

vi.mock("@/api/modelNodePreviewApi", () => ({
	createModelNodePreview: (...args: unknown[]) => createModelNodePreviewMock(...args),
	getModelNodePreview: (...args: unknown[]) => getModelNodePreviewMock(...args),
	cancelModelNodePreview: (...args: unknown[]) => cancelModelNodePreviewMock(...args),
	getNodePreviewBatch: (...args: unknown[]) => getNodePreviewBatchMock(...args),
}));

vi.mock("./ModelNodeOriginalRowDialog", () => ({
	ModelNodeOriginalRowDialog: () => null,
}));

vi.mock("./SuggestedIngestionActionButton", () => ({
	SuggestedIngestionActionButton: () => null,
}));

import { ModelNodePreviewPanel } from "./ModelNodePreviewPanel";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

describe("ModelNodePreviewPanel structured summary & schema view", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		if (!window.matchMedia) {
			Object.defineProperty(window, "matchMedia", {
				writable: true,
				value: (query: string) => ({
					matches: false,
					media: query,
					onchange: null,
					addListener: () => undefined,
					removeListener: () => undefined,
					addEventListener: () => undefined,
					removeEventListener: () => undefined,
					dispatchEvent: () => false,
				}),
			});
		}
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		createModelNodePreviewMock.mockReset();
		getModelNodePreviewMock.mockReset();
		cancelModelNodePreviewMock.mockReset();
		getNodePreviewBatchMock.mockReset();
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});

	it("defaults to dev environment, runs single-node preview, and renders summary + schema view", async () => {
		createModelNodePreviewMock.mockResolvedValue({
			previewId: "pv-100",
			modelSpecId: "m-1",
			modelRevision: 2,
			implementationChecksum: "chk-impl",
			graphChecksum: "chk-graph",
			selectedStepId: "step_filter",
			status: "SUCCEEDED",
			expiresAt: new Date(Date.now() + 60_000).toISOString(),
			sampledBeforeTransform: true,
			masked: true,
			columns: [
				{ name: "order_id", dataType: "VARCHAR" },
				{ name: "amount", dataType: "DECIMAL" },
			],
			rows: [
				{ order_id: "ORD-1", amount: "100.50" },
				{ order_id: "ORD-2", amount: null },
			],
			sourceRows: [[], []],
			diagnosisStatus: "OK",
			badRows: [],
			upstreams: [],
		});

		const draft = {
			base: { id: "m-1", revision: 2, checksum: "chk-model" },
			implementationBase: {
				inputMode: "UPSTREAM_MODEL",
				implementationRevision: 1,
				implementationChecksum: "chk-impl",
				inputs: [{ modelSpecId: "up-1", implementationRevision: 1 }],
			},
			pipeline: {
				version: 1,
				nodes: [
					{ id: "src_1", kind: "SOURCE", inputs: [], config: { inputIndex: 0, label: "来源订单" } },
					{ id: "step_filter", kind: "FILTER", inputs: ["src_1"], config: { label: "剔除测试单" } },
				],
				output: "step_filter",
			},
		} as unknown as ModelSpecDraft;

		await act(async () =>
			root.render(<ModelNodePreviewPanel draft={draft} selectedStepId="step_filter" schemaSaved />),
		);

		expect(container.textContent).toContain("单节点样例预览 · 剔除测试单");
		expect(container.textContent).toContain("条件过滤");

		// Expand collapse panel
		const header = container.querySelector(".ant-collapse-header") as HTMLElement | null;
		expect(header).toBeTruthy();
		await act(async () => {
			header?.click();
		});

		const submitBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("预览选中步骤"),
		);
		expect(submitBtn).toBeTruthy();
		expect(submitBtn?.disabled).toBe(false);

		await act(async () => {
			submitBtn?.click();
			await new Promise((resolve) => setTimeout(resolve, 20));
		});

		expect(createModelNodePreviewMock).toHaveBeenCalledTimes(1);
		expect(createModelNodePreviewMock.mock.calls[0][1].environment).toBe("dev");

		const summary = container.querySelector('[data-testid="node-preview-summary"]');
		expect(summary?.textContent).toContain("2 行");
		expect(summary?.textContent).toContain("2 列");
		expect(summary?.textContent).toContain("已脱敏");

		// Switch to 输出列结构 view
		const schemaTab = Array.from(container.querySelectorAll("label")).find((el) =>
			el.textContent?.includes("输出列结构"),
		);
		expect(schemaTab).toBeTruthy();
		await act(async () => {
			schemaTab?.click();
		});
		expect(container.textContent).toContain("50% (1/2)");
		expect(container.textContent).toContain("DECIMAL");
	});
});
