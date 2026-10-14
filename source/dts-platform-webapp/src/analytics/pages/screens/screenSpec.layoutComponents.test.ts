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
