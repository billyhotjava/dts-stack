// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ReleaseCandidate, ReleaseCandidateEntryEvidence } from "@/api/modelSpecApi";
import { ModelReleaseScopeNotice } from "./ModelReleaseScopeSummary";

let container: HTMLDivElement;
let root: Root;
const candidate = {
	id: "release-1",
	version: 3,
	entries: [
		{ modelSpecId: "model-1", revision: 2 },
		{ modelSpecId: "model-2", revision: 4 },
	],
} as ReleaseCandidate;
const evidence = [
	{ modelSpecId: "model-1", modelName: "项目明细表" },
	{ modelSpecId: "model-2", modelName: "预算汇总表" },
] as ReleaseCandidateEntryEvidence[];

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

const render = async (
	options: {
		candidate?: ReleaseCandidate | null;
		selectedCount?: number;
		exactScope?: boolean;
		confirmed?: boolean;
		disabled?: boolean;
		onConfirm?: (value: boolean) => void;
	} = {},
) => {
	await act(async () =>
		root.render(
			<ModelReleaseScopeNotice
				candidate={options.candidate === undefined ? candidate : options.candidate}
				evidence={evidence}
				selectedCount={options.selectedCount ?? 1}
				exactScope={options.exactScope ?? false}
				confirmed={options.confirmed ?? false}
				disabled={options.disabled ?? false}
				onConfirm={options.onConfirm ?? vi.fn()}
			/>,
		),
	);
};

it("explains the whole-release scope and that confirming it does not execute an operation", async () => {
	await render();
	expect(container.textContent).toContain("所属发布单包含 2 个模型");
	expect(container.textContent).toContain("我已核对本发布单全部 2 个模型的操作范围");
	expect(container.textContent).toContain("勾选仅确认操作范围，不会立即执行");
	expect(container.textContent).toContain("项目明细表");
	expect(container.textContent).toContain("预算汇总表");
	const checkbox = container.querySelector<HTMLInputElement>('input[type="checkbox"]');
	expect(checkbox?.checked).toBe(false);
	const description = checkbox?.getAttribute("aria-describedby");
	expect(description).toBeTruthy();
	expect(description && document.getElementById(description)?.textContent).toContain("不会立即执行");
});

it("only notifies the dialog when a user confirms or clears the scope", async () => {
	const onConfirm = vi.fn();
	await render({ onConfirm });
	await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
	expect(onConfirm).toHaveBeenLastCalledWith(true);
	await render({ confirmed: true, onConfirm });
	await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
	expect(onConfirm).toHaveBeenLastCalledWith(false);
});

it("keeps the scope confirmation disabled during an operation", async () => {
	const onConfirm = vi.fn();
	await render({ disabled: true, onConfirm });
	expect(container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.disabled).toBe(true);
	await act(async () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.click());
	expect(onConfirm).not.toHaveBeenCalled();
});

it("does not add a confirmation when the selected roots already match the release", async () => {
	await render({ exactScope: true });
	expect(container.textContent).toContain("所属发布单包含 2 个模型");
	expect(container.querySelector('input[type="checkbox"]')).toBeNull();
});

it("does not show a wider-scope notice when all entries are selected", async () => {
	await render({ selectedCount: 2 });
	expect(container.textContent).toBe("");
});

it("does not show a scope confirmation without a release", async () => {
	await render({ candidate: null });
	expect(container.textContent).toBe("");
});
