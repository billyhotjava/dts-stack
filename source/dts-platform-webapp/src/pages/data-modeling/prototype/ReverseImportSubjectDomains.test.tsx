// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { EMPTY_IMPORT_DEFAULTS, ReverseImportBatchSettings } from "./ReverseImportBatchSettings";
import { ImportSemanticsTable } from "./ReverseImportSemanticsTable";

vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: Array<{ key: string; render?: (value: unknown, row: unknown) => ReactNode }>;
		dataSource: Array<{ key: string }>;
	}) => (
		<div>
			{dataSource.map((row) => (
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
const subject = (id: string, martId: string) =>
	({
		id,
		martId,
		code: id.toUpperCase(),
		name: id,
		status: "CURRENT",
	}) as SubjectDomainView;
async function batch(martId: string, subjects: SubjectDomainView[] = []) {
	await act(async () =>
		root.render(
			<ReverseImportBatchSettings
				context={{ domains: [], businessProcesses: [], dataMarts: [], subjectDomains: subjects }}
				controls={{
					defaults: { ...EMPTY_IMPORT_DEFAULTS, dataMartId: martId },
					custom: [],
					onChange: vi.fn(),
					onInherit: vi.fn(),
				}}
			/>,
		),
	);
	return host.querySelector<HTMLSelectElement>('[aria-label="整包主题域"]')!;
}
function expectMaintenanceHelp(element: Element) {
	expect(element.textContent).toContain("草稿");
	expect(element.textContent).toContain("确认发布");
	expect(element.textContent).toContain("重新进入导入页面");
	const link = element.querySelector("a");
	expect(link?.textContent).toBe("主题域管理");
	expect(link?.getAttribute("href")).toBe("#/data-architecture?view=subjects");
	expect(link?.getAttribute("target")).toBe("_blank");
	expect(link?.getAttribute("rel")).toContain("noopener");
}
it("distinguishes an unselected mart from a mart with no confirmed subject and explains how to make drafts selectable", async () => {
	let select = await batch("");
	expect(select.disabled).toBe(true);
	expect(select.options[0].textContent).toBe("请先选择数据集市");
	expect(host.querySelector("a")).toBeNull();
	select = await batch("mart");
	expect(select.disabled).toBe(false);
	expect(select.options).toHaveLength(1);
	expect(select.options[0].textContent).toBe("该数据集市无已确认主题域");
	expectMaintenanceHelp(select.closest("label")!);
});
it("offers only subjects of the selected mart without an empty-state warning", async () => {
	const select = await batch("mart", [
		subject("patent", "mart"),
		subject("progress", "mart"),
		subject("other", "other-mart"),
	]);
	expect(Array.from(select.options, (option) => option.value)).toEqual(["", "patent", "progress"]);
	expect(host.querySelector("a")).toBeNull();
});
it("explains the same empty state in per-model application settings without creating a fake selectable subject", async () => {
	const id = "model.patent.ads_patent";
	const inspection = {
		package: {
			models: [
				{
					dbtUniqueId: id,
					name: "ads_patent",
					columns: [{ name: "id" }],
					semantics: { modelType: "APPLICATION", layer: "ADS" },
					conversion: { mode: "DBT_BACKED" },
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	await act(async () =>
		root.render(
			<ImportSemanticsTable
				inspection={inspection}
				selected={[id]}
				onSelected={vi.fn()}
				semanticOverrides={{ [id]: { modelUniqueId: id, modelType: "APPLICATION", dataMartId: "mart" } }}
				onSemanticOverride={vi.fn()}
				businessProcesses={[]}
				dataMarts={[]}
				subjectDomains={[]}
				domainMappings={{}}
			/>,
		),
	);
	const select = host.querySelector<HTMLSelectElement>(`[aria-label="${id} 主题域"]`)!;
	expect(select.options).toHaveLength(1);
	expectMaintenanceHelp(select.closest("label")!);
});
