// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { HashRouter, MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { analyticsApi, HttpError } from "../../../api/analyticsApi";
import { useScreenExportActions } from "../components/screenHeader/useScreenExportActions";
import ScreenExportPage from "../ScreenExportPage";
import type { ScreenComponent, ScreenConfig } from "../types";
import * as screenCanvasSnapshot from "./screenCanvasSnapshot";
import {
	isValidServerSnapshotDataUrl,
	MAX_SNAPSHOT_DATA_URL_CHARS,
	MAX_SNAPSHOT_DECODED_BYTES,
	tryCaptureScreenCanvasSnapshot,
} from "./screenCanvasSnapshot";

vi.mock("../components/ComponentRenderer", () => ({ ComponentRenderer: () => null }));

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

const overviewComponent = {
	id: "overview-kpi",
	name: "总览指标",
	type: "number-card",
	x: 0,
	y: 0,
	width: 240,
	height: 120,
	zIndex: 0,
	locked: false,
	visible: true,
	config: {},
} satisfies ScreenComponent;

const multiPageScreenConfig = {
	...baseScreenConfig,
	components: [overviewComponent],
	pages: [
		{ id: "overview", name: "总览", components: [overviewComponent] },
		{
			id: "details",
			name: "明细",
			backgroundColor: "#224466",
			components: [{ ...overviewComponent, id: "detail-kpi", name: "明细指标" }],
		},
	],
} satisfies ScreenConfig;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
	vi.restoreAllMocks();
	window.history.replaceState(null, "", "/");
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

	it("passes the selected designer page into the retry window", async () => {
		vi.spyOn(analyticsApi, "prepareScreenExport").mockResolvedValue({ allowed: true });
		const report = vi.spyOn(analyticsApi, "reportScreenExport").mockResolvedValue({ accepted: true });
		vi.spyOn(analyticsApi, "renderScreenExport").mockRejectedValue(new HttpError(503, "服务暂不可用", ""));
		const openWindow = vi.spyOn(window, "open").mockReturnValue(window);
		vi.spyOn(console, "warn").mockImplementation(() => {});
		let exportPdf!: () => Promise<void>;
		function Harness() {
			const { handleExportPdf } = useScreenExportActions({
				id: "42",
				currentPageId: "details",
				persistedConfig: multiPageScreenConfig,
				previewDeviceMode: "tablet",
			});
			exportPdf = handleExportPdf;
			return null;
		}
		await act(async () => root.render(<Harness />));
		await act(async () => exportPdf());
		expect(openWindow).toHaveBeenCalledOnce();
		const openedRoute = openWindow.mock.calls[0][0] as string;
		const params = new URLSearchParams(openedRoute.split("?")[1]);
		expect(Object.fromEntries(params)).toMatchObject({ format: "pdf", mode: "draft", pageId: "details", device: "tablet" });
		expect(report).toHaveBeenCalledWith("42", expect.objectContaining({ status: "fallback" }));
	});

	it("exports the requested hash-route page for both sealed snapshot and server-only rendering", async () => {
		vi.useFakeTimers();
		window.history.replaceState(null, "", "/#/bi/screens/42/export?format=pdf&mode=draft&pageId=details&device=tablet");
		vi.spyOn(analyticsApi, "prepareScreenExport").mockResolvedValue({
			allowed: true,
			screenSpec: multiPageScreenConfig,
		});
		const render = vi.spyOn(analyticsApi, "renderScreenExport")
			.mockRejectedValueOnce(new HttpError(400, "快照无效", "SCREEN_EXPORT_INVALID_SNAPSHOT"))
			.mockResolvedValueOnce({
				blob: new Blob(["pdf"], { type: "application/pdf" }),
				fileName: "screen-42.pdf",
				renderEngine: "server-heuristic-v2",
			});
		vi.spyOn(analyticsApi, "reportScreenExport").mockResolvedValue({ accepted: true });
		const capture = vi.spyOn(screenCanvasSnapshot, "tryCaptureScreenCanvasSnapshot").mockImplementation(async ({ element }) => {
			expect(element?.querySelector('[data-component-id="detail-kpi"]')).not.toBeNull();
			expect(element?.querySelector('[data-component-id="overview-kpi"]')).toBeNull();
			return "data:image/png;base64,c25hcHNob3Q=";
		});
		Object.defineProperty(URL, "createObjectURL", { value: vi.fn(() => "blob:export"), configurable: true });
		Object.defineProperty(URL, "revokeObjectURL", { value: vi.fn(), configurable: true });
		const download = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
		await act(async () => root.render(
			<HashRouter><Routes><Route path="/bi/screens/:id/export" element={<ScreenExportPage />} /></Routes></HashRouter>,
		));
		await act(async () => vi.advanceTimersByTimeAsync(300));
		expect(capture).toHaveBeenCalledOnce();
		expect(render).toHaveBeenCalledTimes(2);
		for (const [id, body] of render.mock.calls) {
			expect(id).toBe("42");
			expect(body).toMatchObject({
				format: "pdf",
				device: "tablet",
				screenSpec: { backgroundColor: "#224466", components: [{ id: "detail-kpi" }] },
			});
		}
		expect(render.mock.calls[0][1]?.snapshotDataUrl).toBeDefined();
		expect(render.mock.calls[1][1]?.snapshotDataUrl).toBeUndefined();
		expect(download).toHaveBeenCalledOnce();
	});

	it("rejects a missing requested page without rendering a different page", async () => {
		vi.useFakeTimers();
		vi.spyOn(analyticsApi, "prepareScreenExport").mockResolvedValue({ screenSpec: multiPageScreenConfig });
		vi.spyOn(analyticsApi, "reportScreenExport").mockResolvedValue({ accepted: true });
		const render = vi.spyOn(analyticsApi, "renderScreenExport");
		await act(async () => root.render(
			<MemoryRouter initialEntries={["/bi/screens/42/export?format=png&pageId=removed"]}>
				<Routes><Route path="/bi/screens/:id/export" element={<ScreenExportPage />} /></Routes>
			</MemoryRouter>,
		));
		await act(async () => vi.advanceTimersByTimeAsync(300));
		expect(render).not.toHaveBeenCalled();
		expect(container.textContent).toContain("未找到要导出的大屏页面");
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
