// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ModelSpecField } from "@/features/modeling/contracts/modelSpecV2Contract";
import {
	dimensionNonNullPatch,
	dimensionPrimaryKeyPatch,
	isBlankModelField,
	ModelFieldEditorTable,
	selectableDataTypes,
} from "./ModelFieldEditorTable";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

const field: ModelSpecField = {
	name: "subject_code",
	displayName: "科目编码",
	dataType: "STRING",
	nullable: true,
	role: "ATTRIBUTE",
	dimensionAttributeCode: "subjectCode",
};

const props = () => ({
	fields: [field],
	bindings: [],
	standards: [{ id: "standard-1", code: "SUBJECT_CODE", name: "科目编码", dataType: "STRING", version: 1 }],
	fieldRowIds: ["field-1"],
	dimensionMode: true,
	readOnly: false,
	onAddFields: vi.fn(),
	onRemoveBlankFields: vi.fn(),
	onUpdate: vi.fn(),
	onDelete: vi.fn(),
	onStandardChange: vi.fn(),
	canAssociate: true,
	canOpenCode: true,
	onOpenCode: vi.fn(),
	onOpenAssociation: vi.fn(),
});

async function render(nextProps = props()) {
	await act(async () => root.render(<ModelFieldEditorTable {...nextProps} />));
	return nextProps;
}

