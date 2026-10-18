import { describe, expect, it } from "vitest";
import { changeSummaryLines, isReviewableAction } from "./ReverseImportChangeSummary";

describe("re-import change summary (S106 F5-T01)", () => {
	it("describes attribute, field and implementation changes in Chinese", () => {
		expect(
			changeSummaryLines({
				attributes: ["layer", "businessProcessId"],
				fieldsAdded: ["currency"],
				fieldsRemoved: ["legacy"],
				fieldTypesChanged: [{ name: "amount", from: "numeric", to: "numeric(18,2)" }],
				fieldsOtherwiseChanged: ["note"],
				implementationChanged: true,
			}),
		).toEqual([
			"属性：分层、业务过程",
			"新增字段：currency",
			"删除字段：legacy",
			"类型变化：amount numeric→numeric(18,2)",
			"字段说明或角色变化：note",
			"加工逻辑（SQL、宏或配置）已变化",
		]);
	});

	it("shows nothing for unchanged models and hides only SKIP when filtering", () => {
		expect(changeSummaryLines(null)).toEqual([]);
		expect(isReviewableAction("SKIP")).toBe(false);
		expect(["CREATE", "UPDATE", "CONFLICT", "BLOCKED"].every(isReviewableAction)).toBe(true);
	});
});
