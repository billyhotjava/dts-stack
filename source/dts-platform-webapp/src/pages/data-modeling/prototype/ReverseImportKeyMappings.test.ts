import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { EMPTY_IMPORT_DEFAULTS } from "./ReverseImportBatchSettings";
import {
	applyKeyMappings,
	effectiveDomainMappings,
	keyMappingOptions,
	packageGroupKeys,
	previewKeyMappings,
	reconcileKeyMappingsWithBatchChange,
	rememberedKeyToken,
	retainAvailableKeyMappings,
	splitRememberedKeyMappings,
} from "./ReverseImportKeyMappings";

const model = (id: string, modelType: string, domainCode: string, keys: Record<string, string> = {}) => ({
	dbtUniqueId: id,
	name: id,
	columns: [{ name: "id" }, { name: "amount" }],
	semantics: { modelType, domainCode, groupKeys: keys },
});

const inspection = {
	package: {
		models: [
			model("model.p.fact_budget", "FACT", "FINANCE", { businessProcessKey: "BUDGET" }),
			model("model.p.fact_cost", "FACT", "FINANCE", { businessProcessKey: "BUDGET" }),
			model("model.p.app_board", "APPLICATION", "PROJECT", { dataMartKey: "PM", subjectDomainKey: "COST" }),
		],
	},
} as unknown as DbtArchiveInspection;

const context = {
	domains: [{ domainId: "d-fin", name: "财务", code: "FINANCE" }],
	businessProcesses: [{ id: "bp-1", name: "预算", processId: "BP1" }],
	dataMarts: [{ id: "mart-1", name: "项目集市", code: "PM" }],
	subjectDomains: [{ id: "sub-1", name: "成本", code: "COST" }],
} as never;

describe("package group key mapping (S106 F2-T01)", () => {
	it("lists each key once with the number of models that carry it", () => {
		expect(packageGroupKeys(inspection)).toEqual([
			{ type: "DOMAIN", key: "FINANCE", models: 2 },
			{ type: "DOMAIN", key: "PROJECT", models: 1 },
			{ type: "BUSINESS_PROCESS", key: "BUDGET", models: 2 },
			{ type: "DATA_MART", key: "PM", models: 1 },
			{ type: "SUBJECT_DOMAIN", key: "COST", models: 1 },
		]);
	});

	it("applies item override > key mapping > whole-package default", () => {
		const effective = {
			"model.p.fact_budget": {
				modelUniqueId: "model.p.fact_budget",
				modelType: "FACT",
				businessProcessId: "bp-default",
			},
			"model.p.fact_cost": { modelUniqueId: "model.p.fact_cost", modelType: "FACT", businessProcessId: "bp-custom" },
			"model.p.app_board": { modelUniqueId: "model.p.app_board", modelType: "APPLICATION" },
		};
		const result = applyKeyMappings(
			inspection,
			effective,
			{ BUSINESS_PROCESS: { BUDGET: "bp-1" }, DATA_MART: { PM: "mart-1" }, SUBJECT_DOMAIN: { COST: "sub-1" } },
			["model.p.fact_cost"],
		);

		expect(result["model.p.fact_budget"].businessProcessId).toBe("bp-1");
		expect(result["model.p.fact_cost"].businessProcessId).toBe("bp-custom");
		expect(result["model.p.app_board"]).toMatchObject({ dataMartId: "mart-1", subjectDomainId: "sub-1" });
	});

	it("never fills a key from a same-named target object", () => {
		const effective = {
			"model.p.fact_budget": { modelUniqueId: "model.p.fact_budget", modelType: "FACT" },
		};
		const result = applyKeyMappings(inspection, effective, {}, []);

		expect(result["model.p.fact_budget"].businessProcessId).toBeUndefined();
		expect(effectiveDomainMappings(["FINANCE", "PROJECT"], {}, {})).toEqual({});
	});

	it("lets a confirmed domain key override the whole-package domain", () => {
		expect(
			effectiveDomainMappings(
				["FINANCE", "PROJECT"],
				{ FINANCE: "d-default", PROJECT: "d-default" },
				{ DOMAIN: { FINANCE: "d-fin" } },
			),
		).toEqual({ FINANCE: "d-fin", PROJECT: "d-default" });
	});

	it("re-offers only remembered mappings whose target still exists and sends non-domain keys separately", () => {
		const retained = retainAvailableKeyMappings(
			{
				DOMAIN: { FINANCE: "d-fin", OLD: "d-gone" },
				BUSINESS_PROCESS: { BUDGET: "bp-1" },
				DATA_MART: { PM: "mart-gone" },
			},
			context,
		);

		expect(retained).toEqual({ DOMAIN: { FINANCE: "d-fin" }, BUSINESS_PROCESS: { BUDGET: "bp-1" } });
		expect(previewKeyMappings(retained)).toEqual({ BUSINESS_PROCESS: { BUDGET: "bp-1" } });
	});

	it("applies a domain key's release level to inheriting models only (S106 F2-T05)", () => {
		const effective = {
			"model.p.fact_budget": { modelUniqueId: "model.p.fact_budget", modelType: "FACT" },
			"model.p.fact_cost": { modelUniqueId: "model.p.fact_cost", modelType: "FACT" },
			"model.p.app_board": { modelUniqueId: "model.p.app_board", modelType: "APPLICATION" },
		};
		const result = applyKeyMappings(inspection, effective, {}, ["model.p.fact_cost"], { FINANCE: "SECRET" });

		expect(
			result["model.p.fact_budget"].standardBindings?.map((binding) => [binding.fieldName, binding.securityLevel]),
		).toEqual([
			["id", "SECRET"],
			["amount", "SECRET"],
		]);
		expect(result["model.p.fact_cost"].standardBindings).toBeUndefined();
		expect(result["model.p.app_board"].standardBindings).toBeUndefined();
	});
});