function click(label: string) {
	const button = Array.from(container.querySelectorAll("button")).find((item) => item.textContent?.includes(label));
	expect(button).toBeDefined();
	act(() => button?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
}

function changeCheckbox(index: number) {
	const checkbox = container.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')[index];
	expect(checkbox).toBeDefined();
	act(() => checkbox.click());
}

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

describe("ModelFieldEditorTable", () => {
	it("builds dimension key and non-null patches without changing other roles", () => {
		expect(dimensionPrimaryKeyPatch(true)).toEqual({ role: "KEY", nullable: false });
		expect(dimensionPrimaryKeyPatch(false)).toEqual({ role: "ATTRIBUTE" });
		expect(dimensionNonNullPatch(true)).toEqual({ nullable: false });
		expect(dimensionNonNullPatch(false)).toEqual({ nullable: true });
	});

	it("recognizes a field with no name or display name as blank", () => {
		expect(isBlankModelField({ name: " ", displayName: "", dataType: "STRING" } as ModelSpecField)).toBe(true);
	});

	it("renders only the approved default dimension columns and applies checkbox patches", async () => {
		const nextProps = await render();
		const headers = Array.from(container.querySelectorAll("th")).map((header) => header.textContent);
		expect(headers).toEqual(["序号", "字段名称", "数据类型", "字段显示名", "主键", "非空", "操作"]);
		expect(container.textContent).not.toContain("字段作用");
		expect(container.textContent).not.toContain("字段标准");
		expect(container.textContent).not.toContain("允许为空");
		expect(container.textContent).not.toContain("字段密级");

		changeCheckbox(0);
		changeCheckbox(1);
		expect(nextProps.onUpdate).toHaveBeenNthCalledWith(1, 0, { role: "KEY", nullable: false });
		expect(nextProps.onUpdate).toHaveBeenNthCalledWith(2, 0, { nullable: false });
	});

	it("reveals field governance and records explicit row and batch classifications", async () => {
		const nextProps = await render();
		expect(container.textContent).not.toContain("字段标准");
		click("字段显示设置");
        act(()=>container.querySelector<HTMLInputElement>('input[aria-label="显示字段标准"]')!.click());
        act(()=>container.querySelector<HTMLInputElement>('input[aria-label="显示字段密级"]')!.click());
		expect(container.textContent).toContain("字段标准");
		expect(container.textContent).toContain("字段密级");

		const rowLevel = container.querySelector<HTMLSelectElement>('select[aria-label="字段 1 密级"]');
		expect(rowLevel).toBeDefined();
		act(() => {
			if (rowLevel) {
				rowLevel.value = "INTERNAL";
				rowLevel.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(nextProps.onUpdate).toHaveBeenCalledWith(0, { securityLevel: "INTERNAL" });

		const batchLevel = container.querySelector<HTMLSelectElement>('select[aria-label="批量设置字段密级"]');
		expect(batchLevel).toBeDefined();
		act(() => {
			if (batchLevel) {
				batchLevel.value = "SECRET";
				batchLevel.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(nextProps.onUpdate).toHaveBeenCalledWith(0, { securityLevel: "SECRET" });
	});

	it("opens code and association, and explains when the host does not provide import", async () => {
		const nextProps = await render();
		click("代码模式");
		click("字段关联");
		expect(nextProps.onOpenCode).toHaveBeenCalledOnce();
		expect(nextProps.onOpenAssociation).toHaveBeenCalledOnce();
		const importButton = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("从表/视图导入"),
		);
		expect(importButton).toHaveProperty("disabled", true);
		expect(importButton?.getAttribute("title")).toBe("当前编辑器不可导入字段；请打开可编辑的模型草稿");
	});
	it("opens field import for an editable unsaved model and disables it for read-only models", async () => {
		const onOpenImport = vi.fn();
		await render({ ...props(), onOpenImport } as ReturnType<typeof props>);
		click("从表/视图导入");
		expect(onOpenImport).toHaveBeenCalledOnce();
		await render({ ...props(), onOpenImport, readOnly: true } as ReturnType<typeof props>);
		const button = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("从表/视图导入"),
		);
		expect(button).toHaveProperty("disabled", true);
	});

	it("applies dedicated English identifier typography hooks on field name and data type controls", async () => {
		const nextProps = await render({
			...props(),
			fields: [
				{ ...field, name: "patent_key", dataType: "varchar" },
				{ ...field, name: "ods_id", dataType: "bigint" },
			],
			fieldRowIds: ["field-1", "field-2"],
		});
		const nameInput = container.querySelector<HTMLInputElement>("tbody input.dmx-field-name-input");
		const typeSelects = container.querySelectorAll<HTMLSelectElement>("tbody select.dmx-field-type-select");
		const displayInput = container.querySelector<HTMLInputElement>("tbody input.dmx-field-display-input");
		expect(nameInput?.value).toBe("patent_key");
		expect(nameInput?.getAttribute("spellcheck")).toBe("false");
		expect(typeSelects[0]?.value).toBe("varchar");
		expect(Array.from(typeSelects[0]?.options || []).map((opt) => opt.textContent)).toContain("VARCHAR");
		expect(selectableDataTypes("bigint").filter((item) => item.toUpperCase() === "BIGINT")).toHaveLength(1);
		expect(displayInput?.value).toBe("科目编码");

		act(() => {
			typeSelects[0].value = "varchar";
			typeSelects[0].dispatchEvent(new Event("change", { bubbles: true }));
		});
		expect(nextProps.onUpdate).toHaveBeenLastCalledWith(0, { dataType: "VARCHAR" });
	});
});

it("distinguishes data type from modeling role and edits them independently (S10DC-119)", async () => {
	const nextProps = { ...props(), dimensionMode: false };
	await render(nextProps);
	const header = (name: string) => [...container.querySelectorAll("th")].find((item) => item.textContent === name);
	expect(header("数据类型")?.querySelector("[title]")?.getAttribute("title")).toContain("字符串");
	expect(header("字段作用")?.querySelector("[title]")?.getAttribute("title")).toContain("度量");
	const selects = container.querySelectorAll("tbody select");
	act(() => {
		selects[0].value = "BIGINT";
		selects[0].dispatchEvent(new Event("change", { bubbles: true }));
	});
	expect(nextProps.onUpdate).toHaveBeenLastCalledWith(0, { dataType: "BIGINT" });
	act(() => {
		selects[1].value = "MEASURE";
		selects[1].dispatchEvent(new Event("change", { bubbles: true }));
	});
	expect(nextProps.onUpdate).toHaveBeenLastCalledWith(0, { role: "MEASURE" });
	expect(nextProps.onUpdate).toHaveBeenCalledTimes(2);
});
