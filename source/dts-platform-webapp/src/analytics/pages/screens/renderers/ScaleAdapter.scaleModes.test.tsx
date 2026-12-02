// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PreviewScaleControl } from "../components/PreviewScaleControl";
import { buildScreenPayload, normalizeScreenConfig } from "../screenSpec";
import {
	computeScale,
	parseScaleMode,
	resolveEffectiveScaleMode,
	ScaleAdapter,
	type ScaleMode,
} from "./ScaleAdapter";

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.restoreAllMocks();
});

describe("ScaleAdapter & scaleMode persistence/UI switcher (GAP-44)", () => {
	it("computes proportional fit/fill and independent stretch scales accurately", () => {
		// 1280x1024 container with 1920x1080 design canvas
		const fit = computeScale(1280, 1024, 1920, 1080, "fit");
		expect(fit.scaleX).toBeCloseTo(1280 / 1920, 6);
		expect(fit.scaleY).toBeCloseTo(fit.scaleX, 6);

		const fill = computeScale(1280, 1024, 1920, 1080, "fill");
		expect(fill.scaleX).toBeCloseTo(1024 / 1080, 6);
		expect(fill.scaleY).toBeCloseTo(fill.scaleX, 6);

		const stretch = computeScale(1280, 1024, 1920, 1080, "stretch");
		expect(stretch.scaleX).toBeCloseTo(1280 / 1920, 6);
		expect(stretch.scaleY).toBeCloseTo(1024 / 1080, 6);
		expect(stretch.scaleX).not.toBeCloseTo(stretch.scaleY, 3);
	});

	it("prioritizes URL ?scaleMode over config.scaleMode and defaults to proportional fit", () => {
		expect(parseScaleMode("FIT")).toBe("fit");
		expect(parseScaleMode("fill")).toBe("fill");
		expect(parseScaleMode("stretch")).toBe("stretch");
		expect(parseScaleMode("invalid")).toBeNull();

		expect(resolveEffectiveScaleMode(null, undefined)).toBe("fit");
		expect(resolveEffectiveScaleMode(null, "fill")).toBe("fill");
		expect(resolveEffectiveScaleMode("stretch", "fill")).toBe("stretch");
		expect(resolveEffectiveScaleMode("bad", "stretch")).toBe("stretch");
		expect(resolveEffectiveScaleMode("bad", "unknown")).toBe("fit");
	});

	it("renders ScaleAdapter with expected transform for fit, fill, and stretch modes", async () => {
		const rectSpy = vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockReturnValue({
			width: 1280,
			height: 1024,
			top: 0,
			left: 0,
			right: 1280,
			bottom: 1024,
			x: 0,
			y: 0,
			toJSON: () => ({}),
		} as DOMRect);

		const renderMode = async (mode: ScaleMode) => {
			await act(async () => {
				root.render(
					<ScaleAdapter designWidth={1920} designHeight={1080} mode={mode}>
						<div data-testid="inner-canvas" />
					</ScaleAdapter>,
				);
			});
			const stage = container.querySelector<HTMLDivElement>('[data-testid="screen-scale-adapter-stage"]');
			return {
				mode: stage?.dataset.scaleMode,
				scaleX: Number(stage?.dataset.scaleX),
				scaleY: Number(stage?.dataset.scaleY),
			};
		};

		const fitRes = await renderMode("fit");
		expect(fitRes.mode).toBe("fit");
		expect(fitRes.scaleX).toBeCloseTo(1280 / 1920, 5);
		expect(fitRes.scaleY).toBeCloseTo(fitRes.scaleX, 5);

		const fillRes = await renderMode("fill");
		expect(fillRes.mode).toBe("fill");
		expect(fillRes.scaleX).toBeCloseTo(1024 / 1080, 5);
		expect(fillRes.scaleY).toBeCloseTo(fillRes.scaleX, 5);

		const stretchRes = await renderMode("stretch");
		expect(stretchRes.mode).toBe("stretch");
		expect(stretchRes.scaleX).toBeCloseTo(1280 / 1920, 5);
		expect(stretchRes.scaleY).toBeCloseTo(1024 / 1080, 5);

		rectSpy.mockRestore();
	});

	it("exposes fit / fill / stretch / 100% quick-switch controls in PreviewScaleControl", async () => {
		const selectedModes: ScaleMode[] = [];
		const onFit = vi.fn();
		const onReset100 = vi.fn();

		await act(async () => {
			root.render(
				<PreviewScaleControl
					scalePercent={75}
					scaleMode="fit"
					onSelectScaleMode={(mode) => selectedModes.push(mode)}
					onFit={onFit}
					onReset100={onReset100}
					onZoomOut={() => {}}
					onZoomIn={() => {}}
					onSetScalePercent={() => {}}
				/>,
			);
		});

		const fitModeBtn = container.querySelector<HTMLButtonElement>('[data-testid="scale-mode-fit"]');
		const fillModeBtn = container.querySelector<HTMLButtonElement>('[data-testid="scale-mode-fill"]');
		const stretchModeBtn = container.querySelector<HTMLButtonElement>('[data-testid="scale-mode-stretch"]');
		const reset100Btn = container.querySelector<HTMLButtonElement>('[data-testid="scale-reset-100-btn"]');

		expect(fitModeBtn?.textContent).toContain("等比适配");
		expect(fillModeBtn?.textContent).toContain("铺满裁剪");
		expect(stretchModeBtn?.textContent).toContain("全屏拉伸");
		expect(fitModeBtn?.getAttribute("aria-pressed")).toBe("true");

		await act(async () => {
			fillModeBtn?.click();
			stretchModeBtn?.click();
			reset100Btn?.click();
		});

		expect(selectedModes).toEqual(["fill", "stretch"]);
		expect(onReset100).toHaveBeenCalledTimes(1);
	});

	it("preserves ScreenConfig.scaleMode across normalizeScreenConfig and buildScreenPayload", () => {
		for (const mode of ["fit", "fill", "stretch"] as const) {
			const normalized = normalizeScreenConfig({
				id: "s1",
				name: "Scale Test",
				width: 1920,
				height: 1080,
				backgroundColor: "#0d1524",
				scaleMode: mode,
				components: [],
			});
			expect(normalized.config.scaleMode).toBe(mode);
			const payload = buildScreenPayload(normalized.config);
			expect(payload.scaleMode).toBe(mode);
		}

		const fallback = normalizeScreenConfig({
			id: "s2",
			name: "Invalid Scale",
			width: 1920,
			height: 1080,
			backgroundColor: "#0d1524",
			scaleMode: "bogus",
			components: [],
		});
		expect(fallback.config.scaleMode).toBeUndefined();
		expect(buildScreenPayload(fallback.config).scaleMode).toBeUndefined();
	});

	it("aligns PublicScreenPage with ScaleAdapter, proportional fit default, SharedStoreProvider, and exposes canvas selector in PropertyPanel", () => {
		const publicSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/PublicScreenPage.tsx"),
			"utf8",
		);
		const previewSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/ScreenPreviewPage.tsx"),
			"utf8",
		);
		const panelSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/components/propertyPanel/PropertyPanel.tsx"),
			"utf8",
		);

		expect(publicSrc).toContain("<ScaleAdapter");
		expect(publicSrc).toContain("searchParams.get('scaleMode')");
		expect(publicSrc).not.toContain("useStretchFill");
		expect(publicSrc).not.toContain("autoScaleX");
		expect(publicSrc).not.toContain("autoScaleY");
		expect(publicSrc).toContain("setOverrideScaleMode('fit')");
		expect(publicSrc).toContain("<SharedStoreProvider>");
		expect(publicSrc).toContain("onSelectScaleMode={handleSelectScaleMode}");

		expect(previewSrc).toContain("<ScaleAdapter");
		expect(previewSrc).toContain("onSelectScaleMode={handleSelectScaleMode}");

		expect(panelSrc).toContain('data-testid="canvas-scale-mode-select"');
		expect(panelSrc).toContain("updateConfig({ scaleMode: next })");
	});
});
