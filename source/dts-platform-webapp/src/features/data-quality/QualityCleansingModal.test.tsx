// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	listCleansingFunctions: vi.fn(),
	previewCleansing: vi.fn(),
	executeCleansing: vi.fn(),
}));
vi.mock("@/api/platformApi", () => api);

import { QualityCleansingModal } from "./QualityCleansingModal";

let root: Root;
let container: HTMLDivElement;

const flush = async () => act(async () => Promise.resolve());

const setInputValue = async (input: HTMLInputElement, value: string) => {
	await act(async () => {
		const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
		setter?.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
		input.dispatchEvent(new Event("change", { bubbles: true }));
	});
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	if (!window.matchMedia) {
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
	}
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	api.listCleansingFunctions.mockResolvedValue([
		{
			id: "fn-fill",
			code: "FILL_DEFAULT",
			name: "空值填充默认值",
			category: "COMPLETENESS",
			requiredParams: ["default_value"],
			parameterless: false,
		},
		{
			id: "fn-enum",
			code: "ENUM_MAP",
			name: "枚举值映射",
			category: "ENUM",
			requiredParams: ["aliases", "target"],
			parameterless: false,
		},
	]);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

describe("QualityCleansingModal", () => {
	it("renders editable parameter inputs for auto-matched model-requires-parameters and passes rebuildFromOds", async () => {
		api.previewCleansing
			.mockResolvedValueOnce({
				matched: false,
				status: "NO_MATCHING_MODEL",
				reason: "model-requires-parameters",
				runId: "run-1",
				requiredParams: ["default_value"],
				recommendedModels: [{ code: "FILL_DEFAULT", name: "空值填充默认值", requiredParams: ["default_value"] }],
				affectedRows: 0,
			})
			.mockResolvedValueOnce({
				matched: true,
				status: "PREVIEWED",
				runId: "run-1",
				targetTable: "public.ods_orders",
				outputTable: "public.dwd_orders_cleansed",
				cleansingMode: "INCREMENTAL",
				rebuildFromOds: false,
				targetColumns: ["vendor"],
				matchSource: "RULE_TEMPLATE",
				appliedModels: [{ code: "FILL_DEFAULT", name: "空值填充默认值", column: "vendor", renderedExpression: "COALESCE(...)" }],
				affectedRows: 3,
				samples: [{ column: "vendor", beforeVal: null, afterVal: "UNKNOWN" }],
				previewChecksum: "chk-123",
			});
		api.executeCleansing.mockResolvedValue({
			matched: true,
			status: "EXECUTED",
			runId: "run-1",
			targetTable: "public.ods_orders",
			outputTable: "public.dwd_orders_cleansed",
			cleansingMode: "INCREMENTAL",
			updatedRows: 3,
			affectedRows: 3,
			editLogId: "log-1",
			previewChecksum: "chk-123",
		});

		const onExecuted = vi.fn();
		await act(async () => {
			root.render(
				<QualityCleansingModal
					open
					runId="run-1"
					datasetName="ods_orders"
					canManage
					onClose={vi.fn()}
					onExecuted={onExecuted}
				/>,
			);
		});
		await flush();

		const previewBtn = () =>
			Array.from(container.querySelectorAll("button")).find((b) => b.textContent?.includes("只读预览")) as HTMLButtonElement;
		const executeBtn = () =>
			Array.from(container.querySelectorAll("button")).find((b) => b.textContent?.includes("确认执行清洗")) as HTMLButtonElement;

		// 1. Auto-match preview returns model-requires-parameters with selectedCodes = []
		await act(async () => previewBtn().click());
		await flush();
		expect(api.previewCleansing).toHaveBeenNthCalledWith(
			1,
			expect.objectContaining({ runId: "run-1", functionCodes: undefined, rebuildFromOds: false }),
		);

		const paramInput = container.querySelector('input[aria-label="清洗模型参数：default_value"]') as HTMLInputElement;
		expect(paramInput).toBeTruthy();

		// 2. Fill auto-matched parameter and re-preview
		await setInputValue(paramInput, "UNKNOWN");
		await act(async () => previewBtn().click());
		await flush();

		expect(api.previewCleansing).toHaveBeenNthCalledWith(
			2,
			expect.objectContaining({
				runId: "run-1",
				functionCodes: undefined,
				params: { default_value: "UNKNOWN" },
				rebuildFromOds: false,
			}),
		);
		expect(container.textContent).toContain("增量叠洗（保留已清洗列）");
		expect(executeBtn().disabled).toBe(false);

		// 3. Editing param invalidates old preview checksum
		await setInputValue(paramInput, "FALLBACK_V2");
		expect(executeBtn().disabled).toBe(true);

		// Re-preview and execute with rebuildFromOds switch enabled
		const rebuildSwitch = container.querySelector('button[aria-label="从 ODS 原表重建"]') as HTMLButtonElement;
		expect(rebuildSwitch).toBeTruthy();
		await act(async () => rebuildSwitch.click());
		api.previewCleansing.mockResolvedValueOnce({
			matched: true,
			status: "PREVIEWED",
			runId: "run-1",
			targetTable: "public.ods_orders",
			outputTable: "public.dwd_orders_cleansed",
			cleansingMode: "REBUILD",
			rebuildFromOds: true,
			affectedRows: 3,
			previewChecksum: "chk-rebuild",
		});
		await act(async () => previewBtn().click());
		await flush();
		expect(api.previewCleansing).toHaveBeenLastCalledWith(
			expect.objectContaining({
				params: { default_value: "FALLBACK_V2" },
				rebuildFromOds: true,
			}),
		);

		await act(async () => executeBtn().click());
		await flush();
		expect(api.executeCleansing).toHaveBeenCalledWith(
			expect.objectContaining({
				previewChecksum: "chk-rebuild",
				params: { default_value: "FALLBACK_V2" },
				rebuildFromOds: true,
			}),
		);
		expect(onExecuted).toHaveBeenCalledTimes(1);
	});

	it("renders read-only warning and disables actions and inputs when canManage is false", async () => {
		await act(async () => {
			root.render(
				<QualityCleansingModal
					open
					runId="run-2"
					canManage={false}
					ruleDefinition={{ templateCode: "ENUM_CHECK" }}
					onClose={vi.fn()}
					onExecuted={vi.fn()}
				/>,
			);
		});
		await flush();

		expect(container.textContent).toContain("当前角色仅具备只读权限，不能预览或执行数据清洗");
		const previewBtn = Array.from(container.querySelectorAll("button")).find((b) =>
			b.textContent?.includes("只读预览"),
		) as HTMLButtonElement;
		const executeBtn = Array.from(container.querySelectorAll("button")).find((b) =>
			b.textContent?.includes("确认执行清洗"),
		) as HTMLButtonElement;
		expect(previewBtn.disabled).toBe(true);
		expect(executeBtn.disabled).toBe(true);

		const aliasesInput = container.querySelector('input[aria-label="清洗模型参数：aliases"]') as HTMLInputElement;
		const targetInput = container.querySelector('input[aria-label="清洗模型参数：target"]') as HTMLInputElement;
		expect(aliasesInput.disabled).toBe(true);
		expect(targetInput.disabled).toBe(true);

		await act(async () => previewBtn.click());
		expect(api.previewCleansing).not.toHaveBeenCalled();
	});
});
