import { expect, it } from "vitest";
import type { ScreenComponent } from "../types";
import { resizeSelection } from "./selectionResize";

const rect = (id: string, x: number, y: number, width: number, height: number, extra = {}) =>
	({ id, x, y, width, height, ...extra }) as ScreenComponent;
const items = [rect("a", 100, 100, 100, 50), rect("b", 250, 200, 50, 50)];
it("enlarges multiple ungrouped components and gaps around the opposite corner", () => {
	expect(resizeSelection(items, ["a", "b"], "se", 200, 150, 1000, 1000)).toEqual([
		{ id: "a", x: 100, y: 100, width: 200, height: 100 },
		{ id: "b", x: 400, y: 300, width: 100, height: 100 },
	]);
});
it("resizes from north-west and leaves the opposite edge fixed", () => {
	const result = resizeSelection(items, ["a", "b"], "nw", -200, -150, 1000, 1000);
	expect(result[0]).toEqual({ id: "a", x: 0, y: 0, width: 150, height: 83 });
	expect(Math.max(...result.map((r) => r.x + r.width))).toBe(300);
	expect(Math.max(...result.map((r) => r.y + r.height))).toBe(250);
});
it("limits shrinkage by the smallest member and keeps one-axis dimensions unchanged", () => {
	const result = resizeSelection(items, ["a", "b"], "e", -500, 0, 1000, 1000);
	expect(result[1].width).toBe(20);
	expect(result.map((r) => [r.y, r.height])).toEqual([
		[100, 50],
		[200, 50],
	]);
});
it("clamps to canvas and fixed parent containers", () => {
	const parent = rect("p", 80, 80, 320, 320, { type: "container" });
	const children = items.map((r) => ({ ...r, parentContainerId: "p" }));
	const result = resizeSelection([parent, ...children], ["a", "b"], "se", 1000, 1000, 1000, 1000);
	expect(Math.max(...result.map((r) => r.x + r.width))).toBe(400);
	expect(Math.max(...result.map((r) => r.y + r.height))).toBe(400);
});
it("transforms a selected container and descendants exactly once", () => {
	const result = resizeSelection(
		[rect("p", 100, 100, 200, 200, { type: "container" }), rect("c", 150, 150, 50, 50, { parentContainerId: "p" })],
		["p", "c"],
		"se",
		200,
		200,
		1000,
		1000,
	);
	expect(result[1]).toEqual({ id: "c", x: 200, y: 200, width: 100, height: 100 });
});
it("never changes a selection containing a locked component", () => {
	expect(resizeSelection([items[0], { ...items[1], locked: true }], ["a", "b"], "e", 20, 0, 1000, 1000)).toEqual([]);
});
