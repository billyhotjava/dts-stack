import { beforeEach, expect, it, vi } from "vitest";
import { saveStandardMapping } from "./standardsProjectionService";

const api = vi.hoisted(() => ({ models: vi.fn(), standards: vi.fn(), update: vi.fn() }));
vi.mock("@/api/modelingStandardsApi", () => ({ listMetadataStandards: api.standards }));
vi.mock("@/api/modelSpecApi", () => ({ listModelSpecs: api.models, updateModelSpec: api.update }));

beforeEach(() => {
	vi.clearAllMocks();
	api.models.mockResolvedValue([
		{
			id: "model-1",
			contractVersion: 2,
			compatibilityMode: "CANONICAL",
			status: "DRAFT",
			fields: [{ name: "amount", dataType: "DECIMAL(18,2)" }],
			standardBindings: [],
		},
	]);
	api.standards.mockResolvedValue([
		{ id: "standard-1", fieldNameEn: "amount", fieldNameCn: "金额", dataType: "INTEGER", version: 2 },
	]);
});

it("rejects an incompatible field standard before modifying a model", async () => {
	await expect(
		saveStandardMapping({ modelId: "model-1", fieldName: "amount", standardId: "standard-1" }),
	).rejects.toThrow("数据类型不匹配");
	expect(api.update).not.toHaveBeenCalled();
});

it("allows equivalent text types and pins the selected standard version", async () => {
	api.models.mockResolvedValue([
		{
			id: "model-1",
			contractVersion: 2,
			compatibilityMode: "CANONICAL",
			status: "DRAFT",
			fields: [{ name: "amount", dataType: "VARCHAR(64)" }],
			standardBindings: [],
		},
	]);
	api.standards.mockResolvedValue([{ id: "standard-1", fieldNameEn: "amount", dataType: "STRING", version: 2 }]);
	await saveStandardMapping({ modelId: "model-1", fieldName: "amount", standardId: "standard-1" });
	expect(api.update).toHaveBeenCalledWith(
		expect.anything(),
		expect.objectContaining({
			standardBindings: [
				expect.objectContaining({ fieldName: "amount", standardElementId: "standard-1", standardElementVersion: 2 }),
			],
		}),
	);
});
