import { describe, expect, it } from "vitest";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "./screenSpec";

const imported = {
	id: "gpmc-roundtrip",
	schemaVersion: 1,
	name: "往返检查",
	width: 1920,
	height: 1080,
	backgroundColor: "#08121f",
	components: [
		{
			id: "dept-filter",
			type: "filter-select",
			name: "部门",
			x: 0,
			y: 0,
			width: 240,
			height: 40,
			zIndex: 1,
			locked: false,
			visible: true,
			config: { variableKey: "dept" },
		},
	],
	globalVariables: [
		{ key: "dept", label: "部门", type: "string", defaultValue: "" },
		{ key: "owner", label: "责任人", type: "string", defaultValue: "", dependsOn: " dept " },
		{ key: "plain", label: "无上级", type: "string", dependsOn: "  " },
	],
};

describe("screen import round trip", () => {
	it("keeps the parent of a dependent variable", () => {
		const { config } = normalizeScreenConfig(imported);

		expect(config.globalVariables?.[1].dependsOn).toBe("dept");
		expect(config.globalVariables?.[2]).not.toHaveProperty("dependsOn");
		expect(buildScreenPayload(config).globalVariables[1].dependsOn).toBe("dept");
	});

	it("writes the same payload when a saved payload is imported again", () => {
		const first = buildScreenPayload(normalizeScreenConfig(imported).config);
		const second = buildScreenPayload(normalizeScreenConfig(first).config);

		expect(second).toEqual(first);
	});

	it("preserves ECharts 6 components and their static JSON through import and save", () => {
		const components = ["matrix-chart", "bullet-chart", "range-bar-chart", "chord-chart"].map((type) => ({
			...imported.components[0],
			id: type,
			type,
			config: { staticEditMode: "json", header: ["分类", "完成数"], data: [["示例", 3]] },
			dataSource: { type: "static", sourceType: "static" },
		}));
		const input = { ...imported, components };
		const { config, warnings } = normalizeScreenConfig(input);
		const payload = buildScreenPayload(config);

		expect(warnings).toEqual([]);
		expect(validateScreenPayload(input)).toEqual({ errors: [], warnings: [] });
		expect(validateScreenPayload(payload)).toEqual({ errors: [], warnings: [] });
		expect(payload.components).toMatchObject(components);
	});
});
