// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { buildScreenPayload, normalizeScreenConfig } from "../screenSpec";
import { asTemplatePackage, extractTemplateV2Spec } from "./TemplateGallery";

describe("TemplateGallery multi-page export and import preservation (GAP-43)", () => {
	it("preserves pages, carouselConfig, and v2Spec when exporting an asset template package", () => {
		const pages = [
			{
				id: "page-1",
				name: "总览页",
				components: [
					{
						id: "c1",
						type: "title",
						name: "标题",
						x: 20,
						y: 20,
						width: 400,
						height: 60,
						zIndex: 1,
						locked: false,
						visible: true,
						config: { text: "总览" },
					},
				],
			},
			{
				id: "page-2",
				name: "明细页",
				components: [
					{
						id: "c2",
						type: "number-card",
						name: "指标卡",
						x: 40,
						y: 80,
						width: 300,
						height: 120,
						zIndex: 2,
						locked: false,
						visible: true,
						config: { title: "产量", value: 99 },
					},
				],
			},
		];
		const carouselConfig = {
			enabled: true,
			intervalSeconds: 15,
			transition: "slide-left",
			transitionDuration: 600,
			loop: true,
		};
		const v2Spec = {
			schemaVersion: 2,
			layout: { cols: 12, rowHeight: 40 },
			referenceViewport: { width: 1920, height: 1080 },
		};

		const pack = asTemplatePackage({
			kind: "asset",
			template: {
				id: 99,
				name: "多页产线模板",
				description: "含双页轮播与 v2Spec",
				category: "industry",
				width: 1920,
				height: 1080,
				backgroundColor: "#0d1524",
				theme: "dark-command",
				components: pages[0].components as any,
				globalVariables: [{ key: "dept", label: "部门", type: "string", defaultValue: "一室" }],
				pages,
				carouselConfig,
				v2Spec,
			},
		});

		const tpl = pack.template as Record<string, unknown>;
		const cfg = tpl.config as Record<string, unknown>;

		expect(pack.packageType).toBe("screen-template");
		expect(cfg.pages).toEqual(pages);
		expect(cfg.carouselConfig).toEqual(carouselConfig);
		expect(cfg.v2Spec).toEqual(v2Spec);
		expect(tpl.v2Spec).toEqual(v2Spec);

		// Round-trip import normalization preserves pages, carouselConfig, and v2Spec
		const normalized = normalizeScreenConfig(cfg);
		const writePayload = buildScreenPayload(normalized.config);
		expect(writePayload.pages).toHaveLength(2);
		expect(writePayload.pages[1].id).toBe("page-2");
		expect(writePayload.carouselConfig?.enabled).toBe(true);
		expect(writePayload.carouselConfig?.intervalSeconds).toBe(15);
		expect(writePayload.carouselConfig?.transition).toBe("slide-left");
		expect(extractTemplateV2Spec(pack)).toEqual(v2Spec);
	});

	it("fetches full asset template detail before export and preserves v2Spec on import confirm", () => {
		const src = readFileSync(
			resolve(process.cwd(), "src/analytics/pages/screens/components/TemplateGallery.tsx"),
			"utf8",
		);
		expect(src).toContain("analyticsApi.getScreenTemplate(selectedSelection.template.id)");
		expect(src).toContain("const v2Spec = extractTemplateV2Spec(rawPayload);");
		expect(src).toContain("...(v2Spec ? { v2Spec } : {})");
	});
});
