// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({ preview: vi.fn(), assets: vi.fn(), tables: vi.fn() }));
vi.mock("@/api/apiClient", () => ({ default: { post: vi.fn(), get: vi.fn() } }));
vi.mock("@/api/platformApi", () => ({ listCatalogAssetsV2: mocks.assets, listTablesByDataset: mocks.tables }));
vi.mock("./services/modelFieldSources", async (original) => ({
	...(await original<typeof import("./services/modelFieldSources")>()),
	previewFieldSource: mocks.preview,
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ children, onClick, disabled }: any) => (
		<button type="button" onClick={onClick} disabled={disabled}>
			{children}
		</button>
	),
	Modal: ({ children, footer, title, onClose }: any) => (
		<div role="dialog">
			<h2>{title}</h2>
			<button type="button" onClick={onClose}>
				关闭
			</button>
			{children}
			{footer}
		</div>
	),
}));

import { ModelFieldSourceDialog } from "./ModelFieldSourceDialog";

let container: HTMLDivElement;
let root: Root;
const binding = {
	bindingId: "binding-1",
	resolvedVersion: "v1",
	sourceId: "table-1",
	sourceType: "CATALOG_TABLE",
	displayName: "客户来源",
	locator: { assetId: "table-1" },
};
const context: any = { planId: "plan-1", sources: [binding], models: [] };
const draft: any = {
	base: null,
	createKind: "dimension-table",
	planId: "plan-1",
	fields: [
		{
			name: "customer_id",
			dataType: "BIGINT",
			displayName: "客户",
			nullable: false,
			role: "KEY",
			securityLevel: "SECRET",
		},
	],
	fieldMappings: [],
	sourceRefs: [],
	dependsOn: [],
	implementationInputMode: "",
	standardBindings: [],
	casts: {},
	filters: [],
	joins: [],
	aggregations: [],
	groupBy: [],
	deduplicateBy: [],
};
const preview = {
	version: "v1",
	inputMode: "PHYSICAL_ASSET",
	input: { sourceBindingId: "binding-1", resolvedVersion: "v1" },
	canAssociate: true,
	reason: null,
	fields: [
		{
			name: "source_id",
			rawType: "int8",
			modelType: "BIGINT",
			nullable: false,
			comment: "来源编号",
			securityLevel: "SECRET",
			warnings: [],
		},
	],
};
const flush = async () => {
	await act(async () => {
		await Promise.resolve();
	});
};
async function select(label: string, value: string) {
	await act(async () => {
		const element = container.querySelector(`select[aria-label="${label}"]`) as HTMLSelectElement;
		element.value = value;
		element.dispatchEvent(new Event("change", { bubbles: true }));
	});
	await flush();
}
async function click(text: string) {
	const button = [...container.querySelectorAll("button")].find((button) => button.textContent === text)!;
	await act(async () => button.click());
	await flush();
}
function render(mode: "import" | "association", onApply = vi.fn(), onClose = vi.fn()) {
	act(() =>
		root.render(
			<ModelFieldSourceDialog
				mode={mode}
				context={context}
				draft={draft}
				onApply={onApply}
				onClose={onClose}
				onMaintainSources={vi.fn()}
			/>,
		),
	);
	return { onApply, onClose };
}
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	mocks.preview.mockReset().mockResolvedValue(preview);
	mocks.assets.mockResolvedValue({ content: [{ legacyDatasetId: "dataset-1", datasetName: "目录来源" }] });
	mocks.tables.mockResolvedValue({ content: [{ id: "view-1", name: "v_customer" }] });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
