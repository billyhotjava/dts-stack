// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { expressionFromSteps, expressionSteps, fieldExpressionIssue } from "./services/modelFieldExpressions";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

const draft = (format: string, dataType: string, cast?: string) =>
	({
		fields: [{ name: "event_time", dataType }],
		fieldMappings: [{ sourceField: "source_time", targetField: "event_time" }],
		casts: cast ? { source_time: cast } : {},
		aggregations: [],
		implementationInputMode: "PHYSICAL_ASSET",
		fieldExpressions: {
			version: 1,
			fields: [
				{
					targetField: "event_time",
					expression: expressionFromSteps([{ function: "PARSE_TIMESTAMP", value: format }]),
				},
			],
		},
	}) as unknown as ModelSpecDraft;

describe("timestamp text configuration", () => {
	it.each(["LOCAL_ISO", "LOCAL_SLASH", "ISO_OFFSET"])("round-trips the explicit %s format", (format) => {
		const steps = [{ function: "TRIM" }, { function: "PARSE_TIMESTAMP", value: format }];
		expect(expressionSteps(expressionFromSteps(steps))).toEqual(steps);
	});
	it("keeps local and offset time contracts separate", () => {
		expect(fieldExpressionIssue(draft("LOCAL_ISO", "timestamp"))).toBeNull();
		expect(fieldExpressionIssue(draft("ISO_OFFSET", "timestamptz"))).toBeNull();
		expect(fieldExpressionIssue(draft("ISO_OFFSET", "text"))).toBeNull();
		expect(fieldExpressionIssue(draft("LOCAL_ISO", "timestamptz"))).toContain("时区");
		expect(fieldExpressionIssue(draft("ISO_OFFSET", "timestamp"))).toContain("时区");
		expect(fieldExpressionIssue(draft("ISO_OFFSET", "text", "timestamp"))).toContain("时区");
	});
	it("preserves unknown formats without converting them to an editable known rule", () => {
		expect(expressionSteps(expressionFromSteps([{ function: "PARSE_TIMESTAMP", value: "UNKNOWN" }]))).toBeNull();
	});
});
