// @vitest-environment jsdom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { CreateScreenIntakeModal } from "./CreateScreenIntakeModal";

vi.mock("./DatabaseIdPicker", () => ({
	DatabaseIdPicker: ({ onChange }: { onChange: (id: number) => void }) =>
		createElement("button", { type: "button", "data-testid": "pick-db", onClick: () => onChange(7) }, "选库"),
}));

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

let root: Root | null = null;
afterEach(() => {
	act(() => root?.unmount());
	root = null;
	document.body.innerHTML = "";
});

const component = (id: string, databaseId: number | string) => ({
	id,
	type: "table",
	dataSource: { type: "sql", sqlConfig: { databaseId, query: "q" } },
});

async function chooseFile(content: unknown) {
	const input = document.querySelector('input[type="file"]') as HTMLInputElement;
	const file = new File([JSON.stringify(content)], "r3.json", { type: "application/json" });
	Object.defineProperty(input, "files", { configurable: true, value: [file] });
	await act(async () => {
		input.dispatchEvent(new Event("change", { bubbles: true }));
		await new Promise((resolve) => setTimeout(resolve, 20));
	});
}

const okButton = () =>
	[...document.querySelectorAll("button")].find(
		(button) => button.textContent?.replace(/\s/g, "") === "确认导入",
	) as HTMLButtonElement;

it.each(["create", "import"] as const)("only cancels the %s form through its explicit close controls", (mode) => {
	const onCancel = vi.fn();
	root = createRoot(document.body.appendChild(document.createElement("div")));
	act(() => root?.render(createElement(CreateScreenIntakeModal, { open: true, mode, onCancel, onSubmit: vi.fn() })));

	const wrapper = document.querySelector<HTMLElement>(".ant-modal-wrap")!;
	act(() => wrapper.click());
	act(() => {
		wrapper.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", keyCode: 27, bubbles: true }));
	});
	expect(onCancel).not.toHaveBeenCalled();

	const cancel = [...wrapper.querySelectorAll("button")].find((button) => button.textContent?.replace(/\s/g, "") === "取消")!;
	act(() => cancel.click());
	expect(onCancel).toHaveBeenCalledTimes(1);
	act(() => wrapper.querySelector<HTMLButtonElement>(".ant-modal-close")!.click());
	expect(onCancel).toHaveBeenCalledTimes(2);
});

describe("CreateScreenIntakeModal query database (F1-T06)", () => {
	it("asks for one database when the file has placeholders and passes it on", async () => {
		const onSubmit = vi.fn();
		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() =>
			root?.render(
				createElement(CreateScreenIntakeModal, {
					open: true,
					mode: "import",
					defaultName: "设备跟踪",
					okText: "确认导入",
					onCancel: vi.fn(),
					onSubmit,
				}),
			),
		);
		await chooseFile({ components: [component("a", "{{DATABASE_ID}}"), component("b", "{{DATABASE_ID}}")] });
		expect(document.body.textContent).toContain("文件里有 2 处数据源需要绑定数据库，将全部使用此数据库。");

		expect(okButton().disabled).toBe(true);

		// Pick 内部 in the classification select (the last select of the dialog).
		const selectors = document.querySelectorAll(".ant-select-selector");
		await act(async () => {
			selectors[selectors.length - 1].dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
			await new Promise((resolve) => setTimeout(resolve, 20));
		});
		const internal = [...document.querySelectorAll(".ant-select-item-option")].find((option) =>
			option.textContent?.startsWith("内部"),
		) as HTMLElement;
		await act(async () => {
			internal.click();
			await new Promise((resolve) => setTimeout(resolve, 20));
		});
		expect(okButton().disabled).toBe(true);

		act(() => (document.querySelector('[data-testid="pick-db"]') as HTMLElement).click());
		expect(okButton().disabled).toBe(false);
		await act(async () => {
			okButton().click();
		});
		expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ classification: "INTERNAL", databaseId: 7 }));
	});

	it("looks exactly as before for a file without placeholders", async () => {
		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() =>
			root?.render(
				createElement(CreateScreenIntakeModal, {
					open: true,
					mode: "import",
					onCancel: vi.fn(),
					onSubmit: vi.fn(),
				}),
			),
		);
		await chooseFile({ components: [component("a", 7)] });
		expect(document.querySelector('[data-testid="import-database"]')).toBeNull();
	});

	it("allows zero-database import when placeholders only exist in standby static sqlConfig", async () => {
		const onSubmit = vi.fn();
		root = createRoot(document.body.appendChild(document.createElement("div")));
		act(() =>
			root?.render(
				createElement(CreateScreenIntakeModal, {
					open: true,
					mode: "import",
					defaultName: "运维成果大屏",
					okText: "确认导入",
					onCancel: vi.fn(),
					onSubmit,
				}),
			),
		);
		await chooseFile({
			components: [
				{
					id: "ov-kpi-1",
					type: "number-card",
					dataSource: {
						type: "static",
						sourceType: "static",
						sqlConfig: { databaseId: "{{DATABASE_ID}}", query: "SELECT 34 AS value" },
					},
				},
			],
		});
		expect(document.body.textContent).toContain("默认使用内置静态 JSON 样例，可不选数据库直接导入");

		// Pick 内部 in the classification select so only classification is required.
		const selectors = document.querySelectorAll(".ant-select-selector");
		await act(async () => {
			selectors[selectors.length - 1].dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
			await new Promise((resolve) => setTimeout(resolve, 20));
		});
		const internal = [...document.querySelectorAll(".ant-select-item-option")].find((option) =>
			option.textContent?.startsWith("内部"),
		) as HTMLElement;
		await act(async () => {
			internal.click();
			await new Promise((resolve) => setTimeout(resolve, 20));
		});

		expect(okButton().disabled).toBe(false);
		await act(async () => {
			okButton().click();
		});
		expect(onSubmit).toHaveBeenCalledWith(expect.objectContaining({ classification: "INTERNAL", name: "运维成果大屏" }));
		expect(onSubmit.mock.calls[0][0].databaseId).toBeUndefined();
	});
});
