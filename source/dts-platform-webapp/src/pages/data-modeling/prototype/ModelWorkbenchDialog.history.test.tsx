// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWorkbenchDialog } from "./ModelWorkbenchDialog";

const api = vi.hoisted(() => ({ history: vi.fn(), lifecycle: vi.fn() }));
vi.mock("@/api/modelRevisionHistoryApi", () => ({ getModelRevisionHistory: api.history }));
vi.mock("@/api/modelSpecApi", () => ({
	getModelLifecycle: api.lifecycle,
	getModelSpecDependencies: vi.fn(),
	getModelSpecStageGates: vi.fn(),
}));
vi.mock("./ModelPublishDialog", () => ({ ModelPublishDialog: () => null }));
// Publication behavior is covered by the dedicated panel and dialog suites.
vi.mock("./ModelDefinitionPublicationPanel", () => ({ ModelDefinitionPublicationPanel: () => null }));
vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: { key?: string; dataIndex?: string; render?: (value: any, row: any) => unknown }[];
		dataSource: any[];
	}) => (
		<table>
			<tbody>
				{dataSource.map((row, index) => (
					<tr key={row.id || row.revision || index}>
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
const model = { id: "model-a", name: "dwd_order", revision: 1 } as ModelSpecView;
let host: HTMLDivElement, root: Root;
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.history.mockResolvedValue({
		currentRevision: 1,
		nextBeforeRevision: null,
		content: [{ revision: 1, checksum: "a".repeat(64), status: "DRAFT", savedAt: "2026-11-15T00:00:00Z" }],
	});
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

it("keeps saved designs readable when lifecycle records are unavailable", async () => {
	api.lifecycle.mockRejectedValue(new Error("生命周期记录暂不可用"));
	const open = vi.fn();
	await act(async () =>
		root.render(
			<ModelWorkbenchDialog
				dialog="versions"
				model={model}
				canMaintain={false}
				onClose={vi.fn()}
				onOpenRevision={open}
			/>,
		),
	);
	expect(document.body.textContent).toContain("r1 · 查看设计");
	expect(document.body.textContent).toContain("生命周期记录暂不可用");
	const button = Array.from(document.body.querySelectorAll("button")).find(
		(button) => button.textContent === "r1 · 查看设计",
	);
	await act(async () => button?.click());
	expect(open).toHaveBeenCalledWith(1);
});

it("preserves lifecycle events when the independent design history fails", async () => {
	api.history.mockRejectedValue(new Error("设计历史暂不可用"));
	api.lifecycle.mockResolvedValue({
		artifacts: [],
		events: [
			{
				id: "event-1",
				eventType: "COMPILE",
				revision: 1,
				status: "PASSED",
				actorId: "reader",
				createdAt: "2026-11-15T00:00:00Z",
				externalRef: null,
			},
		],
	});
	await act(async () =>
		root.render(<ModelWorkbenchDialog dialog="versions" model={model} canMaintain={false} onClose={vi.fn()} />),
	);
	expect(document.body.textContent).toContain("设计历史暂不可用");
	expect(document.body.textContent).toContain("COMPILE");
});
