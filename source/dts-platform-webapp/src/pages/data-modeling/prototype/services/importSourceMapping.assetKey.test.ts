import { describe, expect, it } from "vitest";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { suggestImportSourceMappings } from "./importSourceMapping";

const binding = (bindingId: string, assetId: string, objectName: string) =>
	({
		bindingId,
		sourceType: "TABLE",
		locator: { assetId, objectName },
		confirmationStatus: "CONFIRMED",
		resolutionStatus: "AVAILABLE",
		freshness: "CURRENT",
	}) as unknown as WarehousePlanSourceBindingView;

describe("asset-key source matching (S106 F3-T01)", () => {
	const sources = [binding("b-pm", "asset-pm", "ods_budget"), binding("b-fin", "asset-fin", "ods_budget")];

	it("maps an offline-kit source to the binding of the same platform asset even when names are ambiguous", () => {
		expect(suggestImportSourceMappings([["source.pm.ods.ods_budget", "ods_budget", "asset-fin"]], sources, {})).toEqual({
			"source.pm.ods.ods_budget": "b-fin",
		});
	});

	it("never falls back to name matching when the asset is not in the plan", () => {
		expect(suggestImportSourceMappings([["source.pm.ods.ods_budget", "ods_budget", "asset-other"]], sources, {})).toEqual({});
	});

	it("keeps an explicit mapping and leaves sources without asset key to unique name matching", () => {
		expect(
			suggestImportSourceMappings(
				[
					["source.pm.ods.ods_budget", "ods_budget", "asset-fin"],
					["source.pm.ods.ods_risk", "ods_risk"],
				],
				[...sources, binding("b-risk", "asset-risk", "ods_risk")],
				{ "source.pm.ods.ods_budget": "b-pm" },
			),
		).toEqual({ "source.pm.ods.ods_budget": "b-pm", "source.pm.ods.ods_risk": "b-risk" });
	});
});
