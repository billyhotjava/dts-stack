// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelRevisionComparison } from "@/api/modelRevisionComparisonApi";
import { ModelDefinitionComparison } from "./ModelDefinitionComparison";

const api = vi.hoisted(() => ({ compare: vi.fn() }));
vi.mock("@/api/modelRevisionComparisonApi", () => ({ getModelRevisionComparison: api.compare }));
vi.mock("@/components/table", () => ({
	CompactTable: ({
		columns,
		dataSource,
	}: {
		columns: { key: string; render: (value: undefined, row: any) => unknown }[];
		dataSource: any[];
	}) => (
		<table>
			<tbody>
				{dataSource.map((row) => (
					<tr key={row.path}>
						{columns.map((column) => (
							<td key={column.key}>{column.render(undefined, row)}</td>
						))}
					</tr>
				))}
			</tbody>
		</table>
	),
}));
const answer = (offset = 0): ModelRevisionComparison => ({
	modelSpecId: "model-a",
	scope: "DESIGN_DEFINITION",
	fromVersion: { revision: 1, checksum: "a".repeat(64) },
	toVersion: { revision: 3, checksum: "b".repeat(64) },
	differences: {
		totalChanges: 41,
		totalAttentionChanges: 20,
		structureReviewRequired: true,
		offset,
		limit: 20,
		nextOffset: offset === 0 ? 20 : null,
		content: [
			{
				path: "/description",
				section: "DESIGN",
				kind: "MODIFIED",
				beforeValue: "旧描述",
				afterValue: "新描述",
				attention: [],
			},
		],
	},
});
let host: HTMLDivElement, root: Root;
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	api.compare.mockResolvedValue(answer());
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});
const render = async (modelId = "model-a") =>
	act(async () =>
		root.render(<ModelDefinitionComparison modelId={modelId} initialFromRevision={1} initialToRevision={3} />),
	);
const click = async (text: string) => {
	const button = Array.from(host.querySelectorAll("button")).find((button) => button.textContent === text);
	expect(button).toBeTruthy();
	await act(async () => button?.click());
};
const change = async (label: string, value: string) => {
	const input = host.querySelector<HTMLInputElement>(`[aria-label="${label}"]`);
	const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
	if (!input || !setter) throw new Error("Missing comparison input fixture");
	await act(async () => {
		setter.call(input, value);
		input.dispatchEvent(new Event("input", { bubbles: true }));
	});
};

it("reads only the chosen revisions and shows totals beyond the visible page", async () => {
	await render();
	expect(api.compare).not.toHaveBeenCalled();
	await click("比较设计");
	expect(api.compare).toHaveBeenCalledWith("model-a", 1, 3, 0);
	expect(host.textContent).toContain("41 项设计差异，20 项需关注");
	expect(host.textContent).toContain("结构相关变化需先核对部署计划");
	expect(host.textContent).toContain("旧描述");
});

it("rejects invalid revision input before making a request", async () => {
	await render();
	await change("基准修订", "0");
	expect(host.textContent).toContain("请输入大于0的整数修订号");
	await click("比较设计");
	expect(api.compare).not.toHaveBeenCalled();
});

it("clears the old result when the chosen revision changes", async () => {
	await render();
	await click("比较设计");
	await change("基准修订", "2");
	expect(host.textContent).not.toContain("旧描述");
	await click("比较设计");
	expect(api.compare).toHaveBeenLastCalledWith("model-a", 2, 3, 0);
});

it("uses the returned offset to read the next comparison page", async () => {
	api.compare.mockResolvedValueOnce(answer()).mockResolvedValueOnce(answer(20));
	await render();
	await click("比较设计");
	await click("下一批差异");
	expect(api.compare).toHaveBeenLastCalledWith("model-a", 1, 3, 20);
	expect(host.textContent).toContain("返回首批差异");
});

it("keeps an already read page on a temporary failure and retries the requested offset", async () => {
	api.compare
		.mockResolvedValueOnce(answer())
		.mockRejectedValueOnce(new Error("暂时无法读取"))
		.mockResolvedValueOnce(answer(20));
	await render();
	await click("比较设计");
	await click("下一批差异");
	expect(host.textContent).toContain("旧描述");
	expect(host.textContent).toContain("暂时无法读取");
	await click("重新加载");
	expect(api.compare).toHaveBeenLastCalledWith("model-a", 1, 3, 20);
});

it("does not turn a missing snapshot into no differences", async () => {
	api.compare.mockRejectedValue({ response: { status: 404 } });
	await render();
	await click("比较设计");
	expect(host.textContent).toContain("指定设计修订不存在或不可访问");
	expect(host.textContent).not.toContain("定义内容一致");
});

it("hides a previous result when access is denied", async () => {
	api.compare.mockResolvedValueOnce(answer()).mockRejectedValueOnce({ response: { status: 403 } });
	await render();
	await click("比较设计");
	await click("下一批差异");
	expect(host.textContent).not.toContain("旧描述");
	expect(host.textContent).toContain("当前账号无权访问");
	expect(host.textContent).not.toContain("重新加载");
});

it("does not show a late comparison from the previous model", async () => {
	let resolveOld!: (value: ModelRevisionComparison) => void;
	api.compare.mockImplementationOnce(
		() =>
			new Promise<ModelRevisionComparison>((resolve) => {
				resolveOld = resolve;
			}),
	);
	await render("old-model");
	await act(async () => {
		const button = Array.from(host.querySelectorAll("button")).find((button) => button.textContent === "比较设计");
		button?.click();
	});
	await render("new-model");
	await act(async () => resolveOld(answer()));
	expect(host.textContent).not.toContain("旧描述");
	expect(host.textContent).not.toContain("41 项设计差异");
});

it("reports equal definitions only after a successful comparison", async () => {
	const identical = answer();
	identical.differences = {
		totalChanges: 0,
		totalAttentionChanges: 0,
		structureReviewRequired: false,
		offset: 0,
		limit: 20,
		nextOffset: null,
		content: [],
	};
	api.compare.mockResolvedValue(identical);
	await render();
	expect(host.textContent).not.toContain("两个设计修订的定义内容一致");
	await click("比较设计");
	expect(host.textContent).toContain("两个设计修订的定义内容一致");
});
