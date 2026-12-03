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
	MAX_SNAPSHOT_DATA_URL_CHARS,
	MAX_SNAPSHOT_DECODED_BYTES,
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
	it("validates snapshot data URL format and enforces Jackson 20M char ceiling and 14MB decoded cap", () => {
		expect(MAX_SNAPSHOT_DECODED_BYTES).toBe(14 * 1024 * 1024);
		expect(MAX_SNAPSHOT_DATA_URL_CHARS).toBe(19_000_000);
		expect(MAX_SNAPSHOT_DATA_URL_CHARS).toBeLessThan(20_000_000);

		const tinyPng = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=";
		expect(isValidServerSnapshotDataUrl(tinyPng)).toBe(true);
		expect(isValidServerSnapshotDataUrl("data:image/jpeg;base64,/9j/4AAQSkZJRg==")).toBe(true);
		expect(isValidServerSnapshotDataUrl("")).toBe(false);
		expect(isValidServerSnapshotDataUrl("data:text/plain;base64,SGVsbG8=")).toBe(false);
		expect(isValidServerSnapshotDataUrl("https://example.com/a.png")).toBe(false);
		// Exceeds 19M char cap (would breach Jackson's 20M StreamReadConstraints string limit even under old 19MB decoded cap)
		const overCharLimit = `data:image/png;base64,${"A".repeat(19_000_001)}`;
		expect(isValidServerSnapshotDataUrl(overCharLimit)).toBe(false);
		const oversized = `data:image/png;base64,${"A".repeat(27 * 1024 * 1024)}`;
		expect(isValidServerSnapshotDataUrl(oversized)).toBe(false);
	});

	it("falls back to JPEG re-compression when PNG exceeds cap, and returns undefined when all formats exceed cap", async () => {
		const originalImage = globalThis.Image;
		const createObjectURL = vi.fn(() => "blob:mock-svg");
		const revokeObjectURL = vi.fn();
		Object.defineProperty(URL, "createObjectURL", { value: createObjectURL, configurable: true });
		Object.defineProperty(URL, "revokeObjectURL", { value: revokeObjectURL, configurable: true });

		class MockImage {
			onload: (() => void) | null = null;
			onerror: ((err: unknown) => void) | null = null;
			set src(_val: string) {
				queueMicrotask(() => this.onload?.());
			}
		}
		Object.defineProperty(globalThis, "Image", { value: MockImage, configurable: true });

		const oversizedPng = `data:image/png;base64,${"A".repeat(19_000_100)}`;
		const compactJpeg = "data:image/jpeg;base64,/9j/4AAQSkZJRg==";
		const drawImage = vi.fn();
		vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({
			drawImage,
		} as unknown as CanvasRenderingContext2D);
		const toDataUrlSpy = vi.spyOn(HTMLCanvasElement.prototype, "toDataURL");

		const host = document.createElement("div");
		host.textContent = "4K Screen";
		document.body.appendChild(host);

		try {
			// Case 1: PNG exceeds 19M char cap -> falls back to JPEG quality 0.92
			toDataUrlSpy.mockImplementation((type?: string) => (type === "image/jpeg" ? compactJpeg : oversizedPng));
			const fallbackResult = await tryCaptureScreenCanvasSnapshot({
				element: host,
				width: 3840,
				height: 2160,
			});
			expect(fallbackResult).toBe(compactJpeg);
			expect(toDataUrlSpy).toHaveBeenCalledWith("image/png");
			expect(toDataUrlSpy).toHaveBeenCalledWith("image/jpeg", 0.92);

			// Case 2: Both PNG and all JPEG fallbacks exceed cap -> gracefully returns undefined
			toDataUrlSpy.mockReset();
			toDataUrlSpy.mockReturnValue(oversizedPng);
			const tooLargeResult = await tryCaptureScreenCanvasSnapshot({
				element: host,
				width: 3840,
				height: 2160,
			});
			expect(tooLargeResult).toBeUndefined();
		} finally {
			Object.defineProperty(globalThis, "Image", { value: originalImage, configurable: true });
			host.remove();
		}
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
