import { describe, expect, it } from "vitest";
import { EXECUTOR_COUNT_MISSING, formatExecutorCount, rejectedRowsNotice } from "./executionRowStats";

describe("executionRowStats", () => {
	it("shows executor counts and only falls back when the executor reported nothing", () => {
		expect(formatExecutorCount(undefined)).toBe(EXECUTOR_COUNT_MISSING);
		expect(formatExecutorCount(null)).toBe(EXECUTOR_COUNT_MISSING);
		expect(formatExecutorCount(0)).toBe("0");
		expect(formatExecutorCount(14)).toBe("14");
	});

	it("surfaces rejected dirty rows instead of a silent success (S10DC-168)", () => {
		const notice = rejectedRowsNotice({ status: "failed", rowsRead: 14, rowsWritten: 6, rowsFailed: 8 });
		expect(notice).toContain("拒绝 8 行脏数据");
		expect(notice).toContain("读取 14 行");
		expect(notice).toContain("写入 6 行");
		expect(notice).toContain("The dirty data");
	});

	it("stays quiet when nothing was rejected or the executor reported no statistics", () => {
		expect(rejectedRowsNotice({ status: "success", rowsRead: 14, rowsWritten: 14, rowsFailed: 0 })).toBeNull();
		expect(rejectedRowsNotice({ status: "success" })).toBeNull();
		expect(rejectedRowsNotice(null)).toBeNull();
	});
});
