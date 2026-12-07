// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { definitionInputsOf, hydrateDefinitionInputs } from "./modelFieldSources";
import type { ModelSpecDraft } from "./modelWorkbenchService";

const reference = { modelSpecId: "upstream", revision: 3, checksum: "a".repeat(64) };
const draft = (): ModelSpecDraft =>
	({
		implementationInputMode: "UPSTREAM_MODEL",
		sourceRefs: [],
		dimensionRefs: [],
		dependsOn: [{ modelSpecId: "upstream", revision: 3 }],
		authoringImplementationInputs: [{ ...reference }],
		fieldMappings: [{ sourceField: "src_0.id", targetField: "id" }],
		casts: {},
		filters: [],
		deduplicateBy: [],
		joins: [],
		groupBy: [],
		aggregations: [],
	}) as unknown as ModelSpecDraft;
describe("definition inputs are logical model references", () => {
	it("persists an unfinished relationship without inventing a source or an executable input", () => {
		const intent = {
			dimensionModelSpecId: "dimension-1",
			dimensionRevision: 2,
			dimensionChecksum: "b".repeat(64),
			cardinality: "MANY_TO_ONE" as const,
			keys: [{ factField: "", dimensionField: "id" }],
			referenceCheck: true,
			nullPolicy: "IGNORE" as const,
		};
		const original = {
			...draft(),
			implementationInputMode: "" as const,
			dependsOn: [],
			fieldMappings: [],
			authoringImplementationInputs: [],
			relationshipIntents: [intent],
		};
		const saved = definitionInputsOf(original);
		expect(saved).toMatchObject({
			schemaVersion: 2,
			inputMode: null,
			inputs: [],
			fieldMappings: [],
			processing: { relationshipIntents: [intent] },
		});
		const restored = hydrateDefinitionInputs(
			{ ...original, relationshipIntents: [] },
			{ value: saved, etag: "draft-2" },
		);
		expect(restored.relationshipIntents).toEqual([intent]);
		expect(restored.implementationInputMode).toBe("");
		expect(definitionInputsOf(restored)).toEqual(saved);
		expect(definitionInputsOf({ ...restored, relationshipIntents: [] })).toBeNull();
	});
	it("an empty relationship collection does not force an empty definition to choose a source", () => {
		expect(
			definitionInputsOf({ ...draft(), implementationInputMode: "", fieldMappings: [], relationshipIntents: [] }),
		).toBeNull();
	});
	it("an explicit relationship clear overrides the committed intent when a mapped draft is reopened", () => {
		const original = { ...draft(), relationshipIntents: [] };
		const saved = definitionInputsOf(original);
		expect(saved?.processing).toHaveProperty("relationshipIntents", []);
		expect(
			hydrateDefinitionInputs({ ...draft(), relationshipIntents: [{} as never] }, { value: saved, etag: "draft-2" })
				.relationshipIntents,
		).toEqual([]);
	});
	it("saves an unbuilt upstream without fabricating an implementation version", () => {
		expect(definitionInputsOf(draft())?.inputs).toEqual([reference]);
	});
	it("projects existing processing pins onto logical identity only", () => {
		const d = draft();
		d.authoringImplementationInputs = [
			{
				...reference,
				implementationRevision: 7,
				implementationChecksum: "b".repeat(64),
				dbtUniqueId: "model.project.upstream",
			},
		];
		expect(definitionInputsOf(d)?.inputs).toEqual([reference]);
	});
	it("rejects a different fixed revision instead of saving another snapshot's checksum", () => {
		const d = draft();
		d.dependsOn = [{ modelSpecId: "upstream", revision: 4 }];
		expect(() => definitionInputsOf(d)).toThrow();
	});
	it("reopens the same logical pin without requiring processing settings", () => {
		const value = definitionInputsOf(draft());
		const restored = hydrateDefinitionInputs(draft(), { value, etag: "v1" });
		expect(definitionInputsOf(restored)).toEqual(value);
		expect(restored.authoringImplementationInputs).toEqual([reference]);
	});
	it("keeps an empty new definition independent of source availability", () => {
		expect(definitionInputsOf({ ...draft(), fieldMappings: [] })).toBeNull();
	});
	it("retains the existing physical binding identity", () => {
		const d = {
			...draft(),
			implementationInputMode: "PHYSICAL_ASSET" as const,
			sourceRefs: [{ sourceBindingId: "binding", resolvedVersion: "v1", sortOrder: 0 }],
			dependsOn: [],
		} as unknown as ModelSpecDraft;
		expect(definitionInputsOf(d)?.inputs).toEqual([{ sourceBindingId: "binding", resolvedVersion: "v1" }]);
	});
	it("does not throw when saving definition for GENERATED PIPELINE_ORCHESTRATION", () => {
		const d = {
			...draft(),
			implementationInputMode: "GENERATED" as const,
			generationStrategyType: "PIPELINE_ORCHESTRATION" as const,
			fieldMappings: [],
			pipeline: {
				version: 1,
				output: "target",
				nodes: [
					{ id: "query_1", kind: "QUERY", inputs: [], config: { sql: "SELECT 1 AS id" } },
					{ id: "target", kind: "TARGET", inputs: ["query_1"], config: { fields: ["id"] } },
				],
			},
			relationshipIntents: [],
		} as unknown as ModelSpecDraft;
		expect(definitionInputsOf(d)).toBeNull();
	});
});
