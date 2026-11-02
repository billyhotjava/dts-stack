// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ImportDeliveryHistory } from "@/api/modelImportDeliveryApi";
import { ReverseImportDeliveryHistory } from "./ReverseImportDeliveryHistory";

const history = vi.hoisted(() => vi.fn());
vi.mock("@/api/modelImportDeliveryApi", () => ({ getImportDeliveryHistory: history }));

let host: HTMLDivElement;
let root: Root;
const onOpen = vi.fn();
const rows: ImportDeliveryHistory[] = Array.from({ length: 12 }, (_, index) => ({
	runId: `batch-${index + 1}`,
	status: "PREVIEWED",
	createdAt: "2026-11-02T02:11:17Z",
	modelCount: index + 6,
}));
const button = (label: string) =>
	Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.trim() === label);
const render = async (planId = "plan-a") => {
	await act(async () => root.render(<ReverseImportDeliveryHistory planId={planId} onOpen={onOpen} />));
};
const click = async (label: string) => {
	const target = button(label);
	expect(target, label).toBeDefined();
	await act(async () => target!.click());
};

beforeEach(() => {
	vi.clearAllMocks();
	history.mockResolvedValue(rows);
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
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
});

it("shows history as a paginated table and opens the selected batch", async () => {
	await render();
	expect(history).toHaveBeenCalledWith("plan-a");
	expect(Array.from(host.querySelectorAll("th")).map((cell) => cell.textContent)).toEqual([
		"导入时间",
		"批次编号",
		"模型数",
		"预览状态",
		"操作",
	]);
	expect(host.textContent).toContain("2026-11-02");
	expect(host.textContent).not.toContain("11/2/2026");
	expect(host.textContent).toContain("已生成预览");
	expect(host.textContent).not.toContain("导入成功");
	const actions = Array.from(host.querySelectorAll("button")).filter((item) => item.textContent === "查看批次进度");
	expect(actions).toHaveLength(10);
	await act(async () => actions[3].click());
	expect(onOpen).toHaveBeenCalledWith("batch-4");
	const nextPage = host.querySelector<HTMLLIElement>('.ant-pagination-item[title="2"]');
	expect(nextPage).not.toBeNull();
	await act(async () => nextPage!.click());
	expect(host.textContent).toContain("batch-11");
	expect(
		Array.from(host.querySelectorAll("button")).filter((item) => item.textContent === "查看批次进度"),
	).toHaveLength(2);
});

it("supports collapsing, reopening and refreshing history", async () => {
	await render();
	expect(button("收起")?.getAttribute("aria-expanded")).toBe("true");
	await click("收起");
	expect(host.querySelector("table")).toBeNull();
	expect(button("展开")?.getAttribute("aria-expanded")).toBe("false");
	await click("展开");
	await click("刷新");
	expect(history).toHaveBeenCalledTimes(3);
	expect(host.querySelector("table")).not.toBeNull();
});

it("shows an empty history without inventing records", async () => {
	history.mockResolvedValue([]);
	await render();
	expect(host.textContent).toContain("当前规划暂无导入历史");
	expect(button("查看批次进度")).toBeUndefined();
});

it("reports a failed request and retries from the history panel", async () => {
	history.mockRejectedValueOnce(new Error("offline"));
	await render();
	expect(host.querySelector('[role="alert"]')).not.toBeNull();
	expect(host.textContent).not.toContain("当前规划暂无导入历史");
	await click("重新加载");
	expect(host.querySelector("table")).not.toBeNull();
	expect(host.querySelector('[role="alert"]')).toBeNull();
	expect(history).toHaveBeenCalledTimes(2);
});

it("discards an outdated plan response while the new plan is loading", async () => {
	let resolveOld!: (value: ImportDeliveryHistory[]) => void;
	let resolveNew!: (value: ImportDeliveryHistory[]) => void;
	history.mockReturnValueOnce(
		new Promise((resolve) => {
			resolveOld = resolve;
		}),
	);
	history.mockReturnValueOnce(
		new Promise((resolve) => {
			resolveNew = resolve;
		}),
	);
	await render();
	expect(host.textContent).toContain("正在读取导入历史");
	await render("plan-b");
	await act(async () => resolveOld(rows));
	expect(host.textContent).not.toContain("batch-1");
	expect(host.textContent).toContain("正在读取导入历史");
	await act(async () => resolveNew([{ ...rows[0], runId: "batch-b" }]));
	expect(host.textContent).toContain("batch-b");
	expect(host.textContent).not.toContain("batch-1");
});

it("clears a previous plan's history and does not request without a plan", async () => {
	await render();
	history.mockReturnValueOnce(new Promise(() => {}));
	await render("plan-b");
	expect(host.textContent).not.toContain("batch-1");
	await render("");
	expect(host.textContent).toBe("");
	expect(history).toHaveBeenCalledTimes(2);
});
