// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act, createElement, useEffect, useRef } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it } from "vitest";
import { applyThemeCssVariables } from "./themes/screenCssVariables";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

let root: Root | null = null;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

function extractThemeEffectDeps(source: string): string {
	const idx = source.indexOf("applyThemeCssVariables(");
	expect(idx).toBeGreaterThan(-1);
	const slice = source.slice(idx, idx + 450);
	const match = /\}\s*,\s*\[([^\]]+)\]\s*\);/.exec(slice);
	expect(match).not.toBeNull();
	return match?.[1] ?? "";
}

describe("Screen runtime/preview/export theme CSS variables useEffect dependencies", () => {
	it("includes mount/scale dependencies on PublicScreenPage, ScreenPreviewPage, and ScreenExportPage", () => {
		const publicSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/PublicScreenPage.tsx"),
			"utf8",
		);
		const previewSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/ScreenPreviewPage.tsx"),
			"utf8",
		);
		const exportSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/ScreenExportPage.tsx"),
			"utf8",
		);

		const publicDeps = extractThemeEffectDeps(publicSrc);
		expect(publicDeps).toContain("screen");
		expect(publicDeps).toContain("loading");
		expect(publicDeps).toContain("manualScale");
		expect(publicDeps).toContain("screenTheme");
		expect(publicDeps).toContain("screenFontFamily");

		const previewDeps = extractThemeEffectDeps(previewSrc);
		expect(previewDeps).toContain("screen");
		expect(previewDeps).toContain("loading");
		expect(previewDeps).toContain("manualScale");
		expect(previewDeps).toContain("screenTheme");
		expect(previewDeps).toContain("screenFontFamily");

		const exportDeps = extractThemeEffectDeps(exportSrc);
		expect(exportDeps).toContain("screen");
		expect(exportDeps).toContain("loading");
		expect(exportDeps).toContain("screenTheme");
		expect(exportDeps).toContain("screenFontFamily");
	});

	it("applies --screen-* CSS variables after loading transitions and across manualScale canvas remounts", () => {
		function Harness({ loading, manualScale }: { loading: boolean; manualScale: number | null }) {
			const canvasRef = useRef<HTMLDivElement>(null);
			useEffect(() => {
				if (!canvasRef.current) return;
				applyThemeCssVariables(canvasRef.current, "titanium");
				canvasRef.current.style.setProperty("--screen-font-family", "sans-serif");
			}, [loading, manualScale]);

			if (loading) {
				return createElement("div", { "data-testid": "loading-state" }, "loading");
			}
			return manualScale === null
				? createElement("div", { key: "auto" }, createElement("div", { ref: canvasRef, "data-testid": "canvas" }))
				: createElement("section", { key: "manual" }, createElement("div", { ref: canvasRef, "data-testid": "canvas" }));
		}

		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() => root?.render(createElement(Harness, { loading: true, manualScale: null })));
		expect(document.querySelector('[data-testid="canvas"]')).toBeNull();

		act(() => root?.render(createElement(Harness, { loading: false, manualScale: null })));
		const autoCanvas = document.querySelector<HTMLDivElement>('[data-testid="canvas"]');
		expect(autoCanvas).not.toBeNull();
		expect(autoCanvas?.style.getPropertyValue("--screen-bg")).not.toBe("");
		expect(autoCanvas?.style.getPropertyValue("--screen-font-family")).toBe("sans-serif");

		// Switch to manual scale branch (unmounts and mounts a brand-new canvas DOM node)
		act(() => root?.render(createElement(Harness, { loading: false, manualScale: 1.25 })));
		const manualCanvas = document.querySelector<HTMLDivElement>('[data-testid="canvas"]');
		expect(manualCanvas).not.toBeNull();
		expect(manualCanvas).not.toBe(autoCanvas);
		expect(manualCanvas?.style.getPropertyValue("--screen-bg")).not.toBe("");
		expect(manualCanvas?.style.getPropertyValue("--screen-font-family")).toBe("sans-serif");
	});
});
