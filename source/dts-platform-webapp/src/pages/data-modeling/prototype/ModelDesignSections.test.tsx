// @vitest-environment jsdom
import { act, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelingWorkbenchEditor, type ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { emptyModelDraft, type ModelSpecDraft, type ModelWorkbenchContext } from "./services/modelWorkbenchService";

let root: Root, container: HTMLDivElement;
beforeAll(() => {
	window.matchMedia ||= (() => ({
		matches: false,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
	})) as typeof window.matchMedia;
	HTMLElement.prototype.scrollIntoView = vi.fn();
});
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	localStorage.clear();
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

const context: ModelWorkbenchContext = {
	planId: "plan-1",
	domains: [],
	models: [],
	dimensions: [],
	standards: [],
	dataMarts: [],
	subjectDomains: [],
	sources: [],
	warehouseLayers: [],
	implementationCapabilities: {
		adapter: "postgres",
		inputModesByModelType: {
			SOURCE: ["GENERATED"],
			DIMENSION: ["GENERATED"],
			FACT: ["UPSTREAM_MODEL"],
			SUMMARY: ["UPSTREAM_MODEL"],
			APPLICATION: ["UPSTREAM_MODEL"],
		},
		loadStrategies: ["FULL"],
		materializationsByLoadStrategy: { FULL: ["table"] },
		settingKeys: [],
		partitionFieldsSupported: false,
		incrementalKeyRequired: false,
	},
};
const upstream = {
	id: "upstream",
	planId: "plan-1",
	name: "汇总模型",
	layer: "DWS",
	modelType: "SUMMARY",
	revision: 2,
	status: "DRAFT",
	contractVersion: 2,
	compatibilityMode: "CANONICAL",
	sourceRefs: [],
	dependsOn: [],
	dimensionRefs: [],
} as unknown as ModelSpecView;
const makeDraft = (): ModelSpecDraft => ({
	...(emptyModelDraft("application", context) as ModelSpecDraft),
	planId: "plan-1",
	name: "应用模型",
	description: "业务说明",
	consumptionScenario: "业务应用场景",
	fields: [{ name: "amount", displayName: "金额", dataType: "DECIMAL", nullable: true, role: "MEASURE" }],
});
function props(patch: Partial<ModelingWorkbenchEditorProps> = {}): ModelingWorkbenchEditorProps {
	return {
		compact: true,
		definitionOnly: true,
		draft: makeDraft(),
		context: { ...context, models: [upstream] },
		dimensionDefinitions: [],
		dimensionDefinitionFailure: "",
		currentOwnerId: "design-sections-test",
		selectedModel: null,
		authoringContext: null,
		authoringFailure: "",
		authoringValidation: null,
		authoringBusy: "",
		authoringConflict: false,
		canMaintain: true,
		readOnly: false,
		saving: false,
		dirty: true,
		validationErrors: {},
		failureMessage: "",
		editorAccessMessage: "",
		fieldRowIds: ["amount"],
		view: "visual",
		onViewChange: vi.fn(),
		onChange: vi.fn(),
		onSave: vi.fn(),
		onStash: vi.fn(),
		onSubmitImplementation: vi.fn(),
		onNext: vi.fn(),
		onPrevious: vi.fn(),
		onValidateAuthoring: vi.fn(),
		onCommitAuthoring: vi.fn(),
		onForkPublished: vi.fn(),
		onOpenRawNode: vi.fn(),
		onRefresh: vi.fn(),
		onDialog: vi.fn(),
		onAddFields: vi.fn(),
		onRemoveBlankFields: vi.fn(),
		onUpdateField: vi.fn(),
		onDeleteField: vi.fn(),
		onStandardChange: vi.fn(),
		onSourcesChanged: vi.fn(),
		onEditDefinition: vi.fn(),
		...patch,
	};
}
const section = (name: string) => container.querySelector<HTMLElement>(`section[aria-label="${name}"]`)!;
const button = (label: string) =>
	Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find(
		(b) => b.textContent?.replace(/\s/g, "") === label,
	)!;
async function change(input: HTMLInputElement, value: string) {
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
}

it("separates business meaning, upstream design and output fields under one draft", async () => {
	await act(async () => root.render(<ModelingWorkbenchEditor {...props()} />));
	const business = section("业务定义"),
		upstreamSection = section("上游模型设计"),
		fields = section("字段设计");
	expect(business).not.toBeNull();
	expect(upstreamSection).not.toBeNull();
	expect(fields).not.toBeNull();
	expect(business.querySelector('[aria-label="应用场景"]')).not.toBeNull();
	expect(business.querySelector('[aria-label="字段编辑器"]')).toBeNull();
	// Fields come first, matching the tab order 字段 / 业务定义 / 上游模型.
	expect(fields.compareDocumentPosition(business) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
	expect(business.compareDocumentPosition(upstreamSection) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
	expect(fields.querySelector('[aria-label="字段编辑器"]')).not.toBeNull();
	expect(button("字段显示设置").closest('section[aria-label="字段设计"]')).toBe(fields);
	expect(button("字段显示设置").closest("fieldset[disabled]")).toBeNull();
	expect(button("编辑业务定义")).toBeUndefined();
	expect(container.querySelectorAll('[aria-label="当前模型操作"]')).toHaveLength(1);
});

it("enters field editing from the processing view and preserves edits and dependencies in one save", async () => {
	const onSave = vi.fn();
	function Harness() {
		const [draft, setDraft] = useState(makeDraft),
			[definition, setDefinition] = useState(false);
		return (<><button onClick={()=>setDefinition(true)}>切换到设计</button>
			<ModelingWorkbenchEditor
				{...props({
					draft,
					definitionOnly: definition,
					onEditDefinition: () => setDefinition(true),
					onChange: setDraft,
					onUpdateField: (i, patch) =>
						setDraft((d) => ({ ...d, fields: d.fields.map((f, n) => (i === n ? { ...f, ...patch } : f)) })),
					onSave: () => onSave(draft),
				})}
			/></>
		);
	}
	await act(async () => root.render(<Harness />));
	expect(section("字段设计")).toBeNull();
	await act(async () => button("切换到设计").click());
	const fieldInput = section("字段设计").querySelector<HTMLInputElement>('tbody input:not([type="checkbox"])')!;
	expect(fieldInput.closest("fieldset")?.disabled).toBe(false);
	expect(section("字段设计").closest<HTMLElement>('[role="tabpanel"]')?.hidden).toBe(false);
	await change(container.querySelector<HTMLInputElement>('[aria-label="模型名称"]')!, "更新后的模型");
	await change(fieldInput, "total_amount");
	await act(async () => section("上游模型设计").querySelector<HTMLInputElement>('input[type="checkbox"]')!.click());
	await act(async () => button("保存草稿").click());
	expect(onSave).toHaveBeenCalledWith(
		expect.objectContaining({
			name: "更新后的模型",
			fields: [expect.objectContaining({ name: "total_amount" })],
			dependsOn: [{ modelSpecId: "upstream", revision: 2 }],
		}),
	);
});

it("keeps display preferences usable in a read-only design without enabling business changes", async () => {
	const values = props({ readOnly: true, designSection: "fields" });
	await act(async () => root.render(<ModelingWorkbenchEditor {...values} />));
	for (const name of ["业务定义", "上游模型设计"])
		expect(section(name).querySelector<HTMLFieldSetElement>("fieldset")?.disabled).toBe(true);
	// Field controls disable themselves so the column settings in the same toolbar stay usable.
	const fields = section("字段设计");
	expect(Array.from(fields.querySelectorAll<HTMLInputElement | HTMLSelectElement>("tbody input, tbody select")).every((c) => c.disabled)).toBe(true);
	expect(button("插入字段").disabled).toBe(true);
	expect(section("业务定义").textContent).toContain("只读");
	expect(button("字段显示设置").disabled).toBe(false);
	await act(async () => button("字段显示设置").click());
	const preference = container.querySelector<HTMLInputElement>('[aria-label="显示来源字段"]')!;
	expect(preference.closest("fieldset[disabled]")).toBeNull();
	await act(async () => preference.click());
	expect(values.onChange).not.toHaveBeenCalled();
});

it.each(["source", "dimension-table"] as const)("does not invent upstream design for %s", async (kind) => {
	const draft = { ...emptyModelDraft(kind, context), fields: [] } as ModelSpecDraft;
	await act(async () => root.render(<ModelingWorkbenchEditor {...props({ draft })} />));
	expect(section("业务定义")).not.toBeNull();
	expect(section("字段设计")).not.toBeNull();
	expect(section("上游模型设计")).toBeNull();
});
