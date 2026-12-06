import { beforeEach, describe, expect, it, vi } from "vitest";

const apiClientMocks = vi.hoisted(() => ({
	get: vi.fn(),
	post: vi.fn(),
	put: vi.fn(),
	delete: vi.fn(),
}));

vi.mock("@/api/apiClient", () => ({
	default: apiClientMocks,
}));

import {
	exportFillRecords,
	exportFillRecordsCsv,
	getFillSummary,
	queryFillRecords,
} from "./fillingApi";

describe("fillingApi (T025 Tab 4 query & blob export contracts)", () => {
	beforeEach(() => {
		vi.clearAllMocks();
		apiClientMocks.get.mockResolvedValue({});
	});

	it("sends trimmed period, dept, and keyword to /filling/summary (normalizing periodKey -> period)", async () => {
		await getFillSummary({
			formId: "form-1",
			periodKey: " 2026-12 ",
			dept: " D01 ",
			keyword: " 预算 ",
		});

		expect(apiClientMocks.get).toHaveBeenCalledWith({
			url: "/filling/summary",
			params: {
				formId: "form-1",
				period: "2026-12",
				dept: "D01",
				keyword: "预算",
			},
		});
	});

	it("omits empty filter params on getFillSummary", async () => {
		await getFillSummary({
			formId: "form-1",
			period: "   ",
			dept: "",
			keyword: undefined,
		});

		expect(apiClientMocks.get).toHaveBeenCalledWith({
			url: "/filling/summary",
			params: {
				formId: "form-1",
			},
		});
	});

	it("forwards periodKey, dept, keyword, and limit to /filling/records", async () => {
		await queryFillRecords({
			formId: "form-1",
			periodKey: "2026-12",
			dept: "D01",
			keyword: "预算",
			limit: 200,
		});

		expect(apiClientMocks.get).toHaveBeenCalledWith({
			url: "/filling/records",
			params: {
				formId: "form-1",
				periodKey: "2026-12",
				dept: "D01",
				keyword: "预算",
				limit: 200,
			},
		});
	});

	it("supports object filter params with responseType blob on exportFillRecords and exportFillRecordsCsv", async () => {
		await exportFillRecords("form/1", {
			periodKey: " 2026-12 ",
			dept: " D01 ",
			keyword: " 预算 ",
		});

		expect(apiClientMocks.get).toHaveBeenCalledWith({
			url: "/filling/forms/form%2F1/export.xlsx",
			params: {
				periodKey: "2026-12",
				dept: "D01",
				keyword: "预算",
			},
			responseType: "blob",
		});

		await exportFillRecordsCsv("form/1", {
			period: " 2026-11 ",
			dept: " D02 ",
			keyword: " 专项 ",
		});

		expect(apiClientMocks.get).toHaveBeenCalledWith({
			url: "/filling/forms/form%2F1/export.csv",
			params: {
				periodKey: "2026-11",
				dept: "D02",
				keyword: "专项",
			},
			responseType: "blob",
		});
	});
});
