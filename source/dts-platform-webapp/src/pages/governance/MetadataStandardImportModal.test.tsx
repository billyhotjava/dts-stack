// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const apiMocks = vi.hoisted(() => ({
	downloadDataStandardPackageTemplate: vi.fn(),
	importMetadataStandards: vi.fn(),
	toastSuccess: vi.fn(),
	toastError: vi.fn(),
	toastInfo: vi.fn(),
}));

vi.mock("@/api/platformApi", () => ({
	downloadDataStandardPackageTemplate: apiMocks.downloadDataStandardPackageTemplate,
	importMetadataStandards: apiMocks.importMetadataStandards,
}));

vi.mock("sonner", () => ({
	toast: {
		success: apiMocks.toastSuccess,
		error: apiMocks.toastError,
		info: apiMocks.toastInfo,
	},
}));

import { MetadataStandardImportModal } from "./MetadataStandardImportModal";

describe("MetadataStandardImportModal", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		vi.clearAllMocks();
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: vi.fn().mockImplementation((query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: vi.fn(),
				removeListener: vi.fn(),
				addEventListener: vi.fn(),
				removeEventListener: vi.fn(),
				dispatchEvent: vi.fn(),
			})),
		});
		if (!URL.createObjectURL) {
			Object.defineProperty(URL, "createObjectURL", { writable: true, value: vi.fn(() => "blob:template") });
		}
		if (!URL.revokeObjectURL) {
			Object.defineProperty(URL, "revokeObjectURL", { writable: true, value: vi.fn() });
		}
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	it("downloads template, imports an Excel/CSV file, displays summary, and refreshes list", async () => {
		apiMocks.downloadDataStandardPackageTemplate.mockResolvedValue(new Blob(["zip-bytes"]));
		apiMocks.importMetadataStandards.mockResolvedValue({
			totalRows: 3,
			created: 2,
			updated: 0,
			skipped: 1,
			errors: ["第 4 行：字段英文名不能为空"],
		});
		const onImported = vi.fn();
		const onClose = vi.fn();

		await act(async () => {
			root.render(
				<MetadataStandardImportModal open canManage onClose={onClose} onImported={onImported} />,
			);
		});

		const downloadBtn = document.body.querySelector(
			'[data-testid="metadata-standard-import-download-template"]',
		) as HTMLButtonElement | null;
		expect(downloadBtn).not.toBeNull();

		await act(async () => {
			downloadBtn?.click();
		});
		expect(apiMocks.downloadDataStandardPackageTemplate).toHaveBeenCalledTimes(1);

		const fileInput = document.body.querySelector('input[type="file"]') as HTMLInputElement | null;
		expect(fileInput).not.toBeNull();
		expect(fileInput?.getAttribute("accept")).toBe(".xlsx,.xls,.csv");

		const sampleFile = new File(["field_name_cn,field_name_en\n手机号码,mobile_no\n"], "elements.csv", {
			type: "text/csv",
		});
		Object.defineProperty(fileInput, "files", { value: [sampleFile], configurable: true });
		await act(async () => {
			fileInput?.dispatchEvent(new Event("change", { bubbles: true }));
		});

		const submitBtn = document.body.querySelector(
			'[data-testid="metadata-standard-import-submit"]',
		) as HTMLButtonElement | null;
		expect(submitBtn).not.toBeNull();
		expect(submitBtn?.disabled).toBe(false);

		await act(async () => {
			submitBtn?.click();
		});

		expect(apiMocks.importMetadataStandards).toHaveBeenCalledTimes(1);
		const passedFormData = apiMocks.importMetadataStandards.mock.calls[0][0] as FormData;
		expect(passedFormData).toBeInstanceOf(FormData);
		expect((passedFormData.get("file") as File)?.name).toBe("elements.csv");
		expect(onImported).toHaveBeenCalledTimes(1);

		const summary = document.body.querySelector('[data-testid="metadata-standard-import-summary"]');
		expect(summary?.textContent).toContain("总行数");
		expect(summary?.textContent).toContain("第 4 行：字段英文名不能为空");
	});
});
