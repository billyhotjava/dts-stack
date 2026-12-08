import assert from "node:assert/strict";
import test from "node:test";
import { normalizeScreenConfig } from "./screenSpec";

test("layout panels and dividers survive normalization so preview renders them", () => {
	const component = (id: string, type: string) => ({
		id,
		type,
		name: id,
		x: 24,
		y: 252,
		width: 600,
		height: 240,
		zIndex: 10,
		config: { title: id },
	});
	const { config, warnings } = normalizeScreenConfig({
		name: "面板布局",
		width: 1920,
		height: 1080,
		components: [component("panel", "section-panel"), component("rule", "divider"), component("bogus", "no-such-type")],
	});

	assert.deepEqual(
		config.components.map((item) => `${item.id}:${item.type}`),
		["panel:section-panel", "rule:divider"],
	);
	assert.ok(warnings.some((warning) => warning.includes("no-such-type")));
});

test("thin decorative shapes and dividers smaller than 20px keep their exact dimensions", () => {
	const { config } = normalizeScreenConfig({
		name: "细装饰条布局",
		width: 1920,
		height: 1080,
		components: [
			{ id: "accent-bar", type: "shape", x: 50, y: 40, width: 4, height: 22, config: { shapeType: "rect" } },
			{ id: "h-line", type: "divider", x: 50, y: 80, width: 400, height: 2, config: {} },
		],
	});

	assert.equal(config.components[0]?.width, 4);
	assert.equal(config.components[0]?.height, 22);
	assert.equal(config.components[1]?.height, 2);
});
