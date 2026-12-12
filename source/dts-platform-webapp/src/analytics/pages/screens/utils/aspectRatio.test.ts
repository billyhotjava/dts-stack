import { describe, expect, it } from "vitest";
import { isAspectRatioLocked, keepAspectRatio } from "./aspectRatio";

const start = { x: 100, y: 100, width: 200, height: 100 };

describe("keepAspectRatio", () => {
	it("is off unless the component opts in", () => {
		expect(isAspectRatioLocked({})).toBe(false);
		expect(isAspectRatioLocked({ lockAspectRatio: true })).toBe(true);
	});

	it("derives the other side from an edge handle", () => {
		expect(keepAspectRatio(start, { ...start, width: 300 }, "e", 50)).toEqual({ x: 100, y: 100, width: 300, height: 150 });
		expect(keepAspectRatio(start, { ...start, height: 150 }, "s", 50)).toEqual({ x: 100, y: 100, width: 300, height: 150 });
	});

	it("follows the side that moved more from a corner and keeps the opposite edge fixed", () => {
		const next = { x: 0, y: 90, width: 300, height: 110 };
		expect(keepAspectRatio(start, next, "nw", 50)).toEqual({ x: 0, y: 50, width: 300, height: 150 });
	});

	it("does not shrink below the minimum size", () => {
		const resized = keepAspectRatio(start, { ...start, width: 60 }, "e", 50);
		expect(resized).toEqual({ x: 100, y: 100, width: 100, height: 50 });
	});
});