describe("field source editing", () => {
	it("associates an unsaved dimension field to a differently named source and rechecks the version", async () => {
		const { onApply } = render("association");
		await select("字段来源", "physical:binding-1");
		await select("来源字段 customer_id", "source_id");
		await click("应用到草稿");
		expect(onApply).toHaveBeenCalledTimes(1);
		expect(onApply.mock.calls[0][0]).toMatchObject({
			fieldMappings: [{ targetField: "customer_id", sourceField: "src_0.source_id" }],
			implementationInputMode: "PHYSICAL_ASSET",
			fields: draft.fields,
		});
		expect(mocks.preview).toHaveBeenLastCalledWith(expect.objectContaining({ expectedVersion: "v1" }));
		expect(mocks.preview.mock.calls[0][0]).not.toHaveProperty("ownerModelSpecId");
	});
	it("cancel keeps the original fields and mappings untouched", async () => {
		const { onApply, onClose } = render("association");
		await select("字段来源", "physical:binding-1");
		await select("来源字段 customer_id", "source_id");
		await click("取消");
		expect(onApply).not.toHaveBeenCalled();
		expect(onClose).toHaveBeenCalledOnce();
		expect(draft.fieldMappings).toEqual([]);
	});
	it("a source change blocks apply and preserves user selections", async () => {
		const { onApply } = render("association");
		await select("字段来源", "physical:binding-1");
		await select("来源字段 customer_id", "source_id");
		mocks.preview.mockRejectedValueOnce(new Error("来源版本已变化"));
		await click("应用到草稿");
		expect(onApply).not.toHaveBeenCalled();
		expect(container.querySelector('[role="alert"]')?.textContent).toContain("版本已变化");
		expect((container.querySelector('[aria-label="来源字段 customer_id"]') as HTMLSelectElement).value).toBe(
			"source_id",
		);
	});
	it("imports a real view-shaped metadata response without associating or changing existing business roles", async () => {
		mocks.preview.mockResolvedValue({
			...preview,
			input: null,
			inputMode: null,
			canAssociate: false,
			reason: "仅复制结构",
		});
		const { onApply } = render("import");
		await flush();
		await select("目录数据集", "dataset-1");
		await select("目录表或视图", "view-1");
		await click("应用到草稿");
		expect(mocks.preview.mock.calls[0][0]).toMatchObject({ kind: "CATALOG_TABLE", tableId: "view-1" });
		expect(onApply.mock.calls[0][0].fields).toHaveLength(2);
		expect(onApply.mock.calls[0][0].fields[0].role).toBe("KEY");
		expect(onApply.mock.calls[0][0].fieldMappings).toEqual([]);
	});
	it("never silently assigns a type or public classification to unknown metadata", async () => {
		mocks.preview.mockResolvedValue({
			...preview,
			fields: [{ ...preview.fields[0], modelType: null, securityLevel: null, warnings: ["不支持自动转换"] }],
		});
		const { onApply } = render("import");
		await select("字段来源", "physical:binding-1");
		await click("应用到草稿");
		expect(onApply).not.toHaveBeenCalled();
		expect(container.querySelector('[role="alert"]')?.textContent).toContain("目标类型和密级");
	});

	it("associates an unbuilt upstream using only its logical revision", async () => {
		const reference = { modelSpecId: "upstream-1", revision: 3, checksum: "a".repeat(64) };
		mocks.preview.mockResolvedValue({ ...preview, inputMode: "UPSTREAM_MODEL", input: reference });
		const onApply = vi.fn();
		act(() =>
			root.render(
				<ModelFieldSourceDialog
					mode="association"
					context={{
						...context,
						models: [
							{ id: "upstream-1", name: "付款明细", revision: 3, checksum: reference.checksum, status: "DRAFT" },
						],
					}}
					draft={{ ...draft, createKind: "summary" }}
					onApply={onApply}
					onClose={vi.fn()}
					onMaintainSources={vi.fn()}
				/>,
			),
		);
		await select("字段来源", "upstream:upstream-1");
		await select("来源字段 customer_id", "source_id");
		await click("应用到草稿");
		expect(onApply).toHaveBeenCalledTimes(1);
		expect(onApply.mock.calls[0][0]).toMatchObject({
			dependsOn: [{ modelSpecId: "upstream-1", revision: 3 }],
			authoringImplementationInputs: [reference],
			fieldMappings: [{ targetField: "customer_id", sourceField: "src_0.source_id" }],
		});
		expect(onApply.mock.calls[0][0].authoringImplementationInputs[0]).not.toHaveProperty("implementationRevision");
	});
});
