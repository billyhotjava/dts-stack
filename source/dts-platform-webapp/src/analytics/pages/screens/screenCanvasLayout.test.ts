import { describe, expect, it } from "vitest";
import { projectResponsiveCanvas, readScreenCanvasLayout, screenForDeviceRender } from "./screenCanvasLayout";
import { buildScreenPayload, normalizeScreenConfig } from "./screenSpec";
import type { ScreenComponent } from "./types";

function component(id: string, x: number, y: number, extra: Partial<ScreenComponent> = {}): ScreenComponent {
	return { id, name: id, type: "table", x, y, width: 470, height: 260, zIndex: 1, locked: false, visible: true, config: {}, ...extra };
}

describe("saved canvas layout", () => {
	it("round trips guides and responsive settings through the existing versioned extension", () => {
		const saved = {
			width: 1920,
			height: 1080,
			v2Spec: {
				referenceViewport: { width: 1920 },
				layout: {
					canvasMode: "responsive",
					guides: [{ id: "guide-a", axis: "x", position: 322 }],
					grid: { pc: 12, tablet: 6, mobile: 2, gap: 20 },
				},
			},
		};
		const { config } = normalizeScreenConfig(saved);
		expect(buildScreenPayload(config).v2Spec).toEqual(saved.v2Spec);
		expect(readScreenCanvasLayout(config)).toMatchObject(saved.v2Spec.layout);
		expect(buildScreenPayload(normalizeScreenConfig({}).config)).not.toHaveProperty("v2Spec");
	});

	it("drops invalid and off-canvas guide positions", () => {
		expect(readScreenCanvasLayout({
			width: 1920, height: 1080,
			v2Spec: { layout: { guides: [
				{ id: "a", axis: "x", position: 950 },
				{ id: "a", axis: "x", position: 850 },
				{ id: "b", axis: "y", position: 1081 },
				{ id: "c", axis: "y", position: -1 },
				{ id: "d", axis: "x", position: 950 },
			] } },
		}).guides).toEqual([{ id: "a", axis: "x", position: 950 }]);
	});

	it("reflows at a breakpoint while keeping existing linked groups and a background together", () => {
		const config = { width: 1920, height: 1080, v2Spec: { layout: { canvasMode: "responsive" } } };
		const rows = [
			component("background", 0, 0, { config: { responsiveGrid: { background: true } }, zIndex: 3 }),
			component("head", 22, 12, { groupId: "a", height: 30 }),
			component("body", 22, 42, { groupId: "a" }),
			component("next", 510, 12),
		];
		const wide = projectResponsiveCanvas(config, rows, "pc", 1366)!;
		const narrow = projectResponsiveCanvas(config, rows, "mobile", 390)!;
		const [background, head, body, next] = narrow.components;
		expect(wide.components[3].x).toBeGreaterThan(wide.components[1].x);
		expect(next.x).toBe(head.x);
		expect(body.y).toBe(head.y + head.height);
		expect(next.y).toBeGreaterThan(body.y + body.height);
		expect(background.width).toBe(390);
		expect(background.height).toBe(narrow.height);
		expect(background.zIndex).toBeGreaterThanOrEqual(0);
		expect(background.zIndex).toBeLessThan(head.zIndex);
		expect(projectResponsiveCanvas({ width: 1920, height: 1080 }, rows, "mobile", 390)).toBeUndefined();
	});

	it("renders an export at the requested device dimensions while keeping the portable spec at authored dimensions", () => {
		const { config } = normalizeScreenConfig({
			width: 1920, height: 1080, v2Spec: { layout: { canvasMode: "responsive" } },
			components: [component("a", 10, 10), component("b", 520, 10, { config: { visibleOn: ["pc"] } })],
		});
		const mobile = screenForDeviceRender(config, "mobile");
		expect(mobile.width).toBe(390);
		expect(mobile.components.map(item => item.id)).toEqual(["a"]);
		expect(mobile.components[0].width).toBeLessThan(config.components[0].width);
		expect(buildScreenPayload(config).width).toBe(1920);
		expect(config.components).toHaveLength(2);
	});
});
