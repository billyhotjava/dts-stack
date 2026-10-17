import { describe, expect, it } from "vitest";
import { getScreenClassificationErrorMessage } from "./screenClassificationError";

describe("screen classification error messages", () => {
	it.each([
		["PUBLIC", "公开"],
		["INTERNAL", "内部"],
		["SECRET", "秘密"],
		["CONFIDENTIAL", "机密"],
	])("explains the effective %s level without exposing JSON", (level, label) => {
		const message = getScreenClassificationErrorMessage({
			status: 409,
			bodyText: JSON.stringify({
				error: "effective classification cannot be downgraded",
				effectiveClassification: level,
			}),
		});
		expect(message).toBe(
			`密级修改失败：当前大屏有效密级为“${label}”，按现行规则不能降低。请恢复为当前密级或选择更高密级后保存。`,
		);
	});
	it("explains owner-only access", () => {
		expect(getScreenClassificationErrorMessage({ status: 403, bodyText: "" })).toContain("仅大屏所有者可修改密级");
	});
	it.each([400, 409, 503])("does not expose an unknown backend error for status %i", (status) => {
		const message = getScreenClassificationErrorMessage({ status, bodyText: '{"error":"private-table:token"}' });
		expect(message).not.toContain("private-table");
		expect(message).not.toContain("{");
		expect(message).toContain("密级修改失败");
	});
	it.each([
		"",
		"not JSON",
		"null",
		'["SECRET"]',
		'{"error":"effective classification cannot be downgraded","effectiveClassification":"INVALID"}',
	])("handles malformed or unknown response %s", (bodyText) => {
		const message = getScreenClassificationErrorMessage({ status: 409, bodyText });
		expect(message).toContain("刷新大屏");
		expect(message).not.toContain("INVALID");
		expect(message).not.toContain("内部");
	});
	it("gives an input correction for a missing level", () => {
		expect(
			getScreenClassificationErrorMessage({ status: 400, bodyText: '{"error":"classification is required"}' }),
		).toBe("密级修改失败：请选择有效密级后重新保存。");
	});
});
