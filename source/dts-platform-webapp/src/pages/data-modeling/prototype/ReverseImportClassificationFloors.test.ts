import { expect, it } from "vitest";
import type { DbtArchiveInspection, ImportSourceClassification } from "@/api/modelSpecImportApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { importClassificationFloors } from "./ReverseImportClassificationFloors";

const inspection = {
	package: {
		sources: [{ dbtUniqueId: "source.p.s", name: "s" }],
		models: [
			{ dbtUniqueId: "model.p.a", name: "a", dependencies: ["source.p.s"] },
			{ dbtUniqueId: "model.p.b", name: "b", dependencies: ["model.p.a"] },
		],
	},
} as unknown as DbtArchiveInspection;
const sources = [
	{
		bindingId: "binding",
		confirmationStatus: "CONFIRMED",
		resolutionStatus: "AVAILABLE",
		freshness: "CURRENT",
		confirmedVersion: "v1",
	},
] as WarehousePlanSourceBindingView[];
const fact: ImportSourceClassification = {
	bindingId: "binding",
	sourceVersion: "v1",
	subjectKey: "source:s/schema:s/table:t",
	effectiveLevel: "SECRET",
	reasonCodes: [],
};
it("carries current sealed source evidence through the package dependency graph", () => {
	expect(importClassificationFloors(inspection, sources, { "source.p.s": "binding" }, [fact])).toEqual({
		"model.p.a": "SECRET",
		"model.p.b": "SECRET",
	});
});
it("never converts missing, pending or stale evidence into a public floor", () => {
	for (const value of [
		[],
		[{ ...fact, reasonCodes: ["PENDING_CLASSIFICATION"] }],
		[{ ...fact, sourceVersion: "old" }],
		[{ ...fact, effectiveLevel: "UNKNOWN" }],
	]) {
		expect(importClassificationFloors(inspection, sources, { "source.p.s": "binding" }, value)).toEqual({});
	}
});
