// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import type { ModelImplementationCapabilities } from "@/features/modeling/contracts/modelImplementationContract";
import {
	deduplicationFromSettings,
	deduplicationIssue,
	modelTransformationSettings,
	renameDeduplicationField,
} from "./modelTransformationSettings";
import type { ModelSpecDraft } from "./modelWorkbenchService";

const rule = () => ({
	orderBy: [{ field: "batch_time", direction: "DESC" as const, nulls: "LAST" as const }],
	tieBreakers: ["row_id"],
});
const draft = () =>
	({
		physicalName: "payment",
		partitionFields: "",
		loadStrategy: "FULL",
		fields: [{ name: "record_id" }, { name: "batch_time" }, { name: "row_id" }],
		fieldMappings: [],
		casts: {},
		filters: [],
		deduplicateBy: ["record_id"],
		deduplication: rule(),
		joins: [],
		groupBy: [],
		aggregations: [],
	}) as unknown as ModelSpecDraft;
describe("canonical transformation settings", () => {
	it("saves and reopens the exact same ordering with existing filters and casts", () => {
		const d = draft();
		d.casts = { batch_time: "timestamp" };
		d.filters = [{ field: "record_id", operator: "IS_NOT_NULL", valueType: "STRING", value: "" }];
		const settings = modelTransformationSettings(d, { retentionDays: 30 });
		expect(settings).toMatchObject({
			deduplicateBy: ["record_id"],
			deduplication: rule(),
			filters: d.filters,
			casts: d.casts,
			retentionDays: 30,
		});
		expect(deduplicationFromSettings(settings)).toEqual(rule());
		expect(d).toEqual({ ...draft(), casts: d.casts, filters: d.filters });
	});
	it("does not mutate the previous persisted ordering on edit", () => {
		const stored = { deduplication: rule() };
		const read = deduplicationFromSettings(stored);
		if (!read) throw new Error("Expected a saved rule");
		read.orderBy[0].direction = "ASC";
		read.tieBreakers[0] = "different";
		expect(stored.deduplication).toEqual(rule());
	});
	it("preserves legacy behavior until explicitly configured and removes an explicitly disabled rule", () => {
		const d = draft();
		d.deduplication = null;
		expect(modelTransformationSettings(d, { deduplication: rule() })).not.toHaveProperty("deduplication");
		expect(deduplicationFromSettings({})).toBeNull();
	});
	it("refuses an execution service that does not advertise the capability", () => {
		expect(() =>
			modelTransformationSettings(draft(), {}, { settingKeys: [] } as unknown as ModelImplementationCapabilities),
		).toThrow("不支持已配置的去重排序");
	});
	it("renames references together with target fields", () => {
		expect(renameDeduplicationField(rule(), "batch_time", "loaded_at")?.orderBy[0].field).toBe("loaded_at");
		expect(renameDeduplicationField(rule(), "row_id", "source_row_id")?.tieBreakers).toEqual(["source_row_id"]);
	});
	it.each(["missingOrder", "missingTie", "unknown", "repeated", "partitionTie", "aggregation"])(
		"rejects %s before saving",
		(kind) => {
			const d = draft();
			const dedup = rule();
			d.deduplication = dedup;
			if (kind === "missingOrder") dedup.orderBy = [];
			if (kind === "missingTie") dedup.tieBreakers = [];
			if (kind === "unknown") dedup.orderBy[0].field = "unknown";
			if (kind === "repeated") dedup.tieBreakers = ["batch_time"];
			if (kind === "partitionTie") dedup.tieBreakers = ["record_id"];
			if (kind === "aggregation")
				d.aggregations = [{ targetField: "record_id", sourceField: "record_id", function: "COUNT", distinct: false }];
			expect(deduplicationIssue(d)).toBeTruthy();
			expect(() => modelTransformationSettings(d, {})).toThrow();
		},
	);

	it("omits empty relationshipIntents and unrelated retained keys for SCHEMA_ONLY models", () => {
		const schemaOnlyDraft = {
			...draft(),
			implementationInputMode: "GENERATED" as const,
			generationStrategyType: "SCHEMA_ONLY" as const,
			deduplicateBy: [],
			deduplication: null,
			relationshipIntents: [],
		} as unknown as ModelSpecDraft;
		expect(modelTransformationSettings(schemaOnlyDraft, { retentionDays: 30 })).toEqual({
			targetPhysicalName: "payment",
			loadStrategy: "FULL",
			partitionFields: [],
		});
	});
});
