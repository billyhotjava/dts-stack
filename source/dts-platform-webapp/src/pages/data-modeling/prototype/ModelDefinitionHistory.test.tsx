// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelRevisionHistoryPage } from "@/api/modelRevisionHistoryApi";
import { ModelDefinitionHistory } from "./ModelDefinitionHistory";

const api = vi.hoisted(() => ({ history: vi.fn() }));
vi.mock("@/api/modelRevisionHistoryApi", () => ({ getModelRevisionHistory: api.history }));
vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: { key?: string; dataIndex?: string; render?: (value: unknown, row: any) => unknown }[];
		dataSource: any[];
	}) => (
		<table>
			<tbody>
				{dataSource.map((row) => (
					<tr key={row.revision}>
						{columns.map((column, index) => (
							<td key={column.key || column.dataIndex || index}>
								{column.render ? column.render(row[column.dataIndex || ""], row) : row[column.dataIndex || ""]}
							</td>
						))}
					</tr>
				))}
			</tbody>
		</table>
	),
}));
let host: HTMLDivElement;
let root: Root;
const page = (revisions = [3, 2], nextBeforeRevision: number | null = null): ModelRevisionHistoryPage => ({
	currentRevision: 3,
	nextBeforeRevision,
	content: revisions.map((revision) => ({
		revision,
		checksum: String(revision).repeat(64),
		status: "DRAFT",
		savedAt: "2026-11-15T00:00:00Z",
	})),
});
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.history.mockResolvedValue(page());
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (id = "model-a", open?: (revision: number) => void) => {
	await act(async () => root.render(<ModelDefinitionHistory modelId={id} onOpenRevision={open} />));
};
const click = async (text: string) => {
	const button = Array.from(host.querySelectorAll("button")).find((button) => button.textContent === text);
	expect(button).toBeTruthy();
	await act(async () => button?.click());
};

it("shows saved design revisions without any build or lifecycle event", async () => {
	const open = vi.fn();
	await render("model-a", open);
	expect(api.history).toHaveBeenCalledWith("model-a", null);
	expect(host.textContent).toContain("V3 · 查看设计");
	expect(host.textContent).toContain("当前版本");
	await click("V2 · 查看设计");
	expect(open).toHaveBeenCalledWith(2);
});

it("uses the exact older-revision cursor and keeps only one visible page", async () => {
	api.history.mockResolvedValueOnce(page([3, 2], 2)).mockResolvedValueOnce(page([1]));
	await render();
	await click("查看更早版本");
	expect(api.history).toHaveBeenLastCalledWith("model-a", 2);
	expect(host.textContent).toContain("V1");
	expect(host.textContent).not.toContain("V3");
});

it("keeps the visible page on a later request failure and retries the same cursor", async () => {
	api.history
		.mockResolvedValueOnce(page([3, 2], 2))
		.mockRejectedValueOnce(new Error("网络中断"))
		.mockResolvedValueOnce(page([1]));
	await render();
	await click("查看更早版本");
	expect(host.textContent).toContain("V3");
	expect(host.textContent).toContain("网络中断");
	await click("重新加载");
	expect(api.history).toHaveBeenLastCalledWith("model-a", 2);
	expect(host.textContent).toContain("V1");
});

it("reports a failed read instead of claiming that no design revisions exist", async () => {
	api.history.mockRejectedValue(new Error("history unavailable"));
	await render();
	expect(host.textContent).toContain("设计版本读取失败");
	expect(host.textContent).not.toContain("本页暂无可显示的设计版本");
});

it("ignores a late response from the previously selected model", async () => {
	let resolveOld!: (value: ModelRevisionHistoryPage) => void;
	api.history
		.mockImplementationOnce(
			() =>
				new Promise<ModelRevisionHistoryPage>((resolve) => {
					resolveOld = resolve;
				}),
		)
		.mockResolvedValueOnce(page([9]));
	await render("model-old");
	await render("model-new");
	await act(async () => resolveOld(page([1])));
	expect(host.textContent).toContain("V9");
	expect(host.textContent).not.toContain("V1");
});

it("offers a visible empty page and a route to older visible revisions", async () => {
	api.history.mockResolvedValue(page([], 2));
	await render();
	expect(host.textContent).toContain("本页暂无可显示的设计版本");
	expect(host.textContent).toContain("查看更早版本");
});
