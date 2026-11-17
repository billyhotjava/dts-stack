import { applyMetadataDefinition } from "./modelMetadataDraft";
import { validateModelDraftSaveInput } from "./modelDraftSaveValidation";
// @vitest-environment jsdom
import { beforeEach, expect, it, vi } from "vitest";
import api from "@/api/apiClient";

vi.mock("@/api/apiClient", () => ({ default: { put: vi.fn() } }));

import { saveModelImplementation, validateModelImplementation } from "@/api/modelImplementationApi";
import { saveModelDraftOperation } from "@/api/modelSpecApi";
import {
	saveExistingModelDefinition,
	saveModelDefinitionDraft,
	validateModelDefinitionInput,
} from "./modelDefinitionCreation";
import { modelDraftToUpdateCommand, validateModelDraftInput, type ModelSpecDraft } from "./modelWorkbenchService";

vi.mock("@/api/dimensionDefinitionApi", () => ({
	confirmDimensionDefinition: vi.fn(),
	createDimensionDefinition: vi.fn(),
	listDimensionDefinitions: vi.fn(),
	updateDimensionDefinition: vi.fn(),
}));
vi.mock("@/api/dataMartApi", () => ({ listDataMarts: vi.fn() }));
vi.mock("@/api/modelingStandardsApi", () => ({ listModelFieldStandardOptions: vi.fn() }));
vi.mock("@/api/modelImplementationApi", () => ({
	getModelImplementationCapabilities: vi.fn(),
	saveModelImplementation: vi.fn(),
	validateModelImplementation: vi.fn(),
}));
vi.mock("@/api/modelSpecApi", () => ({
	getModelLifecycle: vi.fn(),
	listModelSpecs: vi.fn(),
	updateModelSpec: vi.fn(),
	createModelSpec: vi.fn(),
	saveModelDraftOperation: vi.fn(),
}));
vi.mock("@/api/subjectDomainApi", () => ({ listSubjectDomains: vi.fn() }));
vi.mock("@/api/services/catalogDomainService", () => ({ default: { list: vi.fn() } }));
vi.mock("@/api/services/modelingImportContextService", () => ({
	collectCurrentWarehousePlanSources: vi.fn(),
	resolveDefaultModelingContextId: vi.fn(),
}));
vi.mock("@/api/warehouseLayerApi", () => ({ listWarehouseLayers: vi.fn() }));

const makeDraft = (patch: Partial<ModelSpecDraft> = {}): ModelSpecDraft => ({
	createKind: "dimension-table",
	base: null,
	planId: "plan-1",
	domainId: "finance",
	name: "预算科目表",
	description: "统一维护预算科目",
	physicalName: "dim_budget_account",
	materialization: "table",
	grainStatement: "",
	fields: [
		{
			name: "subject_code",
			displayName: "科目编码",
			dataType: "STRING",
			nullable: false,
			role: "KEY",
			dimensionAttributeCode: "SUBJECT_CODE",
		},
	],
	partitionFields: "",
	loadStrategy: "FULL",
	scdType: "TYPE1",
	reuseScope: "DOMAIN",
	dimensionDefinitionId: "dimension-1",
	standardBindings: [],
	warehouseLayerCode: "DWD",
	implementationMode: "DESIGNER_GENERATED",
	implementationBase: null,
	implementationInputMode: "",
	generationStrategyType: "",
	implementationIdempotencyKey: "implementation-draft-1",
	creationOperationId: "create-draft-1",
	fieldMappings: [],
	casts: {},
	filters: [],
	deduplicateBy: [],
	joins: [],
	groupBy: [],
	aggregations: [],
	sourceRefs: [],
	dependsOn: [],
	dimensionRefs: [],
	factShape: "",
	timeSemanticsType: "",
	timeSemanticsFields: [],
	consumptionScenario: "",
	...patch,
});

