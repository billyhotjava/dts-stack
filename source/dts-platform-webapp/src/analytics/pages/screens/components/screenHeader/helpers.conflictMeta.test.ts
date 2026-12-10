import { describe, expect, it } from "vitest";
import type { ScreenConfig } from "../../types";
import { buildComponentConflictMeta } from "./helpers";

const baseline: ScreenConfig = {
	id: "3",
	name: "大屏",
	updatedAt: "2026-10-28T08:00:00Z",
	width: 1920,
	height: 1080,
	backgroundColor: "#000",
	components: [],
	globalVariables: [],
};

describe("buildComponentConflictMeta", () => {
	it("sends pages and carousel as whole base values so an older tab cannot put them back (sprint108 §10.4)", () => {
		const pages = [{ id: "p1", name: "首页", components: [] }];
		const carousel = {
			enabled: true,
			intervalSeconds: 30,
			transition: "fade" as const,
			transitionDuration: 800,
			loop: true,
		};
		const v2Spec = { layout: { canvasMode: "responsive" } };
		const meta = buildComponentConflictMeta({ ...baseline, pages, carouselConfig: carousel, v2Spec });
		expect(meta.basePages).toEqual(pages);
		expect(meta.baseCarouselConfig).toEqual(carousel);
		expect(meta.baseV2Spec).toEqual(v2Spec);
	});

	it("sends an empty page list and null carousel for single-page screens", () => {
		const meta = buildComponentConflictMeta(baseline);
		expect(meta.basePages).toEqual([]);
		expect(meta.baseCarouselConfig).toBeNull();
		expect(meta.baseV2Spec).toBeNull();
	});
});
