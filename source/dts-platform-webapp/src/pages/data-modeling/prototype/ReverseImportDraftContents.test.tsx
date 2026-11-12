// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecImportApplyResult, ModelSpecImportPreview } from "@/api/modelSpecImportApi";
import { CompleteStep } from "./ReverseImportCompleteStep";
import { PreviewItemsTable } from "./ReverseImportPreviewItemsTable";

vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: Array<{ key: string; dataIndex?: string; render?: (value: unknown, row: any) => unknown }>;
		dataSource: any[];
	}) => (
		<table>
			<tbody>
				{dataSource.map((row) => (
					<tr key={row.key}>
						{columns.map((column) => (
							<td key={column.key || column.dataIndex}>
								{(column.render ? column.render(undefined, row) : row[column.dataIndex || ""]) as any}
							</td>
						))}
					</tr>
				))}
			</tbody>
		</table>
	),
}));
const uniqueId = "model.patent_reverse_model.dim_patent_lifecycle_status";
const preview: ModelSpecImportPreview = {
	runId: "preview-patent",
	previewHash: "hash",
	summary: { total: 1, ready: 1, create: 1, update: 0, skip: 0, conflict: 0, blocked: 0 },
	items: [
		{
			dbtUniqueId: uniqueId,
			action: "CREATE",
			conversionMode: "DBT_BACKED",
			issues: [],
			proposedModelSpec: {
				name: "专利状态草稿",
				description: "生命周期编码",
				modelType: "DIMENSION",
				layer: "DWD",
				domainId: null,
				grain: { statement: "每个专利状态编码一行", keys: ["patent_status_code"] },
				fields: [
					{ name: "patent_status_code", displayName: "状态编码", dataType: "text", nullable: false, role: "KEY" },
				],
				sourceRefs: [],
				dependsOn: [],
			},
			proposedImplementation: { command: { projectKey: "patent_reverse_model", dbtUniqueId: uniqueId } },
		},
	],
};
const result = (status = "FAILED", modelSpecId: string | null = null) =>
	({
		attemptId: "attempt",
		runId: preview.runId,
		status: status === "CREATED" ? "SUCCESS" : "FAILED",
		summary: {
			selected: 1,
			pending: 0,
			succeeded: status === "CREATED" ? 1 : 0,
			created: status === "CREATED" ? 1 : 0,
			updated: 0,
			skipped: 0,
			failed: status === "FAILED" ? 1 : 0,
			blocked: 0,
		},
		items: [
			{
				dbtUniqueId: uniqueId,
				status,
				modelSpecId,
				revision: modelSpecId ? 1 : null,
				issues:
					status === "FAILED"
						? [{ code: "MODEL_IMPORT_CANDIDATE_FAILED", message: "本次执行失败", severity: "ERROR" }]
						: [],
			},
		],
	}) as unknown as ModelSpecImportApplyResult;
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
const button = (name: string) =>
	Array.from(host.querySelectorAll("button")).find((b) => b.textContent?.trim() === name);
async function openContent() {
	expect(button("查看导入内容")).toBeDefined();
	await act(async () => button("查看导入内容")!.click());
	const dialog = host.querySelector('[role="dialog"]');
	expect(dialog?.textContent).toContain("专利状态草稿");
	expect(dialog?.textContent).toContain("patent_status_code");
	expect(dialog?.textContent).toContain("状态编码");
	expect(dialog?.textContent).toContain("每个专利状态编码一行");
}
it("keeps the proposed model content inspectable after an apply transaction fails without a model id", async () => {
	const advanced = vi.fn();
	await act(async () =>
		root.render(
			<CompleteStep preview={preview} result={result()} onOpenAdvanced={advanced} onOpenWorkbench={vi.fn()} />,
		),
	);
	await openContent();
	expect(advanced).not.toHaveBeenCalled();
	expect(host.querySelector('[role="alert"]')?.textContent).toContain("MODEL_IMPORT_CANDIDATE_FAILED");
});
it("allows inspecting blocked preview candidates before an apply result exists", async () => {
	const blocked = { ...preview, items: [{ ...preview.items[0], action: "BLOCKED" as const }] };
	await act(async () =>
		root.render(
			<PreviewItemsTable
				preview={blocked}
				selected={[]}
				requestedSelection={[uniqueId]}
				conflictResolutions={{}}
				fieldResolutions={{}}
				onConflictResolution={vi.fn()}
				onFieldResolution={vi.fn()}
			/>,
		),
	);
	await openContent();
});
it("explains unavailable retained content without enabling a link to a nonexistent draft", async () => {
	await act(async () =>
		root.render(<CompleteStep preview={null} result={result()} onOpenAdvanced={vi.fn()} onOpenWorkbench={vi.fn()} />),
	);
	expect(button("查看导入内容")?.disabled).toBe(true);
	expect(host.textContent).toContain("预览内容不可用");
	expect(button("进入模型代码模式")).toBeUndefined();
});
it("preserves the existing successful model action alongside the import content", async () => {
	await act(async () =>
		root.render(
			<CompleteStep
				preview={preview}
				result={result("CREATED", "saved-model")}
				onOpenAdvanced={vi.fn()}
				onOpenWorkbench={vi.fn()}
			/>,
		),
	);
	expect(button("进入模型代码模式")).toBeDefined();
	await openContent();
});
