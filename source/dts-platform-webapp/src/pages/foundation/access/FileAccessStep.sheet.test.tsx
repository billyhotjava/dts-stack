// @vitest-environment jsdom
import { Form } from "antd";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ManagedFileUploadResult } from "@/api/ingestion";
import { describeParsedFile, FileAccessStep } from "./FileAccessStep";

// S10DC-167: multi-sheet workbooks expose a worksheet selector in the offline file wizard.
const workbook: ManagedFileUploadResult = {
	fileId: "file-2",
	fileType: "excel",
	originalName: "项目1014.xlsx",
	columns: [
		{ name: "node_name", label: "节点名称", type: "string" },
		{ name: "ratio", label: "完成比例", type: "double" },
	],
	rowCount: 2,
	sheetIndex: 2,
	sheetName: "项目节点计划-导入",
	sheets: [
		{ index: 0, name: "项目基本信息", rowCount: 0 },
		{ index: 1, name: "项目节点计划", rowCount: 1 },
		{ index: 2, name: "项目节点计划-导入", rowCount: 2 },
	],
	classification: "INTERNAL",
	preview: [
		["设计", "0.5"],
		["施工", ""],
	],
};

type StepProps = Partial<Parameters<typeof FileAccessStep>[0]>;

function Harness(props: StepProps) {
	const [form] = Form.useForm();
	return (
		<Form form={form}>
			<FileAccessStep
				form={form}
				fileUploadResult={workbook}
				onFileUploadResultChange={vi.fn()}
				uploading={false}
				userClassificationRank={2}
				onUpload={vi.fn()}
				{...props}
			/>
		</Form>
	);
}

describe("FileAccessStep worksheet selection", () => {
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

	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	it("summarises the parsed worksheet with real data rows", () => {
		expect(describeParsedFile(workbook)).toBe("已解析 2 个字段、2 行数据、工作表“项目节点计划-导入”，密级封存已生成。");
		expect(
			describeParsedFile({ ...workbook, sheetName: undefined, sheets: undefined, rowCount: 3, fileType: "csv" }),
		).toBe("已解析 2 个字段、3 行数据，密级封存已生成。");
	});

	it("renders the selector with the chosen worksheet and its row count", () => {
		const html = renderToStaticMarkup(<Harness onSheetChange={vi.fn()} />);
		expect(html).toContain("工作表");
		expect(html).toContain("项目节点计划-导入（2 行）");
	});

	it("shows a row count in the target step only when the count is known", () => {
		const render = (rowCount?: number) =>
			renderToStaticMarkup(<Harness phase="resource" fileUploadResult={{ ...workbook, rowCount }} />);

		expect(render()).toContain("工作表 项目节点计划-导入 · 2 列");
		expect(render(0)).toContain("工作表 项目节点计划-导入 · 0 行 · 2 列");
		expect(render(2)).toContain("工作表 项目节点计划-导入 · 2 行 · 2 列");
	});

	it("does not render a selector for single-sheet workbooks or CSV files", () => {
		const single = renderToStaticMarkup(
			<Harness
				fileUploadResult={{ ...workbook, sheets: [{ index: 0, name: "数据", rowCount: 2 }] }}
				onSheetChange={vi.fn()}
			/>,
		);
		const csv = renderToStaticMarkup(
			<Harness
				fileUploadResult={{ ...workbook, fileType: "csv", sheets: undefined, sheetName: undefined }}
				onSheetChange={vi.fn()}
			/>,
		);
		expect(single).not.toContain("选择工作表");
		expect(csv).not.toContain("选择工作表");
	});

	it("asks for a re-upload when the browser no longer holds the workbook", () => {
		const html = renderToStaticMarkup(<Harness onSheetChange={vi.fn()} canSwitchSheet={false} />);
		expect(html).toContain("如需切换工作表，请重新选择并上传文件。");
	});

	it("re-parses the workbook on the worksheet the user picks", async () => {
		const onSheetChange = vi.fn().mockResolvedValue(undefined);
		await act(async () => root.render(<Harness onSheetChange={onSheetChange} />));

		const selector = container
			.querySelector('input[aria-label="选择工作表"]')
			?.closest(".ant-select")
			?.querySelector(".ant-select-selector");
		expect(selector).not.toBeNull();
		await act(async () => {
			selector?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
		});
		const option = Array.from(document.querySelectorAll<HTMLElement>(".ant-select-item-option")).find(
			(item) => item.textContent === "项目节点计划（1 行）",
		);
		expect(option).toBeDefined();
		await act(async () => option?.click());

		expect(onSheetChange).toHaveBeenCalledWith(1);
	});
});
