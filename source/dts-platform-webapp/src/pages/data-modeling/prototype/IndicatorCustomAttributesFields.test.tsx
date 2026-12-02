// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
	IndicatorCustomAttributesDetail,
	normalizeIndicatorCustomAttributes,
	validateIndicatorCustomAttributes,
} from "./IndicatorCustomAttributesFields";
import { MetricEditor } from "./MetricEditor";

let container: HTMLDivElement;
let root: Root;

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

const setInputValue = (element: HTMLInputElement | HTMLSelectElement, value: string) => {
	const proto = element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
	const setter = Object.getOwnPropertyDescriptor(proto, "value")?.set;
	setter?.call(element, value);
	element.dispatchEvent(new Event("input", { bubbles: true }));
	element.dispatchEvent(new Event("change", { bubbles: true }));
};

describe("MetricEditor custom attributes section", () => {
	it("loads existing custom attributes and supports adding, editing, and removing rows", async () => {
		const onChange = vi.fn();
		await act(async () =>
			root.render(
				<MetricEditor
					codeLocked={false}
					dataDomains={[]}
					onChange={onChange}
					processes={[]}
					values={{
						code: "REVENUE",
						name: "营业收入",
						metricType: "ATOMIC",
						customAttributes: [
							{
								key: "sla_tier",
								label: "SLA等级",
								dataType: "ENUM",
								value: "P0",
								required: true,
								description: "核心保障",
								enumOptions: ["P0", "P1"],
							},
						],
					}}
				/>,
			),
		);

		expect(container.textContent).toContain("自定义扩展属性");
		const keyInput = container.querySelector<HTMLInputElement>('input[aria-label="属性键"]');
		expect(keyInput?.value).toBe("sla_tier");
		const labelInput = container.querySelector<HTMLInputElement>('input[aria-label="属性名称"]');
		expect(labelInput?.value).toBe("SLA等级");
		const valueSelect = container.querySelector<HTMLSelectElement>('select[aria-label="属性值"]');
		expect(valueSelect?.value).toBe("P0");

		// Add a new attribute row
		const addButton = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("添加自定义属性"),
		);
		expect(addButton).toBeDefined();
		await act(async () => {
			addButton?.click();
		});
		expect(onChange).toHaveBeenCalledWith(
			expect.objectContaining({
				customAttributes: expect.arrayContaining([
					expect.objectContaining({ key: "sla_tier", dataType: "ENUM", value: "P0" }),
					expect.objectContaining({ key: "", dataType: "STRING", required: false }),
				]),
			}),
		);

		// Edit existing attribute value
		onChange.mockClear();
		await act(async () => {
			if (valueSelect) setInputValue(valueSelect, "P1");
		});
		expect(onChange).toHaveBeenCalledWith(
			expect.objectContaining({
				customAttributes: [expect.objectContaining({ key: "sla_tier", value: "P1" })],
			}),
		);

		// Remove row
		onChange.mockClear();
		const removeButton = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("删除属性"),
		);
		await act(async () => {
			removeButton?.click();
		});
		expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ customAttributes: [] }));
	});

	it("renders configured custom attributes cleanly in the detail table", async () => {
		await act(async () =>
			root.render(
				<IndicatorCustomAttributesDetail
					attributes={[
						{
							key: "sla_tier",
							label: "SLA等级",
							dataType: "ENUM",
							value: "P0",
							required: true,
							description: "高优先级指标",
						},
						{
							key: "is_kpi",
							label: "是否核心KPI",
							dataType: "BOOLEAN",
							value: "true",
							required: false,
							description: null,
						},
					]}
				/>,
			),
		);

		expect(container.textContent).toContain("自定义扩展属性明细（2）");
		expect(container.textContent).toContain("sla_tier");
		expect(container.textContent).toContain("SLA等级");
		expect(container.textContent).toContain("枚举");
		expect(container.textContent).toContain("P0");
		expect(container.textContent).toContain("是 (true)");
	});
});

describe("custom attribute validation and normalization", () => {
	it("normalizes whitespace, boolean case, and enum options", () => {
		const normalized = normalizeIndicatorCustomAttributes([
			{
				key: "  sla_tier ",
				label: " SLA等级 ",
				dataType: "ENUM",
				value: " P0 ",
				required: true,
				description: " 说明 ",
				enumOptions: [" P0 ", "P1", "P0", "  "],
			},
			{
				key: "is_kpi",
				label: "",
				dataType: "BOOLEAN",
				value: "TRUE",
				required: false,
				description: " ",
			},
		]);

		expect(normalized).toEqual([
			{
				key: "sla_tier",
				label: "SLA等级",
				dataType: "ENUM",
				value: "P0",
				required: true,
				description: "说明",
				enumOptions: ["P0", "P1"],
			},
			{
				key: "is_kpi",
				label: null,
				dataType: "BOOLEAN",
				value: "true",
				required: false,
				description: null,
			},
		]);
	});

	it("detects blank keys, duplicate keys, invalid typed values, and missing required values", () => {
		const issues = validateIndicatorCustomAttributes([
			{ key: "  ", dataType: "STRING", value: "x" },
			{ key: "dup_key", dataType: "NUMBER", value: "abc" },
			{ key: "DUP_KEY", dataType: "BOOLEAN", value: "maybe" },
			{ key: "eff_date", dataType: "DATE", value: "not-a-date" },
			{ key: "tier", dataType: "ENUM", value: "P9", enumOptions: ["P0", "P1"] },
			{ key: "req_attr", dataType: "STRING", value: "", required: true },
		]);

		expect(issues.join("；")).toContain("属性键不能为空");
		expect(issues.join("；")).toContain("属性键重复");
		expect(issues.join("；")).toContain("合法数值");
		expect(issues.join("；")).toContain("布尔值");
		expect(issues.join("；")).toContain("合法日期");
		expect(issues.join("；")).toContain("枚举可选范围");
		expect(issues.join("；")).toContain("必填项");
	});
});
