import { describe, expect, it } from "vitest";
import { isTerminalInstanceStatus, resolveInstanceActionAvailability } from "./opsInstanceActions";

describe("resolveInstanceActionAvailability (S10DC-175)", () => {
	it("hides 终止实例 and 重试 for successful instances", () => {
		expect(resolveInstanceActionAvailability("SUCCESS")).toEqual({ showAbort: false, showRetry: false });
		expect(resolveInstanceActionAvailability("success")).toEqual({ showAbort: false, showRetry: false });
	});

	it("offers 重试 but not 终止实例 for failed instances", () => {
		for (const status of ["FAILED", "ERROR", "TIMED_OUT"]) {
			expect(resolveInstanceActionAvailability(status)).toEqual({ showAbort: false, showRetry: true });
		}
	});

	it("hides both for cancelled instances", () => {
		expect(resolveInstanceActionAvailability("CANCELLED")).toEqual({ showAbort: false, showRetry: false });
	});

	it("keeps 终止实例 for in-flight instances only", () => {
		for (const status of ["RUNNING", "PREPARING", "QUEUED", "SUBMITTED", undefined]) {
			expect(resolveInstanceActionAvailability(status)).toEqual({ showAbort: true, showRetry: false });
			expect(isTerminalInstanceStatus(status)).toBe(false);
		}
	});
});
