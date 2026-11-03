// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { EMPTY_IMPORT_DEFAULTS, initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { ImportSemanticsTable } from "./ReverseImportSemanticsTable";

vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: Array<{ key: string; render?: (v: unknown, row: unknown) => ReactNode }>;
		dataSource: Array<{ key: string }>;
	}) => (
		<div data-testid="table">
			{dataSource.slice(0, 50).map((row) => (
				<div key={row.key}>
					{columns.map((column) => (
						<span key={column.key}>{column.render?.(undefined, row)}</span>
					))}
				</div>
			))}
		</div>
	),
}));
let host: HTMLDivElement;
let root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia = vi.fn().mockImplementation(() => ({
		matches: false,
		addListener: vi.fn(),
		removeListener: vi.fn(),
		addEventListener: vi.fn(),
		removeEventListener: vi.fn(),
	}));
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});
afterEach(() => {
	act(() => root.unmount());
	host.remove();
});
function choose(label: string, value: string) {
	const input = host.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`);
	if (!input) throw new Error(label);
	act(() => {
		input.value = value;
		input.dispatchEvent(new Event("change", { bubbles: true }));
	});
}
function click(label: string) {
	const button = Array.from(host.querySelectorAll("button")).find((value) => value.textContent?.trim() === label);
	if (!button) throw new Error(label);
	act(() => button.click());
}
async function render(
	count = 1_000,
	mixedTypes = false,
	unselected: string[] = [],
	classificationFloors?: Record<string, string>,
) {
	const inspection = {
		package: {
			models: Array.from({ length: count }, (_, i) => ({
				dbtUniqueId: `model.pm.m${i}`,
				name: `m${i}`,
				columns: [{ name: "id" }],
				semantics: {
					modelType: mixedTypes && i === 1 ? "APPLICATION" : "FACT",
					layer: "DWD",
					domainCode: "PM",
					valueSource: { layer: i % 2 === 0 ? "DIRECTORY_RULE" : "PACKAGE_META" },
					overrideSource: "dts_project.yml#rules[1]",
				},
				conversion: { mode: i === 999 ? "BLOCKED" : "DBT_BACKED" },
			})),
		},
	} as unknown as DbtArchiveInspection;
	const defaults = { ...EMPTY_IMPORT_DEFAULTS, securityLevel: "SECRET" };
	const effective = resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, [], {});
	const apply = vi.fn();
	const restore = vi.fn();
	await act(async () =>
		root.render(
			<ImportSemanticsTable
				inspection={inspection}
				selected={Object.keys(effective).filter((id) => !unselected.includes(id))}
				onSelected={vi.fn()}
				semanticOverrides={effective}
				onSemanticOverride={vi.fn()}
				businessProcesses={[{ id: "bp", name: "建设", processId: "BP", domainId: "d" }] as never}
				dataMarts={[]}
				subjectDomains={[]}
				domainMappings={{ PM: "d" }}
				batchControls={{
					defaults,
					custom: [],
					customFields: {},
					onChange: vi.fn(),
					onInherit: vi.fn(),
					classificationFloors,
					onApplyChanges: apply,
					onInheritMany: restore,
				}}
			/>,
		),
	);
	return { apply, restore };
}
it("filters provenance and sets/restores the entire 500-model result rather than its mounted page", async () => {
	const { apply, restore } = await render();
	choose("取值来源字段", "layer");
	choose("取值来源", "DIRECTORY_RULE");
	choose("批量设置值", "ADS");
	click("应用到筛选模型");
	expect(apply).toHaveBeenCalledTimes(1);
	const [changes, fields] = apply.mock.calls[0];
	expect(Object.keys(changes)).toHaveLength(500);
	expect(changes["model.pm.m998"].layer).toBe("ADS");
	expect(changes["model.pm.m999"]).toBeUndefined();
	expect(fields).toEqual(["layer"]);
	click("筛选模型恢复继承");
	expect(restore).toHaveBeenCalledWith(Object.keys(changes), ["layer"]);
	expect(host.textContent).toContain("目录规则 1");
});
it("rejects a planning assignment for mixed model types without partially applying it", async () => {
	const { apply } = await render(2, true);
	choose("取值来源字段", "businessProcessId");
	choose("批量设置值", "bp");
	click("应用到筛选模型");
	expect(apply).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("明细表");
});

function typeKeyword(value: string) {
	const input = host.querySelector<HTMLInputElement>('input[aria-label="筛选模型"]');
	if (!input) throw new Error("Missing keyword input");
	const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
	act(() => {
		if (!setter) throw new Error("Missing native value setter");
		setter.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
}
it("excludes unselected and blocked models across every filtered page", async () => {
	const { apply } = await render(1_000, false, ["model.pm.m998"]);
	choose("取值来源字段", "layer");
	choose("批量设置值", "ADS");
	click("应用到筛选模型");
	const [changes] = apply.mock.calls[0];
	expect(Object.keys(changes)).toHaveLength(998);
	expect(changes["model.pm.m998"]).toBeUndefined();
	expect(changes["model.pm.m999"]).toBeUndefined();
});
it("retains keyword filtering when a provenance filter reduces the list below the paging threshold", async () => {
	const { apply } = await render(120);
	typeKeyword("m118");
	choose("取值来源字段", "layer");
	choose("取值来源", "DIRECTORY_RULE");
	expect(host.querySelector('input[aria-label="筛选模型"]')).not.toBeNull();
	choose("批量设置值", "ADS");
	click("应用到筛选模型");
	expect(Object.keys(apply.mock.calls[0][0])).toEqual(["model.pm.m118"]);
});
it("keeps model rows and bulk settings above the sealed upstream floor", async () => {
	const { apply } = await render(3, false, [], { "model.pm.m0": "CONFIDENTIAL" });
	const option = (id: string, value: string) =>
		host.querySelector<HTMLOptionElement>(`select[aria-label="${id} 发布密级"] option[value="${value}"]`);
	expect(option("model.pm.m0", "SECRET")?.disabled).toBe(true);
	expect(option("model.pm.m0", "CONFIDENTIAL")?.disabled).toBe(false);
	expect(option("model.pm.m1", "PUBLIC")?.disabled).toBe(false);
	choose("取值来源字段", "standardBindings");
	choose("批量设置值", "SECRET");
	click("应用到筛选模型");
	expect(apply).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("上游封存密级");
});

it("separates model names from import status and confines raw identifiers and codes to row details", async () => {
	const inspected = {
		package: {
			models: [
				{
					dbtUniqueId: "model.pm.dim_types",
					name: "dim_types",
					columns: [{ name: "id" }],
					semantics: { modelType: "DIMENSION", layer: "DIM" },
					conversion: { mode: "DBT_BACKED", reasonCodes: ["SQL_VALUES", "SQL_CONSTANT"] },
				},
				{
					dbtUniqueId: "model.pm.incomplete",
					name: "incomplete",
					columns: [{ name: "id" }],
					semantics: {},
					conversion: { mode: "BLOCKED", reasonCodes: ["MISSING_GRAIN"] },
				},
				{
					dbtUniqueId: "model.pm.cycle",
					name: "cycle",
					columns: [{ name: "id" }],
					semantics: {},
					conversion: { mode: "BLOCKED", reasonCodes: ["DEPENDENCY_CYCLE"] },
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	await act(async () =>
		root.render(
			<ImportSemanticsTable
				inspection={inspected}
				selected={["model.pm.dim_types"]}
				onSelected={vi.fn()}
				semanticOverrides={{}}
				onSemanticOverride={vi.fn()}
				businessProcesses={[]}
				dataMarts={[]}
				subjectDomains={[]}
				domainMappings={{}}
			/>,
		),
	);
	const name = host.querySelector(".dmx-confirm-model > strong");
	expect(name?.textContent).toContain("dim_types");
	expect(name?.textContent).not.toContain("model.pm.dim_types");
	const statuses = host.querySelectorAll(".dmx-confirm-import-status");
	const status = statuses[0];
	expect(status?.textContent).toContain("可导入");
	expect(status?.textContent).toContain("保留 SQL");
	expect(status?.textContent).not.toContain("SQL_VALUES");
	expect(statuses[1]?.textContent).toContain("请补充粒度说明和业务主键");
	expect(statuses[2]?.textContent).toContain("模型依赖存在循环");
	const detail = host.querySelector<HTMLDetailsElement>('details[aria-label="模型技术详情 model.pm.dim_types"]');
	expect(detail?.open).toBe(false);
	expect(detail?.textContent).toContain("model.pm.dim_types");
	expect(detail?.textContent).toContain("SQL_VALUES");
});
