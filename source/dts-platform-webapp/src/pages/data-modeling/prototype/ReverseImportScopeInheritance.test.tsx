// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { batchDomainModelIds } from "./ReverseImportDomainDefaults";
import {
	applyKeyMappings,
	effectiveDomainMappings,
	packageGroupKeys,
	ReverseImportKeyMappings,
} from "./ReverseImportKeyMappings";
import { ConfirmStep } from "./ReverseModelingInspectionSteps";

vi.mock("./ReverseImportSemanticsTable", () => ({ ImportSemanticsTable: () => null }));
vi.mock("./ReverseImportSourceCandidates", () => ({ ReverseImportSourceCandidates: () => null }));

const inspection = {
	package: {
		dbt: { manifestVersion: "v12" },
		sources: [],
		models: [
			{
				dbtUniqueId: "fact",
				name: "专利明细",
				columns: [{ name: "id", dataType: "text" }],
				semantics: {
					modelType: "FACT",
					layer: "DWD",
					domainCode: "PATENT",
					groupKeys: { businessProcessKey: "REGISTER" },
				},
				conversion: { mode: "DBT_BACKED", reasonCodes: [] },
			},
			{
				dbtUniqueId: "app",
				name: "专利应用",
				columns: [{ name: "id", dataType: "text" }],
				semantics: {
					modelType: "APPLICATION",
					layer: "ADS",
					domainCode: "PATENT",
					groupKeys: { dataMartKey: "BOARD", subjectDomainKey: "PATENT_BOARD" },
				},
				conversion: { mode: "DBT_BACKED", reasonCodes: [] },
			},
		],
	},
	compatibility: { inspection: "SUPPORTED", importProjection: "IMPORTABLE", materialization: "CERTIFIED", issues: [] },
} as unknown as DbtArchiveInspection;
const defaults = {
	domainId: "project",
	businessProcessId: "register",
	dataMartId: "mart",
	subjectDomainId: "subject",
	securityLevel: "INTERNAL",
};
const context = {
	domains: [
		{ domainId: "project", code: "PROJECT", name: "项目管理域" },
		{ domainId: "finance", code: "FINANCE", name: "财务域" },
	],
	businessProcesses: [
		{ id: "register", domainId: "project", name: "专利业务", processId: "PATENT" },
		{ id: "pay", domainId: "finance", name: "付款", processId: "PAY" },
	],
	dataMarts: [
		{ id: "mart", code: "PM", name: "项目集市" },
		{ id: "finance-mart", code: "FIN", name: "财务集市" },
	],
	subjectDomains: [{ id: "subject", martId: "mart", name: "专利主题域", code: "PATENT" }],
	sources: [],
	dimensionDefinitions: [],
} as unknown as ModelingImportContext;
const inherited = () => resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, [], {});
let host: HTMLDivElement;
let root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

