// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelVisualTransformationFields, visualTransformationInputAliases } from "./ModelVisualTransformationFields";
import { emptyModelDraft, type ModelSpecDraft, type ModelWorkbenchContext } from "./services/modelWorkbenchService";

beforeAll(() => {
	(globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
});

let root: Root | null = null;
let container: HTMLDivElement | null = null;

afterEach(() => {
	if (root) act(() => root?.unmount());
	container?.remove();
	root = null;
	container = null;
});

const context = (): ModelWorkbenchContext =>
	({
		planId: "10000000-0000-0000-0000-000000000001",
		domains: [],
		models: [
			{ id: "30000000-0000-0000-0000-000000000001", name: "预算事实表" },
			{ id: "20000000-0000-0000-0000-000000000001", name: "日期维度表" },
		] as ModelSpecView[],
		dimensions: [],
		standards: [],
		dataMarts: [],
		subjectDomains: [],
		warehouseLayers: [],
		implementationCapabilities: {
			adapter: "postgres",
			inputModesByModelType: {
				DIMENSION: ["PHYSICAL_ASSET", "GENERATED"],
				FACT: ["PHYSICAL_ASSET", "UPSTREAM_MODEL"],
				SUMMARY: ["UPSTREAM_MODEL"],
				APPLICATION: ["UPSTREAM_MODEL"],
			},
			loadStrategies: ["FULL", "INCREMENTAL"],
			materializationsByLoadStrategy: { FULL: ["table", "view"], INCREMENTAL: ["incremental"] },
			settingKeys: ["casts", "loadStrategy", "partitionFields", "targetPhysicalName"],
			partitionFieldsSupported: false,
			incrementalKeyRequired: true,
		},
		sources: [
			{
				bindingId: "50000000-0000-0000-0000-000000000002",
				displayName: "预算来源 B",
			},
			{
				bindingId: "50000000-0000-0000-0000-000000000001",
				displayName: "预算来源 A",
			},
		] as ModelWorkbenchContext["sources"],
	}) as ModelWorkbenchContext;

const draft = (): ModelSpecDraft => {
	const result = emptyModelDraft("fact", context()) as ModelSpecDraft;
	result.fields = [
		{ name: "record_id", dataType: "varchar", nullable: false, role: "KEY", securityLevel: "INTERNAL" },
		{ name: "amount", dataType: "decimal", nullable: false, role: "MEASURE", securityLevel: "INTERNAL" },
	];
	result.sourceRefs = [
		{
			kind: "TABLE",
			ref: "预算来源 B",
			layer: "ODS",
			role: "PRIMARY",
			alias: null,
			joinType: null,
			joinExpression: null,
			sortOrder: 0,
			sourceBindingId: "50000000-0000-0000-0000-000000000002",
			resolvedVersion: "source-v1",
		},
	];
	result.dimensionRefs = [{ modelSpecId: "20000000-0000-0000-0000-000000000001", revision: 2 }];
	return result;
};

describe("ModelVisualTransformationFields", () => {
	it("marks a summary aggregate as a measure before saving", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		current.createKind = "summary";
		current.fields[1] = { ...current.fields[1], role: "ATTRIBUTE" };
		const onChange = vi.fn();
		act(() =>
			root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={onChange} />),
		);
		const select = container.querySelector('[aria-label="聚合函数 amount"]') as HTMLSelectElement;
		act(() => {
			select.value = "SUM";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
		expect(onChange.mock.lastCall?.[0].fields[1].role).toBe("MEASURE");
		expect(onChange.mock.lastCall?.[0].aggregations[0].function).toBe("SUM");
	});

	it("ignores blank editor rows when rendering and repeatedly mapping by name", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		let current = draft();
		current.fields.unshift({ ...current.fields[0], name: "" }, { ...current.fields[0], name: "   " });
		const originalFields = current.fields;
		const onChange = vi.fn((next: ModelSpecDraft) => {
			current = next;
			root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={onChange} />);
		});
		act(() =>
			root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={onChange} />),
		);
		const autoMap = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("按名称一一映射"),
		);
		for (let click = 0; click < 2; click += 1) {
			act(() => autoMap?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
			expect(current.fieldMappings).toEqual([
				{ targetField: "record_id", sourceField: "record_id" },
				{ targetField: "amount", sourceField: "amount" },
			]);
			expect(container.querySelectorAll('[aria-label^="来源字段 "]')).toHaveLength(2);
			expect(current.fields).toBe(originalFields);
		}
	});

	it("disables automatic mapping when all editor rows are blank", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		current.fields = [{ ...current.fields[0], name: "   " }];
		act(() => root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={vi.fn()} />));
		const autoMap = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("按名称一一映射"),
		);
		expect(autoMap?.disabled).toBe(true);
		expect(container.querySelectorAll('[aria-label^="来源字段 "]')).toHaveLength(0);
	});

	it("S10DC-109: places the join settings right after the input aliases, before field mappings", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		current.sourceRefs.push({
			...current.sourceRefs[0],
			ref: "预算来源 A",
			sourceBindingId: "50000000-0000-0000-0000-000000000001",
		});
		act(() => root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={vi.fn()} />));
		const joins = Array.from(container.querySelectorAll("strong")).find((item) => item.textContent === "关联关系");
		const aliases = container.querySelector(".dmx-visual-transform__aliases");
		const table = container.querySelector(".dmx-visual-transform__table");
		if (!joins || !aliases || !table) throw new Error("transformation sections are missing");
		expect(aliases.compareDocumentPosition(joins) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
		expect(joins.compareDocumentPosition(table) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
	});

	it("uses the same stable input ordering as the dependency snapshot", () => {
		const current = draft();
		current.sourceRefs.push({
			...current.sourceRefs[0],
			ref: "预算来源 A",
			sourceBindingId: "50000000-0000-0000-0000-000000000001",
		});
		current.dependsOn = [{ modelSpecId: "30000000-0000-0000-0000-000000000001", revision: 3 }];

		expect(visualTransformationInputAliases(current, context())).toEqual([
			{ index: 0, label: "预算来源 B", role: "基础来源" },
			{ index: 1, label: "预算来源 A", role: "基础来源" },
		]);
	});

	it("creates editable structured mappings without exposing a free SQL control", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		const onChange = vi.fn();
		act(() =>
			root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={onChange} />),
		);

		expect(container.querySelector('[aria-label="来源字段 record_id"]')).not.toBeNull();
		expect(container.textContent).not.toContain("不接收自由 SQL");
		expect(container.querySelector('[aria-label*="SQL"]')).toBeNull();
		const autoMap = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("按名称一一映射"),
		);
		act(() => autoMap?.dispatchEvent(new MouseEvent("click", { bubbles: true })));

		expect(onChange).toHaveBeenCalledWith(
			expect.objectContaining({
				fieldMappings: [
					{ targetField: "record_id", sourceField: "record_id" },
					{ targetField: "amount", sourceField: "amount" },
				],
			}),
		);
	});

	it("keeps structured transformations editable regardless of the implementation provenance", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		current.implementationMode = "DBT_MANAGED";
		act(() => root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={vi.fn()} />));

		expect(container.textContent).not.toContain("当前实现已由 dbt 代码维护");
		expect(container.querySelector('[aria-label="来源字段 record_id"]')).not.toBeNull();
	});

	it("keeps raw code intact until the user explicitly selects a structured input", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const current = draft();
		current.implementationMode = "DBT_MANAGED";
		current.implementationInputMode = "";
		act(() => root?.render(<ModelVisualTransformationFields context={context()} draft={current} onChange={vi.fn()} />));

		expect(container.textContent).toContain("当前模型保留原始代码");
		expect(container.querySelector('[aria-label="来源字段 record_id"]')).toBeNull();
	});

	it("shows next-step guidance for GENERATED SCHEMA_ONLY and supports switching to source-free orchestration", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const ctx = context();
		ctx.implementationCapabilities.inputModesByModelType.FACT = ["PHYSICAL_ASSET", "UPSTREAM_MODEL", "GENERATED"];
		ctx.implementationCapabilities.settingKeys = [...ctx.implementationCapabilities.settingKeys, "pipeline"];
		const current = draft();
		current.implementationInputMode = "GENERATED";
		current.generationStrategyType = "SCHEMA_ONLY";
		current.sourceRefs = [];
		current.fieldMappings = [{ targetField: "record_id", sourceField: "src_0.record_id" }];
		const onChange = vi.fn();

		act(() => root?.render(<ModelVisualTransformationFields context={ctx} draft={current} onChange={onChange} />));

		expect(container.textContent).toContain("按模型生成 · 下一步指引");
		expect(container.textContent).toContain("定位到目标与加载");
		expect(container.textContent).toContain("一键清理不兼容配置");

		const cleanBtn = Array.from(container.querySelectorAll("button")).find((b) =>
			b.textContent?.includes("一键清理不兼容配置"),
		);
		act(() => cleanBtn?.click());
		expect(onChange).toHaveBeenLastCalledWith(
			expect.objectContaining({
				fieldMappings: [],
				materialization: "table",
				loadStrategy: "FULL",
			}),
		);

		const switchBtn = Array.from(container.querySelectorAll("button")).find((b) =>
			b.textContent?.includes("改用多步骤独立编排"),
		);
		act(() => switchBtn?.click());
		expect(onChange).toHaveBeenLastCalledWith(
			expect.objectContaining({
				implementationInputMode: "GENERATED",
				generationStrategyType: "PIPELINE_ORCHESTRATION",
				pipeline: expect.objectContaining({
					output: "target",
					nodes: expect.arrayContaining([
						expect.objectContaining({ id: "query_1", kind: "QUERY" }),
						expect.objectContaining({ id: "target", kind: "TARGET" }),
					]),
				}),
			}),
		);
	});

	it("allows entering source-free multi-step orchestration directly when no source table is bound", () => {
		container = document.createElement("div");
		document.body.append(container);
		root = createRoot(container);
		const ctx = context();
		ctx.implementationCapabilities.inputModesByModelType.FACT = ["PHYSICAL_ASSET", "UPSTREAM_MODEL", "GENERATED"];
		ctx.implementationCapabilities.settingKeys = [...ctx.implementationCapabilities.settingKeys, "pipeline"];
		const current = draft();
		current.sourceRefs = [];
		const onChange = vi.fn();

		act(() => root?.render(<ModelVisualTransformationFields context={ctx} draft={current} onChange={onChange} />));

		const pipelineBtn = Array.from(container.querySelectorAll("button")).find((b) =>
			b.textContent?.includes("使用多步骤加工"),
		);
		expect(pipelineBtn?.disabled).toBe(false);
		act(() => pipelineBtn?.click());
		expect(onChange).toHaveBeenCalledWith(
			expect.objectContaining({
				implementationInputMode: "GENERATED",
				generationStrategyType: "PIPELINE_ORCHESTRATION",
				pipeline: expect.objectContaining({
					nodes: expect.arrayContaining([expect.objectContaining({ kind: "QUERY" })]),
				}),
			}),
		);
	});
});
