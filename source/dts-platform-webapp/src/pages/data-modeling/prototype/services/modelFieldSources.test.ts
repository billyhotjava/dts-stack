import { reconcileModelInputIdentity } from "./modelInputIdentity";
// @vitest-environment jsdom
import { describe, expect, it, vi } from "vitest";
import { mergeImportedFields, removeFieldReferences } from "./modelFieldSources";

vi.mock("@/api/apiClient", () => ({ default: { get: vi.fn(), post: vi.fn() } }));

describe("field source drafts", () => {
	it("skips conflicts case insensitively and preserves business configuration on explicit update", () => {
		const fields = [
			{
				name: "customer_id",
				displayName: "客户",
				dataType: "STRING",
				nullable: false,
				role: "BUSINESS_KEY",
				securityLevel: "SECRET",
			},
		];
		const incoming = [
			{
				name: "CUSTOMER_ID",
				displayName: "来源",
				dataType: "BIGINT",
				nullable: true,
				role: "ATTRIBUTE",
				securityLevel: "INTERNAL",
			},
		];
		expect(mergeImportedFields(fields as any, incoming as any, "skip")).toEqual(fields);
		const updated = mergeImportedFields(fields as any, incoming as any, "update");
		expect(updated[0]).toMatchObject({
			name: "customer_id",
			role: "BUSINESS_KEY",
			securityLevel: "SECRET",
			dataType: "BIGINT",
			nullable: true,
		});
		expect(fields[0].dataType).toBe("STRING");
	});
	it("rejects duplicate renamed imports and discards blank placeholders only on apply", () => {
		expect(() => mergeImportedFields([], [{ name: "id" }, { name: "ID" }] as any, "skip")).toThrow();
		expect(mergeImportedFields([{ name: "", displayName: "" }] as any, [{ name: "id" }] as any, "skip")).toHaveLength(
			1,
		);
	});
	it("keeps stable source identity when source ordering changes", () => {
		const before: any = {
			implementationInputMode: "PHYSICAL_ASSET",
			sourceRefs: [{ sourceBindingId: "a" }, { sourceBindingId: "b" }],
			fieldMappings: [{ targetField: "customer", sourceField: "src_0.id" }],
			aggregations: [],
			filters: [],
			joins: [],
		};
		const after = { ...before, sourceRefs: [{ sourceBindingId: "b" }, { sourceBindingId: "a" }] };
		expect(reconcileModelInputIdentity(before, after).fieldMappings).toEqual([
			{ targetField: "customer", sourceField: "src_1.id" },
		]);
		expect(reconcileModelInputIdentity(before, { ...before, sourceRefs: [] }).fieldMappings[0].sourceField).toBe(
			"src_2147483647.id",
		);
	});
	it("removes dependent references to deleted target fields", () => {
		const draft: any = {
			fields: [{ name: "keep" }],
			fieldMappings: [{ targetField: "gone", sourceField: "src_0.id" }],
			casts: { gone: "INT" },
			filters: [{ field: "gone" }],
			groupBy: ["gone"],
			deduplicateBy: ["gone"],
			aggregations: [{ targetField: "gone", sourceField: "keep" }],
		};
		expect(removeFieldReferences(draft, "gone")).toMatchObject({
			fieldMappings: [],
			casts: {},
			filters: [],
			groupBy: [],
			deduplicateBy: [],
			aggregations: [],
		});
	});
});