const context = { ownerId: "owner-1", dimensionDefinitions: [] };
it("creates a department dimension without fetching or binding a shared definition", async () => {
    const draft = makeDraft({ dimensionDefinitionId: "", planId: "10000000-0000-0000-0000-000000000001", domainId: "20000000-0000-0000-0000-000000000001" });
    await saveModelDefinitionDraft(draft, context);
    expect(saveModelDraftOperation).toHaveBeenCalledWith(expect.objectContaining({
        create: expect.objectContaining({ modelType: "DIMENSION", planId: draft.planId }),
    }));
    const request = vi.mocked(saveModelDraftOperation).mock.calls[0][0];
    expect(request.create).not.toHaveProperty("dimensionDefinitionRef");
});
const definition = (createKind: "summary" | "application" = "summary") =>
	makeDraft({
		createKind,
		planId: "10000000-0000-0000-0000-000000000001",
		domainId: "20000000-0000-0000-0000-000000000001",
		warehouseLayerCode: createKind === "summary" ? "DWS" : "ADS",
		grainStatement: "一个项目一行",
		physicalName: "",
		name: "项目汇总",
		consumptionScenario: createKind === "application" ? "项目分析" : "",
		dataMartId: "30000000-0000-0000-0000-000000000001",
		subjectDomainId: "40000000-0000-0000-0000-000000000001",
		fields: [{ name: "project_id", dataType: "STRING", role: "KEY", nullable: false }],
		dimensionDefinitionId: "",
	});
beforeEach(() => {
	vi.clearAllMocks();
	vi.mocked(saveModelDraftOperation).mockResolvedValue({ model: { id: "created" }, implementation: null } as Awaited<
		ReturnType<typeof saveModelDraftOperation>
	>);
});
it.each(["summary", "application"] as const)("saves %s design without implementation or upstream", async (kind) => {
	const draft = definition(kind);
	expect(validateModelDefinitionInput(draft)).toEqual({});
	await saveModelDefinitionDraft(draft, context);
	expect(saveModelDraftOperation).toHaveBeenCalledWith(
		expect.objectContaining({
			saveMode: "DEFINITION_ONLY",
			implementation: null,
			modelSpec: expect.objectContaining({ dependsOn: [], name: "项目汇总" }),
		}),
	);
	expect(saveModelImplementation).not.toHaveBeenCalled();
	expect(validateModelImplementation).not.toHaveBeenCalled();
});
it("retains logical validation and never sends invalid fields", async () => {
	const draft = { ...definition(), fields: [] };
	expect(validateModelDefinitionInput(draft).fields).toBeTruthy();
	await expect(saveModelDefinitionDraft(draft, context)).rejects.toThrow("至少添加一个字段");
	expect(saveModelDraftOperation).not.toHaveBeenCalled();
});
it("saves an ODS definition without creating an ingestion or implementation", async () => {
	const draft = {
		...definition(),
		createKind: "source" as const,
		warehouseLayerCode: "ODS",
		dataMartId: "",
		subjectDomainId: "",
	};
	expect(validateModelDefinitionInput(draft)).toEqual({});
	await saveModelDefinitionDraft(draft, context);
	expect(saveModelDraftOperation).toHaveBeenCalledWith(
		expect.objectContaining({
			saveMode: "DEFINITION_ONLY",
			implementation: null,
			modelSpec: expect.objectContaining({ modelType: "SOURCE", layer: "ODS", sourceRefs: [], dependsOn: [] }),
		}),
	);
	expect(saveModelImplementation).not.toHaveBeenCalled();
	expect(validateModelImplementation).not.toHaveBeenCalled();
});
it("does not waive malformed upstream references", async () => {
	await expect(
		saveModelDefinitionDraft({ ...definition(), dependsOn: [{ modelSpecId: "bad", revision: 0 }] }, context),
	).rejects.toThrow();
	expect(saveModelDraftOperation).not.toHaveBeenCalled();
});
it("retains operation identity and input through a failed request and retry", async () => {
	const draft = definition();
	const original = JSON.stringify(draft);
	vi.mocked(saveModelDraftOperation).mockRejectedValueOnce(new Error("offline"));
	await expect(saveModelDefinitionDraft(draft, context)).rejects.toThrow("offline");
	await saveModelDefinitionDraft(draft, context);
	const calls = vi.mocked(saveModelDraftOperation).mock.calls;
	expect(calls[0][0]).toEqual(calls[1][0]);
	expect(JSON.stringify(draft)).toBe(original);
});
it("rejects existing models in the creation-only path", async () => {
	await expect(
		saveModelDefinitionDraft({ ...definition(), base: { id: "existing" } as ModelSpecDraft["base"] }, context),
	).rejects.toThrow("新建模型");
	expect(saveModelDraftOperation).not.toHaveBeenCalled();
});