it("labels dimension definitions by their data domain and retires their key mappings", () => {
	const definitionContext = {
		domains: [{ domainId: "patent", name: "专利域", code: "PATENT" }],
		businessProcesses: [],
		dataMarts: [],
		subjectDomains: [],
		dimensionDefinitions: [{ id: "definition-id", name: "专利类型", systemCode: "dim_internal", domainId: "patent" }],
	} as never;
	expect(keyMappingOptions("DIMENSION_DEFINITION", definitionContext)).toEqual([
		{ value: "definition-id", label: "专利类型 · 专利域" },
	]);
	// c9ac1dc28 起「维度定义」不再参与反向导入的键映射（改由部门维度表承接），
	// 因此已记住的该类型映射在重新识别时会被丢弃。
	expect(retainAvailableKeyMappings({ DIMENSION_DEFINITION: { TYPE: "definition-id" } }, definitionContext)).toEqual(
		{},
	);
	expect(previewKeyMappings({ DIMENSION_DEFINITION: { TYPE: "definition-id" } })).toEqual({
		DIMENSION_DEFINITION: { TYPE: "definition-id" },
	});
});

describe("remembered key mapping promotion and batch reconciliation", () => {
	const richContext = {
		domains: [
			{ domainId: "d-proj", name: "项目管理域", code: "PROJECT" },
			{ domainId: "d-qa", name: "质量管理数据域", code: "QA_DOMAIN" },
			{ domainId: "d-fin", name: "财务域", code: "FINANCE" },
		],
		businessProcesses: [
			{ id: "bp-proj", name: "立项", processId: "BP_PROJ", domainId: "d-proj" },
			{ id: "bp-qa", name: "质检", processId: "BP_QA", domainId: "d-qa" },
		],
		dataMarts: [{ id: "mart-qa", name: "质量集市", code: "MART_QA" }],
		subjectDomains: [{ id: "sub-qa", name: "不合格品", code: "NCR", martId: "mart-qa" }],
		dimensionDefinitions: [],
	} as never;

	it("promotes a single uniform remembered domain mapping into whole-package defaults instead of hiding it as a group override", () => {
		const singleDomainInspection = {
			package: {
				models: [
					model("model.quality_ncr_analytics.dim_quality_a", "DIMENSION", "QUALITY"),
					model("model.quality_ncr_analytics.biz_dwd_quality_b", "FACT", "QUALITY", { businessProcessKey: "INSPECT" }),
				],
			},
		} as unknown as DbtArchiveInspection;

		const split = splitRememberedKeyMappings(
			{ DOMAIN: { QUALITY: "d-proj" }, BUSINESS_PROCESS: { INSPECT: "bp-proj" } },
			singleDomainInspection,
			richContext,
			EMPTY_IMPORT_DEFAULTS,
		);

		expect(split.defaults).toMatchObject({ domainId: "d-proj", businessProcessId: "bp-proj" });
		expect(split.keyMappings).toEqual({});
		expect(split.rememberedKeys.size).toBe(0);
	});

	it("keeps distinct multi-domain remembered mappings as group differences and tracks them as remembered", () => {
		const split = splitRememberedKeyMappings(
			{ DOMAIN: { FINANCE: "d-fin", PROJECT: "d-proj" }, BUSINESS_PROCESS: { BUDGET: "bp-proj" } },
			inspection,
			richContext,
			EMPTY_IMPORT_DEFAULTS,
		);

		expect(split.defaults.domainId).toBe("");
		expect(split.keyMappings).toEqual({
			DOMAIN: { FINANCE: "d-fin", PROJECT: "d-proj" },
			BUSINESS_PROCESS: { BUDGET: "bp-proj" },
		});
		expect(split.rememberedKeys).toEqual(
			new Set([
				rememberedKeyToken("DOMAIN", "FINANCE"),
				rememberedKeyToken("DOMAIN", "PROJECT"),
				rememberedKeyToken("BUSINESS_PROCESS", "BUDGET"),
			]),
		);
	});

	it("never lets late remembered mappings overwrite an already selected batch default", () => {
		const singleDomainInspection = {
			package: { models: [model("model.quality_ncr_analytics.dim_a", "DIMENSION", "QUALITY")] },
		} as unknown as DbtArchiveInspection;

		const split = splitRememberedKeyMappings({ DOMAIN: { QUALITY: "d-proj" } }, singleDomainInspection, richContext, {
			...EMPTY_IMPORT_DEFAULTS,
			domainId: "d-qa",
		});

		expect(split.defaults.domainId).toBe("d-qa");
		expect(split.keyMappings).toEqual({});
	});

	it("clears remembered group overrides on batch change while keeping explicit in-session overrides pinned", () => {
		const remembered = new Set([
			rememberedKeyToken("DOMAIN", "PROJECT"),
			rememberedKeyToken("BUSINESS_PROCESS", "BUDGET"),
		]);
		const reconciled = reconcileKeyMappingsWithBatchChange(
			{
				DOMAIN: { FINANCE: "d-fin", PROJECT: "d-proj" },
				BUSINESS_PROCESS: { BUDGET: "bp-proj" },
				DATA_MART: { PM: "mart-qa" },
			},
			remembered,
			EMPTY_IMPORT_DEFAULTS,
			{ ...EMPTY_IMPORT_DEFAULTS, domainId: "d-qa" },
		);

		expect(reconciled.keyMappings).toEqual({
			DOMAIN: { FINANCE: "d-fin" },
			DATA_MART: { PM: "mart-qa" },
		});
		expect(reconciled.rememberedKeys.size).toBe(0);
	});
});
