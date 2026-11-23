// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeAll, describe, expect, it, vi } from "vitest";
import { FileFieldMappingEditor } from "./FileFieldMappingEditor";

describe("FileFieldMappingEditor", () => {
	beforeAll(() => {
		Object.defineProperty(window, "matchMedia", {
			configurable: true,
			value: () => ({ matches: false, addListener() {}, removeListener() {} }),
		});
	});

	it("renders field controls and preview data in one horizontal column grid", () => {
		const preview = Array.from({ length: 12 }, (_, index) => [`order-${index + 1}`, `customer-${index + 1}`]);
		const html = renderToStaticMarkup(
			<FileFieldMappingEditor
				columns={[
					{ name: "order_id", label: "订单编号", type: "string" },
					{ name: "customer_name", label: "客户名称", type: "string" },
				]}
				targetColumns={[]}
				preview={preview}
				onChange={vi.fn()}
			/>,
		);

		expect(html).toContain("第 1 列");
		expect(html).toContain("第 2 列");
		expect(html).toContain("字段名称");
		expect(html).toContain("字段类型");
		expect(html).toContain("显示行数");
		expect(html).toContain("order-10");
		expect(html).toContain("customer-10");
		expect(html).not.toContain("order-11");
		expect(html).not.toContain("上传数据预览");
	});

	it("refreshes metadata when reselecting the same target without changing the source position or header", async () => {
		const host = document.createElement("div");
		document.body.appendChild(host);
		const root = createRoot(host);
		const onChange = vi.fn();
		const actEnvironment = globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean };
		const previousActEnvironment = actEnvironment.IS_REACT_ACT_ENVIRONMENT;
		actEnvironment.IS_REACT_ACT_ENVIRONMENT = true;
		try {
			await act(async () =>
				root.render(
					<FileFieldMappingEditor
						columns={[
							{ name: "amount", label: "原文件金额", type: "varchar", length: 20 },
							{ name: "PROJECT_NO", label: "原项目号", type: "text" },
						]}
						targetColumns={[
							{ name: "amount", type: "numeric", columnSize: 12, decimalDigits: 0, description: "合同金额" },
							{ name: "project_no", type: "text" },
						]}
						lockToTargetColumns
						onChange={onChange}
					/>,
				),
			);
			const selector = host
				.querySelector('[role="combobox"][aria-label="第 1 列字段名称"]')
				?.closest(".ant-select")
				?.querySelector(".ant-select-selector");
			expect(selector).not.toBeNull();
			await act(async () => selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
			const options = [...document.querySelectorAll<HTMLElement>(".ant-select-item-option")];
			expect(
				options
					.find((item) => item.textContent?.includes("project_no"))
					?.classList.contains("ant-select-item-option-disabled"),
			).toBe(true);
			expect(options.map((item) => item.textContent)).not.toContain("自定义字段");
			const target = options.find((item) => item.textContent?.includes("合同金额"));
			expect(target?.textContent).toContain("numeric(12,0)");
			await act(async () => target?.click());
			expect(onChange).toHaveBeenCalledWith([
				{
					name: "amount",
					label: "原文件金额",
					type: "numeric",
					description: "合同金额",
					length: undefined,
					precision: 12,
					scale: 0,
					_odsMatched: true,
				},
				{ name: "PROJECT_NO", label: "原项目号", type: "text" },
			]);
		} finally {
			await act(async () => root.unmount());
			host.remove();
			actEnvironment.IS_REACT_ACT_ENVIRONMENT = previousActEnvironment;
		}
	});
});
