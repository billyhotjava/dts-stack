// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelRevisionHistoryPage } from "@/api/modelRevisionHistoryApi";
import { ModelDefinitionHistory } from "./ModelDefinitionHistory";

const api = vi.hoisted(() => ({ history: vi.fn(), current: vi.fn(), restore: vi.fn(), source: vi.fn() }));
vi.mock("@/api/modelRevisionHistoryApi", () => ({ getModelRevisionHistory: api.history }));
vi.mock("@/api/modelSpecApi", () => ({ getModelSpec: api.current }));
vi.mock("@/api/modelDefinitionRestoreApi", () => ({
	restoreModelDefinition: api.restore,
	getModelDefinitionRestoreSource: api.source,
}));
vi.mock("./ModelDefinitionComparison", () => ({ ModelDefinitionComparison: () => null }));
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
	vi.resetAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.history.mockResolvedValue(page());
	api.current.mockResolvedValue({ id: "model-a", revision: 3, checksum: "3".repeat(64), status: "DRAFT" });
	api.restore.mockResolvedValue({
		modelSpec: { id: "model-a", revision: 4, checksum: "4".repeat(64), status: "DRAFT" },
		restoredFrom: {
			modelSpecId: "model-a",
			revision: 4,
			checksum: "4".repeat(64),
			sourceRevision: 2,
			sourceChecksum: "2".repeat(64),
			actorId: "author",
			comment: "",
			createdAt: "2026-11-16T00:00:00Z",
		},
	});
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (canRestore = true, blockedReason?: string) => {
	await act(async () =>
		root.render(
			<ModelDefinitionHistory modelId="model-a" canRestore={canRestore} restoreBlockedReason={blockedReason} />,
		),
	);
};
const click = async (text: string) => {
	const button = Array.from(host.querySelectorAll("button")).find((button) => button.textContent === text);
	expect(button).toBeTruthy();
	await act(async () => button?.click());
};

it("keeps provenance lazy and embeds restore in the original revision list", async () => {
	await render();
	expect(api.source).not.toHaveBeenCalled();
	expect(api.current).not.toHaveBeenCalled();
	expect(api.restore).not.toHaveBeenCalled();
	const row = Array.from(host.querySelectorAll("tr")).find((x) => x.textContent?.includes("V2"));
	const restore = Array.from(row?.querySelectorAll("button") || []).find((x) => x.textContent === "基于此版创建草稿");
	expect(restore).toBeTruthy();
	await act(async () => restore?.click());
	expect(host.textContent).toContain("来源设计：V2");
	await click("确认创建新草稿");
	expect(api.restore).toHaveBeenCalledWith(
		"model-a",
		2,
		expect.objectContaining({ sourceChecksum: "2".repeat(64), expectedRevision: 3 }),
	);
});
it("read-only or no edit permission keeps restore disabled", async () => {
	await render(false);
	expect(
		Array.from(host.querySelectorAll("button"))
			.filter((x) => x.textContent === "基于此版创建草稿")
			.every((x) => x.disabled),
	).toBe(true);
	expect(api.restore).not.toHaveBeenCalled();
});
it("forwards the existing unsaved-change protection to the restore action", async () => {
	await render(true, "请先保存或放弃工作台中尚未保存的修改。");
	const item = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === "基于此版创建草稿");
	await act(async () => item?.click());
	expect(host.textContent).toContain("请先保存或放弃");
	expect(Array.from(host.querySelectorAll("button")).find((x) => x.textContent === "确认创建新草稿")?.disabled).toBe(
		true,
	);
});
it("does not turn a committed draft into a failed command if the history refresh fails", async () => {
	await render();
	const item = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === "基于此版创建草稿");
	await act(async () => item?.click());
	api.history.mockRejectedValue({ response: { status: 503 } });
	await click("确认创建新草稿");
	expect(host.textContent).toContain("已创建草稿 V4");
	expect(host.textContent).toContain("设计版本读取失败");
	expect(host.textContent).not.toContain("未创建新草稿");
});
it("clears previously readable history after an explicit permission denial", async () => {
	api.history.mockResolvedValueOnce(page([3, 2], 2)).mockRejectedValueOnce({ response: { status: 403 } });
	await render();
	await click("查看更早版本");
	expect(host.textContent).not.toContain("V3");
	expect(host.textContent).not.toContain("V2");
	expect(host.textContent).toContain("当前账号无权访问");
});
it("a source read failure never displays the normal absent-provenance result", async () => {
	api.source.mockRejectedValue({ response: { status: 404 } });
	await render();
	const item = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === "版本来源");
	await act(async () => item?.click());
	expect(host.textContent).toContain("版本来源读取失败");
	expect(host.textContent).not.toContain("无独立恢复来源记录");
});
