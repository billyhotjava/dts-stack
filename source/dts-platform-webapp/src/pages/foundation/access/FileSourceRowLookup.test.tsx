// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { type FileSourceRow, lookupFileSourceRow } from "@/api/fileSourceRows";
import type { ManagedFileUploadResult } from "@/api/ingestion";
import { FileSourceRowLookup } from "./FileSourceRowLookup";

vi.mock("@/api/fileSourceRows", () => ({ lookupFileSourceRow: vi.fn() }));

const file: ManagedFileUploadResult = {
	fileId: "source-file",
	fileHash: "a".repeat(64),
	fileType: "excel",
	originalName: "原文件.xlsx",
	classification: "INTERNAL",
	columns: [],
	sheetName: "预算",
	sheetIndex: 1,
};

const row: FileSourceRow = {
	fileId: "source-file",
	fileChecksum: "a".repeat(64),
	fileType: "excel",
	sheetName: "预算",
	sheetIndex: 1,
	rowNumber: 2,
	rowNumberKind: "WORKSHEET_ROW",
	headerCells: [
		{
			columnIndex: 0,
			address: "A1",
			type: "STRING",
			value: "原编号",
			formula: null,
			cachedType: null,
			numberFormat: "General",
		},
	],
	cells: [
		{
			columnIndex: 0,
			address: "A2",
			type: "STRING",
			value: " 0007 ",
			formula: null,
			cachedType: null,
			numberFormat: "General",
		},
	],
};

describe("original file row lookup", () => {
	let host: HTMLDivElement;
	let root: Root;
	beforeAll(() => {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener() {},
				removeListener() {},
				addEventListener() {},
				removeEventListener() {},
				dispatchEvent: () => false,
			}),
		});
	});
	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		vi.mocked(lookupFileSourceRow).mockReset();
		host = document.createElement("div");
		document.body.appendChild(host);
		root = createRoot(host);
	});
	afterEach(async () => {
		await act(async () => root.unmount());
		host.remove();
	});
	const clickLookup = async () => {
		const button = Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.includes("查看原始值"));
		expect(button).toBeDefined();
		await act(async () => button?.click());
	};

	it("uses the file checksum and selected sheet, retaining original spaces and leading zeros", async () => {
		vi.mocked(lookupFileSourceRow).mockResolvedValue(row);
		await act(async () => root.render(<FileSourceRowLookup file={file} />));
		await clickLookup();
		expect(lookupFileSourceRow).toHaveBeenCalledWith({
			fileId: file.fileId,
			fileChecksum: file.fileHash,
			rowNumber: 2,
			sheetName: "预算",
			sheetIndex: 1,
		});
		expect(host.querySelector("pre")?.textContent).toBe(" 0007 ");
		expect(host.textContent).toContain("原文件第2行");
	});

	it("does not query files without a stored checksum", async () => {
		await act(async () => root.render(<FileSourceRowLookup file={{ ...file, fileHash: undefined }} />));
		expect(host.querySelector("button")?.disabled).toBe(true);
		expect(host.textContent).toContain("请重新上传文件后查询");
		expect(lookupFileSourceRow).not.toHaveBeenCalled();
	});

	it("clears original values and shows a failed lookup explicitly", async () => {
		vi.mocked(lookupFileSourceRow).mockResolvedValueOnce(row).mockRejectedValueOnce(new Error("原文件摘要不一致"));
		await act(async () => root.render(<FileSourceRowLookup file={file} />));
		await clickLookup();
		await clickLookup();
		expect(host.textContent).toContain("原文件摘要不一致");
		expect(host.querySelector("pre")).toBeNull();
	});

	it("ignores late responses from the previously selected file or sheet", async () => {
		let resolve!: (value: FileSourceRow) => void;
		vi.mocked(lookupFileSourceRow)
			.mockReturnValueOnce(
				new Promise((done) => {
					resolve = done;
				}),
			)
			.mockResolvedValueOnce({ ...row, sheetName: "第二张表" });
		await act(async () => root.render(<FileSourceRowLookup file={file} />));
		await clickLookup();
		await act(async () =>
			root.render(<FileSourceRowLookup file={{ ...file, sheetName: "第二张表", sheetIndex: 2 }} />),
		);
		await act(async () => resolve(row));
		expect(host.querySelector("pre")).toBeNull();
		await clickLookup();
		expect(lookupFileSourceRow).toHaveBeenLastCalledWith(
			expect.objectContaining({ sheetName: "第二张表", sheetIndex: 2 }),
		);
		expect(host.textContent).toContain("第二张表");
	});

	it("uses CSV record numbering and omits worksheet selectors", async () => {
		vi.mocked(lookupFileSourceRow).mockResolvedValue({
			...row,
			fileType: "csv",
			rowNumberKind: "CSV_RECORD",
			sheetName: null,
			sheetIndex: null,
		});
		await act(async () => root.render(<FileSourceRowLookup file={{ ...file, fileType: "csv" }} />));
		expect(host.querySelector('input[aria-label="CSV记录序号"]')).not.toBeNull();
		await clickLookup();
		expect(lookupFileSourceRow).toHaveBeenCalledWith({
			fileId: file.fileId,
			fileChecksum: file.fileHash,
			rowNumber: 2,
		});
		expect(host.textContent).toContain("第2条记录");
	});

	it("discards an in-flight lookup when another upload starts", async () => {
		let resolve!: (value: FileSourceRow) => void;
		vi.mocked(lookupFileSourceRow).mockReturnValue(
			new Promise((done) => {
				resolve = done;
			}),
		);
		await act(async () => root.render(<FileSourceRowLookup file={file} />));
		await clickLookup();
		await act(async () => root.render(<FileSourceRowLookup file={file} disabled />));
		await act(async () => resolve(row));
		expect(host.querySelector("pre")).toBeNull();
		expect(host.querySelector("button")?.disabled).toBe(true);
	});

	it("renders uploaded markup as text and keeps formula source separate from its saved result", async () => {
		vi.mocked(lookupFileSourceRow).mockResolvedValue({
			...row,
			cells: [
				{ ...row.cells[0], value: "<img src=x onerror=alert(1)>" },
				{
					...row.cells[0],
					columnIndex: 1,
					address: "B2",
					type: "FORMULA",
					formula: "1+2",
					value: "3",
					cachedType: "NUMERIC",
				},
			],
		});
		await act(async () => root.render(<FileSourceRowLookup file={file} />));
		await clickLookup();
		expect(host.textContent).toContain("<img src=x onerror=alert(1)>");
		expect(host.querySelector("img")).toBeNull();
		expect(Array.from(host.querySelectorAll("pre")).map((element) => element.textContent)).toContain("=1+2");
		expect(Array.from(host.querySelectorAll("pre")).map((element) => element.textContent)).toContain("3");
	});
});