it("existing definition uses the loaded canonical revision and does not write implementation", async () => {
	const base = {
		id: "10000000-0000-0000-0000-000000000002",
		compatibilityMode: "CANONICAL",
		revision: 3,
		checksum: "abc",
		status: "DRAFT",
	} as any;
	const draft = { ...definition(), base };
	vi.mocked(api.put).mockResolvedValue({ model: { ...base, revision: 4 }, definitionInputs: null });
	await saveExistingModelDefinition(draft, context);
	expect(api.put).toHaveBeenCalledWith(
		expect.objectContaining({
			url: expect.stringContaining("/definition"),
			headers: { "If-Match": expect.stringContaining(":3:abc") },
		}),
	);
	expect(saveModelImplementation).not.toHaveBeenCalled();
	vi.mocked(api.put).mockRejectedValueOnce(new Error("conflict"));
	await expect(saveExistingModelDefinition(draft, context)).rejects.toThrow("conflict");
	expect(draft.base.revision).toBe(3);
});

it("atomically saves and returns definition inputs for an existing draft", async () => {
	const base: any = {
		id: "10000000-0000-0000-0000-000000000002",
		compatibilityMode: "CANONICAL",
		revision: 3,
		checksum: "abc",
		status: "DRAFT",
	};
	const sourceBindingId = "70000000-0000-0000-0000-000000000001";
	const draft = {
		...definition(),
		base,
		definitionInputsEtag: "inputs-1",
		implementationInputMode: "PHYSICAL_ASSET" as const,
		sourceRefs: [
			{
				kind: "TABLE" as const,
				ref: "source",
				layer: "ODS" as const,
				role: "PRIMARY" as const,
				sortOrder: 0,
				sourceBindingId,
				resolvedVersion: "v1",
			},
		],
		fieldMappings: [{ targetField: "project_id", sourceField: "src_0.source_project_id" }],
	};
	const savedInputs = {
		etag: "inputs-2",
		value: {
			schemaVersion: 2,
			processing: {},
			inputMode: "PHYSICAL_ASSET",
			inputs: [{ sourceBindingId, resolvedVersion: "v1" }],
			fieldMappings: draft.fieldMappings,
		},
	};
	vi.mocked(api.put).mockResolvedValue({ model: { ...base, revision: 4 }, definitionInputs: savedInputs });
	const saved = await saveExistingModelDefinition(draft, context);
	expect(api.put).toHaveBeenCalledWith(
		expect.objectContaining({
			url: expect.stringContaining("/definition-inputs"),
			data: expect.objectContaining({ expectedInputsEtag: "inputs-1", inputs: savedInputs.value }),
		}),
	);
	expect(saved.definitionInputs).toEqual(savedInputs);
	expect(saved.model.revision).toBe(4);
	expect(draft.definitionInputsEtag).toBe("inputs-1");
});
it("includes unsaved mappings in the first atomic definition operation", async () => {
	const sourceBindingId = "70000000-0000-0000-0000-000000000001";
	const draft = {
		...definition(),
		createKind: "dimension-table" as const,
		warehouseLayerCode: "DWD",
		dimensionDefinitionId: "50000000-0000-0000-0000-000000000001",
		implementationInputMode: "PHYSICAL_ASSET" as const,
		sourceRefs: [
			{
				kind: "TABLE" as const,
				ref: "source",
				layer: "ODS" as const,
				role: "PRIMARY" as const,
				sortOrder: 0,
				sourceBindingId,
				resolvedVersion: "v1",
			},
		],
		fieldMappings: [{ targetField: "project_id", sourceField: "src_0.source_project_id" }],
	};
	await saveModelDefinitionDraft(draft, {
		...context,
		dimensionDefinitions: [{ id: draft.dimensionDefinitionId, revision: 1 } as any],
	});
	expect(saveModelDraftOperation).toHaveBeenCalledWith(
		expect.objectContaining({
			definitionInputs: expect.objectContaining({
				inputs: [{ sourceBindingId, resolvedVersion: "v1" }],
				fieldMappings: draft.fieldMappings,
			}),
		}),
	);
});

