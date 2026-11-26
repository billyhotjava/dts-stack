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
			{ id: "owned", code: "wp", name: "规划部" },
			{ id: "foreign", code: "other", name: "财务部" },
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

it("shows the department fixed by the inspection", async () => {
	const p = props();
	await act(async () => root.render(<ConfirmStep {...p} />));
	const scope = host.querySelector('[aria-label="模型所属部门与数据来源"]');
	expect(scope).not.toBeNull();
	expect(scope?.textContent).toContain("规划部");
	expect(scope?.textContent).not.toContain("ods_progress_measure_v2");
	expect(scope?.textContent).not.toContain("财务部");
	expect(scope?.querySelector(".dmx-reverse-plan select")).toBeNull();
	expect(p.onPlanId).not.toHaveBeenCalled();
});
it("reports a missing department without offering to create one during confirmation", async () => {
	const p = {
		...props(),
		plans: [{ id: "foreign", code: "other", name: "财务部" }],
		planId: "",
	};
	await act(async () => root.render(<ConfirmStep {...p} />));
	expect(host.textContent).toContain("尚未选择部门");
	expect(host.textContent).not.toContain("创建部门公共层");
	expect(host.textContent).not.toContain("财务部");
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
	expect(definitions).toBeNull();
	expect(definitions).toBeNull();
	expect(definitions).toBeNull();
	expect(host.textContent).not.toContain("3 个未确认");
});

it("auto-expands group differences whenever a group override is active so it cannot hide from the operator", async () => {
	await act(async () =>
		root.render(
			<ReverseImportKeyMappings
				keys={packageGroupKeys(inspection)}
				context={context}
				mappings={{ DOMAIN: { PATENT: "project" } }}
				onChange={vi.fn()}
				defaults={defaults}
			/>,
		),
	);
	const advanced = host.querySelector('details[aria-label="分组差异设置（可选）"]') as HTMLDetailsElement;
	expect(advanced).not.toBeNull();
	expect(advanced.open).toBe(true);
	expect(advanced.textContent).toContain("已单独设置 1 组");
});

it("does not offer source registration when selected models have no external sources", async () => {
	await act(async () => root.render(<ConfirmStep {...props()} onSourcesChanged={vi.fn()} />));
	expect(host.textContent).not.toContain("登记并确认来源");
	expect(host.querySelector(".dmx-confirm-ownership")?.textContent).toContain("规划部");
	expect(host.querySelector('[aria-label="外部来源映射"]')).toBeNull();
});

it("keeps source registration available for required sources even when none are registered", async () => {
	const p = props();
	const withSource = {
		...inspection,
		package: {
			...inspection.package,
			sources: [{ dbtUniqueId: "source.raw.patents", name: "raw.patents" }],
			models: inspection.package.models.map((model) =>
				model.dbtUniqueId === "fact" ? { ...model, dependencies: ["source.raw.patents"] } : model,
			),
		},
	} as unknown as DbtArchiveInspection;
	await act(async () => root.render(<ConfirmStep {...p} inspection={withSource} onSourcesChanged={vi.fn()} />));
	const sources = host.querySelector('[aria-label="外部来源映射"]');
	expect(sources?.textContent).toContain("登记并确认来源");
	expect(sources?.textContent).toContain("没有已确认的来源");
});

it("uses per-model import counts and keeps runtime details collapsed", async () => {
	const p = props();
	const mixed = {
		...inspection,
		report: {
			packageProfile: "ARTIFACT_RICH",
			summary: { discovered: 2, technicalOnly: 0, eligible: 1, requiresMapping: 0, blocked: 1 },
			candidates: [
				{ dbtUniqueId: "fact", eligibility: "ELIGIBLE", diagnosticCodes: [] },
				{ dbtUniqueId: "app", eligibility: "BLOCKED", diagnosticCodes: ["DEPENDENCY_CYCLE"] },
			],
			diagnostics: [
				{
					code: "DEPENDENCY_CYCLE",
					severity: "ERROR",
					axis: "IMPORT_PROJECTION",
					blocksImport: true,
					modelUniqueId: "app",
					affectedUniqueIds: ["app"],
					message: "模型依赖存在循环，请调整模型引用",
					recoveryAction: "REUPLOAD",
					retryable: false,
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	await act(async () => root.render(<ConfirmStep {...p} inspection={mixed} />));
	const report = host.querySelector('[aria-label="包检查结果"]');
	expect(report?.textContent).toContain("可导入 1");
	expect(report?.textContent).toContain("不可导入 1");
	expect(report?.textContent).not.toContain("待补充 0");
	expect(host.textContent).toContain("模型依赖存在循环，请调整模型引用");
	const technical = host.querySelector<HTMLDetailsElement>('details[aria-label="包技术检查详情"]');
	expect(technical).not.toBeNull();
	expect(technical?.open).toBe(false);
	expect(technical?.textContent).toContain("构建环境检查记录");
});

it("describes shared business definitions and their automatic default without suggesting a physical table choice", async () => {
	const dimInspection = {
		...inspection,
		package: {
			...inspection.package,
			models: [
				{
					dbtUniqueId: "dim",
					name: "专利类型",
					columns: [],
					semantics: { modelType: "DIMENSION", domainCode: "PATENT", dimensionDefinitionCode: "TYPE" },
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	await act(async () =>
		root.render(
			<ReverseImportKeyMappings
				keys={packageGroupKeys(dimInspection)}
				context={context}
				mappings={{}}
				defaults={defaults}
				onChange={vi.fn()}
			/>,
		),
	);
	const definitions = host.querySelector('[aria-label="维度定义引用"]');
	expect(definitions).toBeNull();
	expect(definitions).toBeNull();
});

it("prioritizes a package import block over otherwise eligible model counts", async () => {
	const blocked = {
		...inspection,
		compatibility: { ...inspection.compatibility, importProjection: "BLOCKED" },
	} as DbtArchiveInspection;
	await act(async () => root.render(<ConfirmStep {...props()} inspection={blocked} />));
	const headline = host.querySelector('[aria-label="包检查结果"] > strong');
	expect(headline?.textContent).toContain("导入受阻");
	expect(headline?.textContent).not.toContain("请确认导入信息");
});

it("keeps a blocking SQL diagnostic visible even when its model is otherwise eligible", async () => {
	const blockedSql = {
		...inspection,
		report: {
			packageProfile: "ARTIFACT_RICH",
			summary: { discovered: 2, technicalOnly: 0, eligible: 2, requiresMapping: 0, blocked: 0 },
			candidates: [
				{ dbtUniqueId: "fact", eligibility: "ELIGIBLE", diagnosticCodes: ["SQL_MACRO"] },
				{ dbtUniqueId: "app", eligibility: "ELIGIBLE", diagnosticCodes: [] },
			],
			diagnostics: [
				{
					code: "SQL_MACRO",
					severity: "ERROR",
					axis: "IMPORT_PROJECTION",
					blocksImport: true,
					modelUniqueId: "fact",
					affectedUniqueIds: ["fact"],
					message: "SQL 宏引用未通过检查，请修正后重新上传",
					recoveryAction: "REUPLOAD",
					retryable: false,
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	await act(async () => root.render(<ConfirmStep {...props()} inspection={blockedSql} />));
	const report = host.querySelector('[aria-label="包检查结果"]');
	const visible = report?.querySelector(".dmx-inspection-diagnostics");
	expect(visible?.closest("details")).toBeNull();
	expect(visible?.textContent).toContain("SQL 宏引用未通过检查，请修正后重新上传");
	expect(visible?.textContent).toContain("需处理");
});
