// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AssetDeliveryEligibilityNotice, AssetDeliveryStatusPanel } from "./AssetDeliveryStatusPanel";

const routerPush = vi.hoisted(() => vi.fn());

vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: routerPush }) }));

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	window.matchMedia = vi.fn().mockImplementation((query: string) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
		dispatchEvent: vi.fn(),
	}));
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	routerPush.mockReset();
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("asset delivery status panel", () => {
	it.each([
		["SYNCED", "分析准备完成"],
		["SYNC_FAILED", "分析准备失败"],
		["SYNC_PENDING", "分析准备中"],
		["NOT_APPLICABLE", "不适用"],
		["UNKNOWN", "暂无当前证据"],
	])("keeps %s analysis preparation independent from healthy physical serving", async (status, label) => {
		await act(async () =>
			root.render(
				<AssetDeliveryStatusPanel dataset={{ servingSync: { status }, statusAxes: { serving: "HEALTHY" } }} />,
			),
		);
		expect(container.textContent).toContain(label);
		expect(container.textContent).not.toContain("服务同步");
		if (status !== "SYNCED") expect(container.textContent).not.toContain("分析准备完成");
	});

	it("renders delivery evidence and returns to the canonical model workbench", async () => {
		await act(async () =>
			root.render(
				<AssetDeliveryStatusPanel
					dataset={{
						consumptionEligibility: "ELIGIBLE",
						servingSync: { status: "SYNCED" },
						qualityStatus: "PASSED",
						statusAxes: { publication: "PUBLISHED", serving: "HEALTHY" },
						modelRefs: [{ modelSpecId: "model-1", modelRevision: 3, serving: true }],
					}}
				/>,
			),
		);

		expect(container.textContent).toContain("交付与模型证据");
		expect(container.textContent).toContain("模型 V3（当前服务）");
		const modelLink = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("模型 V3"),
		);
		await act(async () => modelLink?.click());

		expect(routerPush).toHaveBeenCalledWith("/data-modeling/dimensions/workbench?modelSpecId=model-1");
	});

	it("shows five-axis values and eligibility reasons in Chinese instead of raw codes (S10DC-172)", async () => {
		const dataset = {
			consumptionEligibility: "CONDITIONAL",
			statusAxes: { governance: "UNASSIGNED", publication: "UNPUBLISHED", lifecycle: "ACTIVE" },
			eligibilityReasons: ["DOMAIN_UNASSIGNED", "NOT_PUBLISHED", "QUALITY_EVIDENCE_MISSING", "ACCESS_EVIDENCE_MISSING"],
		};
		await act(async () =>
			root.render(
				<>
					<AssetDeliveryStatusPanel dataset={dataset} />
					<AssetDeliveryEligibilityNotice dataset={dataset} />
				</>,
			),
		);

		const text = container.textContent || "";
		expect(text).toContain("治理状态：未归域");
		expect(text).toContain("发布状态：未发布");
		expect(text).not.toContain("未知状态");
		expect(text).toContain("未归属业务数据域；尚未发布；缺少质量校验结果；缺少访问授权结果");
		expect(text).not.toMatch(/DOMAIN_UNASSIGNED|NOT_PUBLISHED|EVIDENCE_MISSING/);
	});
});
