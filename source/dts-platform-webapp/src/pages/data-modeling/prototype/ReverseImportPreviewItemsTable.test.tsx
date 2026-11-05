// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { ModelSpecImportPreview, ModelSpecImportPreviewItem } from "@/api/modelSpecImportApi";
import { PreviewItemsTable } from "./ReverseImportPreviewItemsTable";

vi.mock("./ReverseImportSqlComparison", () => ({ ReverseImportSqlComparison: () => null }));
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
window.matchMedia ||= (query: string) => ({
	matches: false,
	media: query,
	onchange: null,
	addListener: () => {},
	removeListener: () => {},
	addEventListener: () => {},
	removeEventListener: () => {},
	dispatchEvent: () => false,
});
let unmount: (() => void) | undefined;
afterEach(() => {
	act(() => unmount?.());
	document.body.innerHTML = "";
});
const item = (
	id: string,
	domainId?: string,
	layer = "DWD",
	action: ModelSpecImportPreviewItem["action"] = "UPDATE",
): ModelSpecImportPreviewItem => ({
	dbtUniqueId: id,
	action,
	conversionMode: "DBT_BACKED",
	proposedModelSpec: { domainId, layer, businessName: `名称 ${id}` },
	issues: [],
});
function render(items: ModelSpecImportPreviewItem[]) {
	const preview = {
		runId: "run",
		previewHash: "hash",
		items,
		summary: { total: items.length },
	} as ModelSpecImportPreview;
	const changed = vi.fn();
	const root = createRoot(document.body.appendChild(document.createElement("div")));
	act(() =>
		root.render(
			<PreviewItemsTable
				preview={preview}
				selected={items.map((row) => row.dbtUniqueId)}
				requestedSelection={items.map((row) => row.dbtUniqueId)}
				conflictResolutions={{}}
				onConflictResolution={changed}
				fieldResolutions={{}}
				onFieldResolution={changed}
				domains={[
					{ domainId: "finance", name: "财务域", code: "FIN" },
					{ domainId: "project", name: "项目域", code: "PM" },
				]}
			/>,
		),
	);
	unmount = () => root.unmount();
	return { preview, changed };
}
function select(label: string, value: string) {
	const field = document.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`);
	expect(field, label).not.toBeNull();
	act(() => {
		if (field) {
			field.value = value;
			field.dispatchEvent(new Event("change", { bubbles: true }));
		}
	});
}
const rows = () => Array.from(document.querySelectorAll("tbody tr.ant-table-row")).map((row) => row.textContent || "");
describe("preview domain and layer filters", () => {
	it("combines snapshot domain, layer and changed-only filters without changing the frozen preview", () => {
		const original = [
			item("finance-detail", "finance"),
			item("finance-summary", "finance", "DWS"),
			item("project-detail", "project"),
			item("finance-unchanged", "finance", "DWD", "SKIP"),
		];
		const { preview, changed } = render(original);
		const saved = JSON.stringify(preview);
		select("按数据域筛选预览", "finance");
		expect(rows()).toHaveLength(3);
		select("按分层筛选预览", "DWD");
		expect(rows()).toHaveLength(2);
		const checkbox = document.querySelector<HTMLInputElement>('input[type="checkbox"]');
		act(() => checkbox?.click());
		expect(rows()).toHaveLength(1);
		expect(rows()[0]).toContain("finance-detail");
		expect(JSON.stringify(preview)).toBe(saved);
		expect(changed).not.toHaveBeenCalled();
	});

	it("keeps unbound models distinct from blocked rows without a model projection", () => {
		render([item("unbound"), { ...item("blocked"), action: "BLOCKED", proposedModelSpec: null }]);
		const field = document.querySelector<HTMLSelectElement>('select[aria-label="按数据域筛选预览"]');
		expect(field).not.toBeNull();
		const unbound = Array.from(field?.options || []).find((option) => option.textContent?.includes("未绑定数据域"));
		const absent = Array.from(field?.options || []).find((option) => option.textContent?.includes("未生成模型定义"));
		expect(unbound).toBeDefined();
		expect(absent).toBeDefined();
		expect(unbound?.value).not.toBe(absent?.value);
		select("按数据域筛选预览", unbound?.value || "");
		expect(rows()).toHaveLength(1);
		expect(rows()[0]).toContain("unbound");
		select("按数据域筛选预览", absent?.value || "");
		expect(rows()).toHaveLength(1);
		expect(rows()[0]).toContain("blocked");
	});

	it("resets paging for scope changes and retains keyword filtering for small results", () => {
		render(
			Array.from({ length: 240 }, (_, i) =>
				item(`model-${i}`, i % 2 ? "project" : "finance", i === 239 ? "DWS" : "DWD"),
			),
		);
		const pageTwo = document.querySelector("li.ant-pagination-item-2");
		act(() => pageTwo?.querySelector<HTMLElement>("a")?.click());
		expect(rows()[0]).toContain("model-50");
		select("按数据域筛选预览", "finance");
		expect(rows()[0]).toContain("model-0");
		expect(rows()).toHaveLength(50);
		select("按分层筛选预览", "DWS");
		expect(rows()).toHaveLength(0);
		expect(document.querySelector('input[aria-label="筛选模型"]')).not.toBeNull();
	});

	it("shows actions, conversion modes and issues in Chinese with the code only in brackets", () => {
		render([
			item("created", "finance", "DWD", "CREATE"),
			{
				...item("owned", "finance"),
				action: "BLOCKED",
				conversionMode: "BLOCKED",
				issues: [
					{
						code: "MODEL_IMPORT_NODE_ALREADY_OWNED",
						severity: "ERROR",
						fieldPath: "$.package.models[owned].dbtUniqueId",
						modelUniqueId: "owned",
						message: "该模型已归属“信息部”的部门公共层，不能再导入到“规划部”",
						recoveryAction: "请在导入时把所属部门选为“信息部”",
					},
				],
			},
		]);
		const [created, owned] = rows();
		expect(created).toContain("新建");
		expect(created).toContain("dbt 代码");
		expect(created).not.toContain("CREATE");
		expect(owned).toContain("不能导入");
		expect(owned).toContain(
			"该模型已归属“信息部”的部门公共层，不能再导入到“规划部”；处理建议：请在导入时把所属部门选为“信息部”（MODEL_IMPORT_NODE_ALREADY_OWNED）",
		);
		expect(owned).not.toContain("UNKNOWN");
		expect(owned).not.toContain("GENERAL");
		expect(owned).not.toContain("采用导入版本");
	});
});
