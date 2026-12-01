// @vitest-environment jsdom
import { act, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { AdvancedDbtWorkspaceProps } from "./AdvancedDbtWorkspace";
import { ModelCodeEditorActions } from "./ModelCodeEditorActions";
import { ModelingWorkbenchEditor, type ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { ModelWorkbenchHeader } from "./ModelWorkbenchHeader";
import type { ModelDesignSection } from "./modelDesignSections";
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

// The section tabs live in the workbench tab row (ModelWizardFrame); these harness buttons stand in for it.
const SECTION_KEYS: Record<string, ModelDesignSection> = { 业务定义: "business", 字段设计: "fields" };
const selectDesign = async (label: string) => {
	const tab = container.querySelector<HTMLButtonElement>(`button[data-section="${SECTION_KEYS[label]}"]`);
	expect(tab).not.toBeNull();
	await act(async () => tab!.click());
};
function SectionTabs({ onSelect }: { onSelect: (section: ModelDesignSection) => void }) {
	return (
		<nav>
			{Object.values(SECTION_KEYS).map((key) => (
				<button key={key} data-section={key} onClick={() => onSelect(key)} type="button">
					{key}
				</button>
			))}
		</nav>
	);
}
it("shows one design area, opens on business definition by default and never stacks processing underneath it", async () => {
	function Harness() {
		const [designSection, setDesignSection] = useState<ModelDesignSection>("business");
		return (
			<>
				<SectionTabs onSelect={setDesignSection} />
				<ModelingWorkbenchEditor {...props({ designSection, onDesignSectionChange: setDesignSection })} />
			</>
		);
	}
	await act(async () => root.render(<Harness />));
	expect(section("加工配置")).toBeNull();
	expect(button("刷新模型").disabled).toBe(true);
	expect(section("业务定义").closest<HTMLElement>('[role="tabpanel"]')?.hidden).toBe(false);
	expect(section("字段设计").closest<HTMLElement>('[role="tabpanel"]')?.hidden).toBe(true);
	await selectDesign("字段设计");
	expect(section("字段设计").closest<HTMLElement>('[role="tabpanel"]')?.hidden).toBe(false);
	expect(section("业务定义").closest<HTMLElement>('[role="tabpanel"]')?.hidden).toBe(true);
	expect(container.querySelector('[role="tablist"][aria-label="模型设计内容"]')).toBeNull();
});
it("preserves all edits while changing design sections and uses one save", async () => {
	const saved = vi.fn();
	function Harness() {
		const [draft, setDraft] = useState(makeDraft);
		const [designSection, setDesignSection] = useState<ModelDesignSection>("business");
		return (
			<>
			<SectionTabs onSelect={setDesignSection} />
			<ModelingWorkbenchEditor
				{...props({
					draft,
					designSection,
					onDesignSectionChange: setDesignSection,
					onChange: setDraft,
					onUpdateField: (i, patch) =>
						setDraft((d) => ({ ...d, fields: d.fields.map((f, n) => (n === i ? { ...f, ...patch } : f)) })),
					onSave: () => saved(draft),
				})}
			/>
			</>
		);
	}
	await act(async () => root.render(<Harness />));
	await change(container.querySelector<HTMLInputElement>('[aria-label="模型名称"]')!, "新模型名称");
	await selectDesign("字段设计");
	await change(
		section("字段设计").querySelector<HTMLInputElement>('tbody input:not([type="checkbox"])')!,
		"amount_total",
	);
	await selectDesign("业务定义");
	await selectDesign("字段设计");
	expect(section("字段设计").querySelector<HTMLInputElement>('tbody input:not([type="checkbox"])')!.value).toBe(
		"amount_total",
	);
	await act(async () => button("保存草稿").click());
	expect(saved).toHaveBeenCalledOnce();
	expect(saved).toHaveBeenCalledWith(
		expect.objectContaining({
			name: "新模型名称",
			fields: [expect.objectContaining({ name: "amount_total" })],
		}),
	);
});
it("opens the hidden section that contains validation errors", async () => {
	const onDesignSectionChange = vi.fn();
	const base = { designSection: "business" as const, onDesignSectionChange };
	await act(async () => root.render(<ModelingWorkbenchEditor {...props(base)} />));
	expect(onDesignSectionChange).not.toHaveBeenCalled();
	await act(async () =>
		root.render(<ModelingWorkbenchEditor {...props({ ...base, validationErrors: { fields: "请补充字段" } })} />),
	);
	expect(onDesignSectionChange).toHaveBeenLastCalledWith("fields");
	await act(async () =>
		root.render(<ModelingWorkbenchEditor {...props({ ...base, validationErrors: { name: "请填写名称" } })} />),
	);
	expect(onDesignSectionChange).toHaveBeenLastCalledWith("business");
});

it("places visual commands and records in one header without duplicating the save", async () => {
	const saved = vi.fn(),
		dialog = vi.fn();
	const model = { id: "model", revision: 1, checksum: "checksum", status: "DRAFT", planId: "" } as ModelSpecView;
	await act(async () =>
		root.render(
			<ModelWorkbenchHeader enabled heading={<strong>模型名称</strong>} auxiliaryActions={<button>导入字段</button>}>
				<ModelingWorkbenchEditor {...props({ selectedModel: model, onSave: saved, onDialog: dialog })} />
			</ModelWorkbenchHeader>,
		),
	);
	const header = container.querySelector('section[aria-label="模型统一操作栏"]')!;
	expect(header.contains(button("保存草稿"))).toBe(true);
	expect(container.querySelector(".dmx-workbench-editor")!.querySelector('[role="toolbar"]')).toBeNull();
	expect(Array.from(container.querySelectorAll("button")).filter((b) => b.textContent === "保存草稿")).toHaveLength(1);
	await act(async () => button("保存草稿").click());
	expect(saved).toHaveBeenCalledOnce();
	const menu = header.querySelector("details")!;
	expect(menu.open).toBe(false);
	await act(async () => menu.querySelector("summary")!.click());
	expect(menu.open).toBe(true);
	await act(async () => button("版本记录").click());
	expect(dialog).toHaveBeenCalledWith("versions");
	expect(menu.open).toBe(false);
});
it("exposes relationship graph, release history, logs and delete actions inside the secondary menu", async () => {
	const onGoToGraph = vi.fn(),
		onRemoveModel = vi.fn(),
		onDialog = vi.fn();
	const model = {
		id: "model",
		revision: 1,
		checksum: "checksum",
		status: "DRAFT",
		planId: "",
		compatibilityMode: "CANONICAL",
	} as ModelSpecView;
	await act(async () =>
		root.render(
			<ModelWorkbenchHeader enabled heading={<strong>模型名称</strong>} auxiliaryActions={null}>
				<ModelingWorkbenchEditor
					{...props({ selectedModel: model, onGoToGraph, onRemoveModel, onDialog })}
				/>
			</ModelWorkbenchHeader>,
		),
	);
	const header = container.querySelector('section[aria-label="模型统一操作栏"]')!;
	// Persisted models display the 5-card strip below the header, avoiding duplicate inline status text.
	expect(header.querySelector(".dmx-workbench-status-slot")?.textContent).toBe("");
	const menu = header.querySelector("details")!;
	await act(async () => menu.querySelector("summary")!.click());
	await act(async () => button("查看关联").click());
	expect(onGoToGraph).toHaveBeenCalledOnce();
	expect(menu.open).toBe(false);
	await act(async () => menu.querySelector("summary")!.click());
	await act(async () => button("发布记录").click());
	expect(onDialog).toHaveBeenCalledWith("releases");
	await act(async () => menu.querySelector("summary")!.click());
	await act(async () => button("生命周期日志").click());
	expect(onDialog).toHaveBeenCalledWith("logs");
	await act(async () => menu.querySelector("summary")!.click());
	await act(async () => button("删除").click());
	expect(onRemoveModel).toHaveBeenCalledOnce();
	await act(async () => menu.querySelector("summary")!.click());
	expect(menu.open).toBe(true);
	await act(async () => {
		document.body.dispatchEvent(new MouseEvent("pointerdown", { bubbles: true }));
	});
	expect(menu.open).toBe(false);
});
it("places code commands in the same header and keeps permission checks", async () => {
	const save = vi.fn();
	const code = {
		context: { allowedActions: ["SAVE", "VALIDATE"] },
		busy: "",
		conflict: false,
		dirty: true,
		canMaintain: true,
		onSave: save,
		onValidate: vi.fn(),
	} as unknown as AdvancedDbtWorkspaceProps;
	const render = (canMaintain: boolean) =>
		root.render(
			<ModelWorkbenchHeader enabled heading={<strong>代码模型</strong>} auxiliaryActions={null}>
				<ModelCodeEditorActions {...code} canMaintain={canMaintain} />
			</ModelWorkbenchHeader>,
		);
	await act(async () => render(true));
	expect(container.querySelector('section[aria-label="模型统一操作栏"]')!.contains(button("保存草稿"))).toBe(true);
	await act(async () => button("保存草稿").click());
	expect(save).toHaveBeenCalledOnce();
	await act(async () => render(false));
	expect(button("保存草稿").disabled).toBe(true);
});
