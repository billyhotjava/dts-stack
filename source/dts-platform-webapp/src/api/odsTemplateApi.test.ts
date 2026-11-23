import { afterEach, describe, expect, it, vi } from "vitest";

const { get } = vi.hoisted(() => ({ get: vi.fn() }));
vi.mock("./apiClient", () => ({ default: { get } }));

import { getOdsTemplateRevision, type OdsTemplateRef } from "./odsTemplateApi";

const ref: OdsTemplateRef = {
	templateId: "tpl-1",
	templateCode: "ods_contract",
	tableName: "public.ods_contract",
	revision: 2,
};

describe("saved ODS template revision", () => {
	afterEach(() => get.mockReset());

	it("loads only the saved template and revision", async () => {
		get.mockResolvedValue({
			data: [
				{ templateId: "tpl-1", revision: 3, tableName: "ods_latest", columns: [] },
				{ templateId: "tpl-2", revision: 2, tableName: "ods_other", columns: [] },
				{
					id: "revision-row-2",
					templateId: "tpl-1",
					revision: 2,
					schemaName: "public",
					tableName: "ods_contract",
					columns: [{ name: " resp_person ", label: "负责人", dataType: "varchar", length: 500 }],
				},
			],
		});

		await expect(getOdsTemplateRevision(ref)).resolves.toMatchObject({
			id: "tpl-1",
			code: "ods_contract",
			revision: 2,
			schemaName: "public",
			tableName: "ods_contract",
			columns: [{ name: "resp_person", label: "负责人", dataType: "varchar", length: 500 }],
		});
		expect(get).toHaveBeenCalledWith({
			url: "/modeling/ods-templates/tpl-1/revisions",
			_skipErrorToast: true,
		});
	});

	it("returns no matching snapshot when the saved revision is absent", async () => {
		get.mockResolvedValue([{ templateId: "tpl-1", revision: 3, tableName: "ods_latest" }]);

		await expect(getOdsTemplateRevision(ref)).resolves.toBeNull();
	});

	it("reports an invalid response rather than treating it as absent history", async () => {
		get.mockResolvedValue({ data: null });

		await expect(getOdsTemplateRevision(ref)).rejects.toThrow("ODS 模板版本数据无效");
	});
});
