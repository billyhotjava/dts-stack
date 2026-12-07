// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { ModelImplementationForm } from "./ModelImplementationForm";
import { emptyModelDraft, type ModelSpecDraft, type ModelWorkbenchContext } from "./services/modelWorkbenchService";

vi.mock("./useModelSourceFields", () => ({
	useModelSourceFields: () => ({ loading: false, error: null, sources: [], refresh: vi.fn() }),
	ModelSourceFieldInput: ({
		label,
		value,
		onChange,
	}: {
		label: string;
		value: string;
		onChange: (v: string) => void;
	}) => <input aria-label={label} value={value} onChange={(e) => onChange(e.target.value)} />,
}));
(globalThis as typeof globalThis & { IS_REACT_ACT_ENVIRONMENT: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
const roots: ReturnType<typeof createRoot>[] = [];
afterEach(() => {
	roots.forEach((r) => act(() => r.unmount()));
	roots.length = 0;
	document.body.innerHTML = "";
});
const context = {
	planId: "plan",
	domains: [],
	models: [],
	dimensions: [],
	standards: [],
	dataMarts: [],
	subjectDomains: [],
	warehouseLayers: [],
	sources: [],
	implementationCapabilities: {
		adapter: "postgres",
		inputModesByModelType: { FACT: ["PHYSICAL_ASSET"] },
		loadStrategies: ["FULL"],
		materializationsByLoadStrategy: { FULL: ["table"] },
		settingKeys: ["deduplication"],
		partitionFieldsSupported: false,
		incrementalKeyRequired: true,
	},
} as unknown as ModelWorkbenchContext;
const render = async () => {
	let draft = emptyModelDraft("fact", context) as ModelSpecDraft;
	draft.implementationInputMode = "PHYSICAL_ASSET";
	draft.fields = [{ name: "record_id", dataType: "varchar", role: "KEY", nullable: false, securityLevel: "INTERNAL" }];
	const el = document.createElement("div");
	document.body.append(el);
	const root = createRoot(el);
	roots.push(root);
	const onChange = vi.fn((next: ModelSpecDraft) => {
		draft = next;
		draw();
	});
	const draw = () =>
		root.render(
			<ModelImplementationForm
				{...{ draft, context, onChange }}
				validationErrors={{}}
				onSourcesChanged={vi.fn()}
				onViewChange={vi.fn()}
			/>,
		);
	await act(async () => draw());
	return { el, onChange };
};
it("shows the processing chain before the target settings without a second configuration", async () => {
	const { el } = await render();
	const flow = el.querySelector('[aria-label="加工流程"]');
	expect(flow).not.toBeNull();
	expect(el.textContent?.indexOf("加工流程")).toBeLessThan(el.textContent?.indexOf("目标与加载"));
	expect(el.querySelectorAll('[aria-label="产出表英文名"]')).toHaveLength(1);
	expect(el.querySelectorAll('[data-processing-step="FILTER"]')).toHaveLength(1);
});
it("node selection locates the existing filter form and preserves the draft until edited", async () => {
	const { el, onChange } = await render();
	const scroll = vi.fn();
	Element.prototype.scrollIntoView = scroll;
	await act(async () => {
		(el.querySelector('[data-processing-step="FILTER"]') as HTMLButtonElement).click();
	});
	expect(scroll).toHaveBeenCalled();
	expect(onChange).not.toHaveBeenCalled();
	const add = Array.from(el.querySelectorAll("button")).find((b) => b.textContent?.includes("添加条件"));
	await act(async () => add?.click());
	expect(onChange).toHaveBeenCalledTimes(1);
	expect(onChange.mock.calls[0][0].filters).toHaveLength(1);
});
it("adapts steps for GENERATED schema-only and multi-step orchestration modes", async () => {
	const el = document.createElement("div");
	document.body.append(el);
	const root = createRoot(el);
	roots.push(root);

	const generatedDraft = {
		...(emptyModelDraft("fact", context) as ModelSpecDraft),
		implementationInputMode: "GENERATED" as const,
		generationStrategyType: "SCHEMA_ONLY" as const,
		physicalName: "dwd_empty_demo",
		fields: [{ name: "record_id", dataType: "varchar", role: "KEY" as const, nullable: false, securityLevel: "INTERNAL" }],
	};
	await act(async () =>
		root.render(
			<ModelImplementationForm
				draft={generatedDraft}
				context={context}
				validationErrors={{}}
				onChange={vi.fn()}
				onSourcesChanged={vi.fn()}
				onViewChange={vi.fn()}
			/>,
		),
	);
	expect(el.querySelectorAll("[data-processing-step]")).toHaveLength(2);
	expect(el.textContent).toContain("仅建空表结构");
	expect(el.querySelectorAll('[data-processing-step="FILTER"]')).toHaveLength(0);

	const orchestrationDraft = {
		...generatedDraft,
		generationStrategyType: "PIPELINE_ORCHESTRATION" as const,
		pipeline: {
			version: 1,
			output: "target",
			nodes: [
				{ id: "query_1", kind: "QUERY", inputs: [], config: { sql: "SELECT 1 AS record_id" } },
				{ id: "target", kind: "TARGET", inputs: ["query_1"], config: { fields: ["record_id"] } },
			],
		},
	};
	await act(async () =>
		root.render(
			<ModelImplementationForm
				draft={orchestrationDraft}
				context={{
					...context,
					implementationCapabilities: {
						...context.implementationCapabilities,
						inputModesByModelType: { FACT: ["PHYSICAL_ASSET", "GENERATED"] },
						settingKeys: ["deduplication", "pipeline"],
					},
				}}
				validationErrors={{}}
				onChange={vi.fn()}
				onSourcesChanged={vi.fn()}
				onViewChange={vi.fn()}
			/>,
		),
	);
	expect(el.querySelectorAll("[data-processing-step]")).toHaveLength(3);
	expect(el.querySelectorAll('[data-processing-step="PIPELINE"]')).toHaveLength(1);
	expect(el.textContent).toContain("2 个步骤");
});
