// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { DatasetSchemaContractTab } from "./DatasetSchemaContractTab";

vi.mock("./DatasetDetailSupportTabs", () => ({
	DatasetFieldsTab: () => <div data-testid="fields" />,
	MetadataJsonBlock: () => null,
}));

describe("DatasetSchemaContractTab (S10DC-169)", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeAll(() => {
		(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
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
	});

	beforeEach(() => {
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
	});

	afterEach(() => {
		act(() => root.unmount());
		container.remove();
	});

	const render = (props: Partial<Parameters<typeof DatasetSchemaContractTab>[0]>) =>
		act(() => {
			root.render(<DatasetSchemaContractTab dataset={{ id: "a1" }} datasetId="a1" {...props} />);
		});

	it("explains a pending classification instead of staying in 读取中", () => {
		render({
			contractError: { kind: "PENDING_CLASSIFICATION", message: "资产尚未完成定级：请先确认密级" },
		});
		expect(container.textContent).toContain("字段契约待定级后开放");
		expect(container.textContent).toContain("资产尚未完成定级");
		expect(container.textContent).toContain("待定级后开放");
		expect(container.textContent).not.toContain("读取中");
	});

	it("flags a contract without collected columns as not generated", () => {
		render({ assetContract: { consumable: true }, schemaContract: { columnCount: 0, columns: [] } });
		expect(container.textContent).toContain("字段契约尚未生成");
		expect(container.textContent).toContain("立即采集");
	});

	it("shows the readable contract with its column count", () => {
		render({ assetContract: { consumable: true }, schemaContract: { columnCount: 17, schemaSource: "dts-catalog" } });
		expect(container.textContent).toContain("可引用");
		expect(container.textContent).toContain("17");
	});
	it("explains governance gaps and synchronization using business labels", () => {
		render({
			dataset: { id: "a1", syncStatus: "SYNCED" },
			assetContract: { consumable: false, missingGovernanceFields: ["domain", "warehouseLayer"] },
			schemaContract: { columnCount: 3 },
		});
		expect(container.textContent).toContain("缺少业务归属数据域");
		expect(container.textContent).toContain("缺少仓库分层");
		expect(container.textContent).toContain("已同步");
		expect(container.textContent).not.toContain("warehouseLayer");
		expect(container.textContent).not.toContain("SYNCED");
	});
});
