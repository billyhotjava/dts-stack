// @vitest-environment jsdom
import type { AxiosAdapter, InternalAxiosRequestConfig } from "axios";
import { describe, expect, it } from "vitest";
import api from "./apiClient";

const respond =
	(status: number, data: unknown): AxiosAdapter =>
	async (config: InternalAxiosRequestConfig) => ({ status, statusText: "", data, headers: {}, config });

describe("apiClient response envelope handling", () => {
	it("resolves 204 No Content deletes instead of reporting a request failure", async () => {
		await expect(
			api.delete({
				url: "/modeling/warehouse-layers/TEST_ODS",
				adapter: respond(204, ""),
				_skipErrorToast: true,
			} as never),
		).resolves.toBeUndefined();
	});

	it("still rejects an empty body on other success statuses", async () => {
		await expect(
			api.get({ url: "/modeling/warehouse-layers", adapter: respond(200, ""), _skipErrorToast: true } as never),
		).rejects.toThrow();
	});

	it("still unwraps the standard envelope", async () => {
		await expect(
			api.get({ url: "/modeling/warehouse-layers", adapter: respond(200, { status: 200, data: [1] }) } as never),
		).resolves.toEqual([1]);
	});
});
