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
	}) as unknown as ModelSpecDraft;
describe("definition inputs are logical model references", () => {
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
});