it("accepts source-free structure generation without losing logical dependencies", () => {
	const draft = makeDraft({
		...definition(),
		implementationInputMode: "GENERATED",
		generationStrategyType: "SCHEMA_ONLY",
		physicalName: "dws_schema_test",
		dependsOn: [{ modelSpecId: "60000000-0000-0000-0000-000000000001", revision: 2 }],
	});
	expect(validateModelDraftInput(draft).implementationInputMode).toBeUndefined();
	expect(modelDraftToUpdateCommand(draft).dependsOn).toEqual(draft.dependsOn);
	expect(validateModelDraftInput({ ...draft, materialization: "view" }).implementationInputMode).toContain("普通表");
	expect(
		validateModelDraftInput({ ...draft, fieldMappings: [{ sourceField: "id", targetField: "project_id" }] })
			.implementationInputMode,
	).toContain("空的映射");
});
it("never serializes the structure generator as a dimension business generation strategy", () => {
	const draft = makeDraft({ implementationInputMode: "GENERATED", generationStrategyType: "SCHEMA_ONLY" });
	expect(modelDraftToUpdateCommand(draft).generationStrategy).toBeNull();
});

it("saves the first model without a context preflight and retains retry identity", async () => {
	const draft = { ...definition(), planId: "" };
	const before = JSON.stringify(draft);
	vi.mocked(saveModelDraftOperation).mockRejectedValueOnce(new Error("save failed"));
	await expect(saveModelDefinitionDraft(draft, context)).rejects.toThrow("save failed");
	await saveModelDefinitionDraft(draft, context);
	const calls = vi.mocked(saveModelDraftOperation).mock.calls;
	expect(calls).toHaveLength(2);
	expect(calls[0][0]).toEqual(calls[1][0]);
	expect(calls[0][0].create.planId).toBe("");
	expect(JSON.stringify(draft)).toBe(before);
});

it("does not replace an explicitly malformed context", async () => {
	await expect(saveModelDefinitionDraft({ ...definition(), planId: "invalid" }, context)).rejects.toThrow();
	expect(saveModelDraftOperation).not.toHaveBeenCalled();
});

it("saves an unbound ODS definition while keeping complete-design checks separate", async () => {
	const draft = {
		...definition(),
		createKind: "source" as const,
		warehouseLayerCode: "ODS",
		domainId: "",
		dataMartId: "",
		subjectDomainId: "",
		name: "原始台账",
		physicalName: "",
	};
	expect(validateModelDefinitionInput(draft)).toEqual({});
	await saveModelDefinitionDraft(draft, context);
	expect(saveModelDraftOperation).toHaveBeenCalledWith(
		expect.objectContaining({
			saveMode: "DEFINITION_ONLY",
			implementation: null,
			modelSpec: expect.objectContaining({ domainId: "", modelType: "SOURCE", layer: "ODS" }),
		}),
	);
	expect(validateModelDraftInput(draft).domainId).toBe("请选择数据域");
});
it("draft-save validation defers absent ownership but retains malformed supplied fields", () => {
	const draft = { ...definition(), createKind: "source" as const, warehouseLayerCode: "ODS", domainId: "" };
	expect(validateModelDraftSaveInput(draft).domainId).toBeUndefined();
	expect(validateModelDraftSaveInput({ ...draft, domainId: "not-a-domain-id" }).domainId).toBeTruthy();
	expect(validateModelDefinitionInput({ ...draft, fields: [] }).fields).toBeTruthy();
});

it("imports department dimension metadata while legacy shared definitions are retired", async () => {
    const draft = makeDraft({ dimensionDefinitionId: "old-retired", planId: "10000000-0000-0000-0000-000000000001", domainId: "20000000-0000-0000-0000-000000000001", grainStatement: "一个科目一行" });
    const context = {dimensions:[{id:"old-retired",status:"RETIRED"}]} as any;
    await applyMetadataDefinition({metricRefs:[]} as any,draft,context,"owner");
    expect(vi.mocked(saveModelDraftOperation).mock.calls[0][0].create).not.toHaveProperty("dimensionDefinitionRef");
});
