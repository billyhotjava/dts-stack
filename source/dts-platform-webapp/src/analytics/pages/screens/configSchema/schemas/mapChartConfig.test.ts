import { describe, expect, it } from "vitest";
import { PROVINCE_PRESETS, resolvePresetMapUrl } from "../../renderers/shared/geoJsonCache";
import { COMPONENT_CONFIG_SCHEMAS } from "./index";

describe("mapChartSchema mapScope offline province presets", () => {
	it("exposes china, world, and all 34 PROVINCE_PRESETS and resolves every option offline", () => {
		const schema = COMPONENT_CONFIG_SCHEMAS["map-chart"];
		expect(schema).toBeDefined();

		const mapScopeField = schema.fields.find((field) => field.key === "mapScope");
		expect(mapScopeField).toBeDefined();
		expect(mapScopeField?.type).toBe("select");
		expect(mapScopeField?.defaultValue).toBe("china");

		const options = mapScopeField?.options ?? [];
		expect(options).toHaveLength(36);
		expect(options[0]).toEqual({ label: "中国", value: "china" });
		expect(options[1]).toEqual({ label: "世界", value: "world" });

		const optionValues = options.map((opt) => String(opt.value));
		expect(new Set(optionValues).size).toBe(36);

		for (const preset of PROVINCE_PRESETS) {
			expect(options).toContainEqual({ label: preset.name, value: preset.code });
		}

		for (const option of options) {
			const url = resolvePresetMapUrl(String(option.value));
			expect(url).toMatch(/^\/assets\/geojson\/[a-z0-9_-]+\.json$/);
		}
	});
});
