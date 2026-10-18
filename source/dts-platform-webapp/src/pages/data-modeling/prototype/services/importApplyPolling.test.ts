// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from "vitest";
import { followApplyResult } from "./importApplyPolling";

const api = vi.hoisted(() => ({ get: vi.fn() }));
vi.mock("@/api/modelSpecImportApi", () => ({ getModelSpecImportApplyResult: api.get }));

const running = { status: "RUNNING", attemptId: "a" };
const success = { status: "SUCCESS", attemptId: "a" };

describe("apply polling recovery (S106 R08)", () => {
	beforeEach(() => vi.resetAllMocks());

	it("retries a transient failure and follows progress through a terminal result", async () => {
		api.get
			.mockRejectedValueOnce(new Error("network unavailable"))
			.mockResolvedValueOnce(running)
			.mockResolvedValueOnce(success);
		const onResult = vi.fn();
		const onError = vi.fn();
		const sleep = vi.fn().mockResolvedValue(undefined);
		await followApplyResult("run", { onResult, onError, sleep });
		expect(api.get).toHaveBeenCalledTimes(3);
		expect(api.get).toHaveBeenCalledWith("run");
		expect(onError).toHaveBeenCalledTimes(1);
		expect(onResult.mock.calls.map(([result]) => result.status)).toEqual(["RUNNING", "SUCCESS"]);
		expect(sleep).toHaveBeenCalledTimes(3);
	});

	it("stops on permission loss instead of retrying indefinitely", async () => {
		api.get.mockRejectedValue({ response: { status: 403 } });
		const onError = vi.fn();
		await followApplyResult("run", { onResult: vi.fn(), onError, sleep: async () => {} });
		expect(api.get).toHaveBeenCalledTimes(1);
		expect(onError).toHaveBeenCalledTimes(1);
	});

	it("does not request again after the page is unmounted while waiting", async () => {
		let stopped = false;
		await followApplyResult("run", {
			onResult: vi.fn(),
			isStopped: () => stopped,
			sleep: async () => {
				stopped = true;
			},
		});
		expect(api.get).not.toHaveBeenCalled();
	});

	it("ignores a result that arrives after the page is unmounted", async () => {
		let stopped = false;
		api.get.mockImplementation(async () => {
			stopped = true;
			return success;
		});
		const onResult = vi.fn();
		await followApplyResult("run", { onResult, isStopped: () => stopped, sleep: async () => {} });
		expect(onResult).not.toHaveBeenCalled();
	});
});
