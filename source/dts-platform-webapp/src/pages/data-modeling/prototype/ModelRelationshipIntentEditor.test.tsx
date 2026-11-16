// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

const state = vi.hoisted(() => ({ navigate: vi.fn() }));
vi.mock("react-router", () => ({ useNavigate: () => state.navigate }));
vi.mock("@/features/modeling/contracts/modelSpecV2Contract", async (importOriginal) => ({
	...(await importOriginal<Record<string, unknown>>()),
	isModelSpecReferenceTargetAllowed: () => true,
}));
import { ModelRelationshipIntentEditor } from "./ModelRelationshipIntentEditor";

let root: Root;
let container: HTMLDivElement;
let changed: ReturnType<typeof vi.fn>;
const dimension = {
	id: "dim-1",
	revision: 2,
	checksum: "a".repeat(64),
	name: "客户维度",
	modelType: "DIMENSION",
	fields: [{ name: "id", dataType: "text" }],
} as ModelSpecView;
function draft(configured = false): ModelSpecDraft {
	return {
		createKind: "fact",
		planId: "plan-1",
		implementationMode: "DESIGNER_GENERATED",
		implementationInputMode: "UPSTREAM_MODEL",
		implementationBase: null,
		grainStatement: "一笔付款",
		fields: [{ name: "customer_id", dataType: "text" }],
		fieldMappings: [{ sourceField: "src_0.customer_id", targetField: "customer_id" }],
		dependsOn: [{ modelSpecId: "ods-1", revision: 1 }, ...(configured ? [{ modelSpecId: "dim-1", revision: 2 }] : [])],
		dimensionRefs: [],
		joins: [],
		authoringImplementationInputs: [{ modelSpecId: "ods-1", revision: 1, checksum: "b".repeat(64) }],
		pipeline: null,
		relationshipIntents: configured
			? [
					{
						dimensionModelSpecId: "dim-1",
						dimensionRevision: 2,
						dimensionChecksum: "a".repeat(64),
						cardinality: "MANY_TO_ONE",
						keys: [{ factField: "customer_id", dimensionField: "id" }],
						referenceCheck: false,
						nullPolicy: "IGNORE",
					},
				]
			: [],
	} as ModelSpecDraft;
}
beforeEach(() => {
	vi.clearAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	changed = vi.fn();
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
async function mount(value = draft(), readOnly = false) {
	await act(async () =>
		root.render(
			<ModelRelationshipIntentEditor draft={value} models={[dimension]} readOnly={readOnly} onChange={changed} />,
		),
	);
}
const button = (text: string) =>
	[...container.querySelectorAll("button")].find((item) => item.textContent?.includes(text)) as HTMLButtonElement;

it("declares a logical dimension relationship without silently adding an SQL input, join or test", async () => {
	await mount();
	await act(async () => {
		const select = container.querySelector('[aria-label="新增维度关系"]') as HTMLSelectElement;
		select.value = "dim-1";
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
	const value = changed.mock.calls[0][0] as ModelSpecDraft;
	expect(value.dimensionRefs).toEqual([{ modelSpecId: "dim-1", revision: 2 }]);
	expect(value.dependsOn).toEqual([{ modelSpecId: "ods-1", revision: 1 }]);
	expect(value.joins).toEqual([]);
	expect(value.relationshipIntents?.[0].referenceCheck).toBe(false);
});
it("requires a separate confirmation before generating a join even when the actual input is already declared", async () => {
	await mount(draft(true));
	expect(button("按确认内容生成关联配置").disabled).toBe(true);
	const confirmation = [...container.querySelectorAll('input[type="checkbox"]')].find((input) =>
		input.parentElement?.textContent?.includes("已核对字段类型"),
	) as HTMLInputElement;
	await act(async () => confirmation.click());
	expect(button("按确认内容生成关联配置").disabled).toBe(false);
	await act(async () => button("按确认内容生成关联配置").click());
	expect(changed.mock.calls[0][0].joins).toEqual([
		{ inputIndex: 1, type: "LEFT", leftField: "src_0.customer_id", rightField: "src_1.id" },
	]);
	expect(changed.mock.calls[0][0].relationshipIntents[0].referenceCheck).toBe(false);
});
it("keeps viewing historical dimension designs available in a readonly model", async () => {
	await mount(draft(true), true);
	expect((container.querySelector("fieldset") as HTMLFieldSetElement).disabled).toBe(true);
	expect(button("查看维度设计").disabled).toBe(false);
	await act(async () => button("查看维度设计").click());
	expect(state.navigate).toHaveBeenCalledWith(expect.stringContaining("revision=2"));
	expect(changed).not.toHaveBeenCalled();
});
