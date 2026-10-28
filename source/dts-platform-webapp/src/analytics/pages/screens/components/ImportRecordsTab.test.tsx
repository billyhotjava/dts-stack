// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { HttpError, type ScreenImportRecord } from "../../../api/analyticsApi";
import { classificationCell, countsCell, ImportRecordsTab, revertErrorOf } from "./ImportRecordsTab";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		configurable: true,
		value: () => ({
			matches: false,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});

const record = (id: number, patch: Partial<ScreenImportRecord> = {}): ScreenImportRecord => ({
	id,
	screenId: 3,
	fileName: `r${id}.json`,
	revision: `r${id}`,
	packageSha256: "x".repeat(64),
	baseSource: "stored",
	importedAt: "2026-10-28T08:00:00Z",
	importedBy: { id: 5, name: "张三" },
	summary: {
		takeIncoming: 2,
		keepLocal: 1,
		conflicts: 0,
		classification: { status: "OK", effectiveBefore: "INTERNAL", effectiveAfter: "INTERNAL" },
	},
	packageAvailable: true,
	revertible: false,
	...patch,
});

let root: Root | null = null;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

async function render(items: ScreenImportRecord[], patch: Record<string, unknown> = {}) {
	const api = {
		listScreenImports: vi.fn().mockResolvedValue({ items, total: items.length }),
		revertScreenImport: vi.fn(),
	};
	const confirm = vi.fn();
	const props = {
		screenId: "3",
		hasUnsavedChanges: false,
		onSave: vi.fn(),
		onLoadScreen: vi.fn(),
		api,
		confirm,
		...patch,
	};
	const container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	await act(async () => {
		root?.render(createElement(ImportRecordsTab, props as never));
	});
	return { api, confirm, props };
}

const text = () => document.body.textContent ?? "";

describe("ImportRecordsTab", () => {
	it("lists the imports with the current base and offers revert only where the backend allows it", async () => {
		await render([
			record(3, { revertible: true }),
			record(2, { revertedAt: "2026-10-28T09:00:00Z" }),
			record(1, { baseSource: "create", summary: { added: 38 }, packageAvailable: false }),
		]);
		expect(text()).toContain("当前底稿");
		expect(text()).toContain("已撤回");
		expect(text()).toContain("原始文件已清理");
		expect(text()).toContain("新建 38 个组件");
		expect(document.querySelectorAll("[data-revert-id]")).toHaveLength(1);
		expect(document.querySelector("[data-revert-id='3']")).not.toBeNull();
	});

	it("shows the empty state", async () => {
		await render([]);
		expect(text()).toContain("这张大屏没有导入记录");
	});

	it("reverts after confirmation, reloads the editor and the list", async () => {
		const { api, confirm, props } = await render([record(3, { revertible: true })]);
		api.revertScreenImport.mockResolvedValue({
			import: {
				...record(3),
				revertClassification: { status: "OK", effectiveBefore: "SECRET", effectiveAfter: "INTERNAL" },
			},
			screen: { id: 3 },
		});
		act(() => (document.querySelector("[data-revert-id='3']") as HTMLElement).click());
		expect(confirm.mock.calls[0][0].content).toContain("撤回后草稿回到导入 r3 之前的内容");
		await act(async () => {
			await confirm.mock.calls[0][0].onOk();
		});
		expect(api.revertScreenImport).toHaveBeenCalledWith("3", 3);
		expect(props.onLoadScreen).toHaveBeenCalledWith({ id: 3 });
		expect(api.listScreenImports).toHaveBeenCalledTimes(2);
	});

	it("asks to save first when the draft has unsaved changes", async () => {
		const { api, confirm, props } = await render([record(3, { revertible: true })], { hasUnsavedChanges: true });
		act(() => (document.querySelector("[data-revert-id='3']") as HTMLElement).click());
		expect(confirm.mock.calls[0][0].title).toBe("请先保存当前改动");
		await act(async () => {
			await confirm.mock.calls[0][0].onOk();
		});
		expect(props.onSave).toHaveBeenCalled();
		// Still dirty after the save (it failed): nothing is reverted.
		expect(confirm).toHaveBeenCalledTimes(1);
		expect(api.revertScreenImport).not.toHaveBeenCalled();
	});
});

describe("import record cells and refusals", () => {
	it("describes classification changes and counts", () => {
		expect(classificationCell(record(1))).toBe("内部");
		expect(
			classificationCell(
				record(1, {
					summary: { classification: { status: "OK", effectiveBefore: "INTERNAL", effectiveAfter: "SECRET" } },
				}),
			),
		).toBe("内部 → 秘密");
		expect(classificationCell(record(1, { summary: { classification: { status: "BLOCKED_UNRESOLVED" } } }))).toBe(
			"受阻",
		);
		expect(countsCell(record(1))).toBe("自动 2 / 保留 1 / 确认 0");
	});

	it("explains every refused revert", () => {
		const refused = (code: string, body: object = {}) =>
			revertErrorOf(new HttpError(409, "", JSON.stringify(body), undefined, code));
		expect(refused("SCREEN_CHANGED")).toEqual({
			message: "导入后草稿又改过，不能直接撤回，请用版本历史回滚",
			refresh: true,
		});
		expect(refused("NOT_LATEST").refresh).toBe(true);
		expect(refused("NOT_REVERTIBLE", { reason: "CREATE_RECORD" }).message).toBe("这是新建时的导入记录，不能撤回");
		expect(refused("NOT_REVERTIBLE", { reason: "BEFORE_CLEARED" }).message).toContain("只保留最近 20 次");
		expect(refused("SCREEN_EDIT_LOCKED", { lock: { ownerName: "李四" } }).message).toBe(
			"当前由 李四 持有编辑锁，请稍后重试",
		);
	});
});
