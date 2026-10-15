// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SqlQueryDraftEditor } from "./SqlQueryDraftEditor";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

function typeInto(textarea: HTMLTextAreaElement, value: string) {
	const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
	setter?.call(textarea, value);
	textarea.dispatchEvent(new Event("input", { bubbles: true }));
}

describe("SqlQueryDraftEditor (S10DC-179)", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});

	async function renderEditor(onCommit: (query: string) => void, databaseSelected = true) {
		await act(async () =>
			root.render(<SqlQueryDraftEditor value="select 1" databaseSelected={databaseSelected} onCommit={onCommit} />),
		);
		const textarea = container.querySelector("textarea") as HTMLTextAreaElement;
		const button = Array.from(container.querySelectorAll("button")).find((item) => item.textContent === "运行查询");
		return { textarea, button: button as HTMLButtonElement };
	}

	it("does not commit (and therefore not query) on every keystroke", async () => {
		const onCommit = vi.fn();
		const { textarea } = await renderEditor(onCommit);

		for (const partial of ["s", "se", "sel", "select n", "select node_name from"]) {
			await act(async () => typeInto(textarea, partial));
		}

		expect(onCommit).not.toHaveBeenCalled();
		expect(container.textContent).toContain("SQL 已修改");
	});

	it("commits on the explicit run button and on Ctrl+Enter", async () => {
		const onCommit = vi.fn();
		const { textarea, button } = await renderEditor(onCommit);

		await act(async () => typeInto(textarea, "select 2"));
		await act(async () => button.click());
		expect(onCommit).toHaveBeenLastCalledWith("select 2");

		await act(async () => typeInto(textarea, "select 3"));
		await act(async () => {
			textarea.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", ctrlKey: true, bubbles: true }));
		});
		expect(onCommit).toHaveBeenLastCalledWith("select 3");
	});

	it("disables running before a database is selected and shows guidance", async () => {
		const { button } = await renderEditor(vi.fn(), false);
		expect(button.disabled).toBe(true);
		expect(container.textContent).toContain("请先选择数据库");
	});
});