it("applies the explicitly chosen batch domain to models carrying a portable package domain key", () => {
	expect(inherited().fact.domainId).toBe("project");
	expect(inherited().app.domainId).toBe("project");
});
it("keeps all inherited business context when group mappings have not been customized", () => {
	const result = applyKeyMappings(inspection, inherited(), {}, [], {}, {}, context);
	expect(result.fact).toMatchObject({ domainId: "project", businessProcessId: "register" });
	expect(result.app).toMatchObject({ domainId: "project", dataMartId: "mart", subjectDomainId: "subject" });
});
it("sends inherited domains as package-key mappings and lets explicit group choices override them", () => {
	expect(effectiveDomainMappings(["PATENT", "FINANCE"], {}, {}, "project")).toEqual({
		PATENT: "project",
		FINANCE: "project",
	});
	expect(effectiveDomainMappings(["PATENT", "FINANCE"], {}, { DOMAIN: { FINANCE: "finance" } }, "project")).toEqual({
		PATENT: "project",
		FINANCE: "finance",
	});
	expect(effectiveDomainMappings(["PATENT"], {}, {})).toEqual({});
});
it("updates inherited domains after a batch change without changing an explicit group", () => {
	expect(effectiveDomainMappings(["PATENT", "OTHER"], {}, { DOMAIN: { OTHER: "finance" } }, "new-project")).toEqual({
		PATENT: "new-project",
		OTHER: "finance",
	});
});
it("keeps a model's explicit domain and process above group and batch defaults", () => {
	const effective = inherited();
	effective.fact = { ...effective.fact, domainId: "finance", businessProcessId: "pay" };
	const result = applyKeyMappings(
		inspection,
		effective,
		{ DOMAIN: { PATENT: "project" } },
		["fact"],
		{},
		{ fact: ["domainId", "businessProcessId"] },
		context,
	);
	expect(result.fact).toMatchObject({ domainId: "finance", businessProcessId: "pay" });
});
it("clears an inherited process or subject only when an explicit group changes its owning domain or mart", () => {
	const result = applyKeyMappings(
		inspection,
		inherited(),
		{ DOMAIN: { PATENT: "finance" }, DATA_MART: { BOARD: "finance-mart" } },
		[],
		{},
		{},
		context,
	);
	expect(result.fact.domainId).toBe("finance");
	expect(result.fact.businessProcessId).toBeUndefined();
	expect(result.app.dataMartId).toBe("finance-mart");
	expect(result.app.subjectDomainId).toBeUndefined();
});
it("clears process overrides for batch-affected keyed models but preserves independently scoped models", () => {
	expect(batchDomainModelIds(inspection, {})).toEqual(["fact", "app"]);
	expect(batchDomainModelIds(inspection, {}, { DOMAIN: { PATENT: "finance" } })).toEqual([]);
	expect(batchDomainModelIds(inspection, { fact: ["domainId"] })).toEqual(["app"]);
});
it("does not erase a provided dimension reference when no replacement group mapping was selected", () => {
	const pkg = {
		package: {
			models: [
				{
					dbtUniqueId: "dim",
					name: "状态",
					semantics: { modelType: "DIMENSION", domainCode: "PATENT", dimensionDefinitionCode: "STATUS" },
					columns: [],
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	const current = {
		dim: { modelUniqueId: "dim", modelType: "DIMENSION", domainId: "project", dimensionDefinitionId: "pinned-status" },
	} as Record<string, ModelSpecImportSemanticOverride>;
	expect(applyKeyMappings(pkg, current, {}, [], {}, {}, context).dim.dimensionDefinitionId).toBe("pinned-status");
});

const props = () =>
	({
		inspection,
		plans: [
			{ id: "owned", code: "wp", name: "ods_progress_measure_v2" },
			{ id: "foreign", code: "other", name: "财务部公共层" },
		],
		planId: "owned",
		plansLoading: false,
		onPlanId: vi.fn(),
		selected: ["fact", "app"],
		onSelected: vi.fn(),
		domains: context.domains,
		domainMappings: {},
		onDomainMapping: vi.fn(),
		sources: [],
		sourceMappings: {},
		onSourceMapping: vi.fn(),
		businessProcesses: context.businessProcesses,
		dataMarts: context.dataMarts,
		subjectDomains: context.subjectDomains,
		renameMappings: [],
		onRenameMappings: vi.fn(),
		semanticOverrides: inherited(),
		onSemanticOverride: vi.fn(),
	}) as Parameters<typeof ConfirmStep>[0];

it("shows one fixed department public layer rather than offering legacy or foreign plan names", async () => {
	const p = props();
	await act(async () => root.render(<ConfirmStep {...p} />));
	const scope = host.querySelector('[aria-label="部门公共层与数据来源"]');
	expect(scope).not.toBeNull();
	expect(scope?.textContent).toContain("当前部门公共层");
	expect(scope?.textContent).not.toContain("ods_progress_measure_v2");
	expect(scope?.textContent).not.toContain("财务部公共层");
	expect(scope?.querySelector(".dmx-reverse-plan select")).toBeNull();
	expect(p.onPlanId).not.toHaveBeenCalled();
});
it("retains explicit initialization for an uninitialized department without offering another department", async () => {
	const p = {
		...props(),
		plans: [{ id: "foreign", code: "other", name: "财务部公共层" }],
		planId: "",
		planInitializer: <button type="button">创建部门公共层</button>,
	};
	await act(async () => root.render(<ConfirmStep {...p} />));
	expect(host.textContent).toContain("创建部门公共层");
	expect(host.textContent).not.toContain("财务部公共层");
});

it("keeps group differences optional and displays dimension definitions by business name", async () => {
	const dims = [
		{
			dbtUniqueId: "dim-type",
			name: "dim_patent_type",
			columns: [],
			semantics: {
				modelType: "DIMENSION",
				domainCode: "PATENT",
				dimensionDefinitionCode: "dim_11111111111111111111111111111111",
				dimensionDefinition: { name: "专利类型" },
			},
		},
		{
			dbtUniqueId: "dim-status",
			name: "dim_patent_status",
			columns: [],
			semantics: {
				modelType: "DIMENSION",
				domainCode: "PATENT",
				dimensionDefinitionCode: "dim_22222222222222222222222222222222",
				dimensionDefinition: { name: "专利状态" },
			},
		},
	];
	const pkg = {
		...inspection,
		package: { ...inspection.package, models: [...inspection.package.models, ...dims] },
	} as unknown as DbtArchiveInspection;
	await act(async () =>
		root.render(
			<ReverseImportKeyMappings
				keys={packageGroupKeys(pkg)}
				context={context}
				mappings={{}}
				onChange={vi.fn()}
				defaults={defaults}
			/>,
		),
	);
	const advanced = host.querySelector('details[aria-label="分组差异设置（可选）"]') as HTMLDetailsElement;
	expect(advanced).not.toBeNull();
	expect(advanced.open).toBe(false);
	expect(advanced.textContent).toContain("沿用整包设置");
	expect(host.querySelector('select[aria-label="数据域键 PATENT"]')?.textContent).toContain("项目管理域");
	const definitions = host.querySelector('[aria-label="维度定义引用"]');
	expect(definitions?.textContent).toContain("专利类型");
	expect(definitions?.textContent).toContain("专利状态");
	expect(definitions?.textContent).toContain("使用包内定义新建");
	expect(host.textContent).not.toContain("3 个未确认");
});
