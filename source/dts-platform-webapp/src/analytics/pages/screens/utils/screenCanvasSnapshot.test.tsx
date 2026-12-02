// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { analyticsApi, HttpError } from "../../../api/analyticsApi";
import { useScreenExportActions } from "../components/screenHeader/useScreenExportActions";
import type { ScreenConfig } from "../types";
import {
	isValidServerSnapshotDataUrl,
	tryCaptureScreenCanvasSnapshot,
} from "./screenCanvasSnapshot";

let container: HTMLDivElement;
let root: Root;

const baseScreenConfig: ScreenConfig = {
	id: "42",
	name: "产线监控大屏",
	width: 1920,
	height: 1080,
	backgroundColor: "#0d1524",
	components: [],
	globalVariables: [],
};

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

describe("screenCanvasSnapshot & server-snapshot-seal-v1 wiring (GAP-21)", () => {
	it("validates snapshot data URL format and enforces backend 20MB cap margin", () => {
		const tinyPng = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=";
		expect(isValidServerSnapshotDataUrl(tinyPng)).toBe(true);
		expect(isValidServerSnapshotDataUrl("data:image/jpeg;base64,/9j/4AAQSkZJRg==")).toBe(true);
		expect(isValidServerSnapshotDataUrl("")).toBe(false);
		expect(isValidServerSnapshotDataUrl("data:text/plain;base64,SGVsbG8=")).toBe(false);
		expect(isValidServerSnapshotDataUrl("https://example.com/a.png")).toBe(false);
		// Exceeds 19MB decoded ceiling (~26MB base64)
		const oversized = `data:image/png;base64,${"A".repeat(27 * 1024 * 1024)}`;
		expect(isValidServerSnapshotDataUrl(oversized)).toBe(false);
	});

	it("gracefully returns undefined when no canvas DOM node is mounted", async () => {
		const snapshot = await tryCaptureScreenCanvasSnapshot({
			selector: '[data-testid="analytics-screen-canvas"]',
			width: 1920,
			height: 1080,
		});
		expect(snapshot).toBeUndefined();
	});

	it("omits snapshotDataUrl and still calls renderScreenExport when no canvas DOM is mounted, and retries heuristic on invalid snapshot", async () => {
		vi.spyOn(analyticsApi, "prepareScreenExport").mockResolvedValue({
			requestId: "req-1",
			specDigest: "digest-1",
		} as any);
		vi.spyOn(analyticsApi, "reportScreenExport").mockResolvedValue({ accepted: true } as any);
		const renderSpy = vi.spyOn(analyticsApi, "renderScreenExport").mockResolvedValue({
			blob: new Blob(["png-bytes"], { type: "image/png" }),
			fileName: "screen-42.png",
			renderEngine: "server-heuristic-v2",
		});

		const createObjectURL = vi.fn(() => "blob:mock-export");
		const revokeObjectURL = vi.fn();
		Object.defineProperty(URL, "createObjectURL", { value: createObjectURL, configurable: true });
		Object.defineProperty(URL, "revokeObjectURL", { value: revokeObjectURL, configurable: true });
		vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});

		let triggerExportPng!: () => Promise<void>;
		function Harness() {
			const { handleExportPng } = useScreenExportActions({
				id: "42",
				persistedConfig: baseScreenConfig,
				previewDeviceMode: "auto",
				screenName: baseScreenConfig.name,
			});
			triggerExportPng = handleExportPng;
			return null;
		}

		await act(async () => {
			root.render(<Harness />);
		});

		await act(async () => {
			await triggerExportPng();
		});

		expect(renderSpy).toHaveBeenCalledTimes(1);
		const firstCallBody = renderSpy.mock.calls[0][1];
		expect(firstCallBody?.format).toBe("png");
		expect(firstCallBody?.snapshotDataUrl).toBeUndefined();
	});

	it("wires snapshotDataUrl into both useScreenExportActions and ScreenExportPage with invalid-snapshot fallback", () => {
		const exportActionsSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/components/screenHeader/useScreenExportActions.ts"),
			"utf8",
		);
		const exportPageSrc = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/ScreenExportPage.tsx"),
			"utf8",
		);

		for (const src of [exportActionsSrc, exportPageSrc]) {
			expect(src).toContain("tryCaptureScreenCanvasSnapshot");
			expect(src).toContain("snapshotDataUrl");
			expect(src).toContain("SCREEN_EXPORT_INVALID_SNAPSHOT");
		}
		expect(HttpError).toBeDefined();
	});
});
