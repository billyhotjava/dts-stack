// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { DatasetSchemaContractTab } from "./DatasetSchemaContractTab";

vi.mock("@/components/lineage", () => ({ LineageGraph: () => null }));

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
			root.render(<DatasetSchemaContractTab dataset={{ id: "a1" }} datasetId="a1" columns={[]} {...props} />);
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

	it("shows only approved fields and statistics, distinguishes zero, and computes ratios with the field denominator", () => {
		const columns = [
			{ id: "same-id", name: "email", dataType: "VARCHAR" },
			{ id: "local-id", name: "status", dataType: "VARCHAR" },
			{ id: "empty-id", name: "empty_col", dataType: "VARCHAR" },
			{ id: "no-profile-id", name: "no_profile", dataType: "VARCHAR" },
		];
		render({
			columns,
			schemaContract: { schemaSource: "openmetadata-cache", columns },
			dataset: {
				id: "a1",
				__columns: [
					{ id: "same-id", name: "email", profileJson: '{"nullCount":2,"valuesCount":8,"distinctCount":5,"uniqueCount":3,"timestamp":1765000000000,"min":"customer@example.com"}' },
					{ id: "om-id", name: "status", profileJson: '{"nullCount":0,"valuesCount":10}' },
					{ id: "empty-id", name: "empty_col", profileJson: '{"nullCount":0,"valuesCount":0,"nullProportion":0.8}' },
					{ id: "no-profile-id", name: "no_profile", profileJson: '{"min":"unapproved value"}' },
					{ id: "hidden-id", name: "hidden_column", profileJson: '{"nullCount":7}' },
				],
				__profileJson: '{"rowCount":100,"profileSample":10,"profileSampleType":"PERCENTAGE","max":"secret_max"}',
				__rawJson: '{"name":"contacts","sampleData":{"rows":[["secret_sample"]]},"columns":[{"name":"hidden_column"}]}',
			},
		});
		const rows = Array.from(container.querySelectorAll("tr.ant-table-row"));
		const profileCell = (name: string) => rows.find((row) => row.querySelector("td")?.textContent === name)?.lastElementChild?.textContent;
		expect(profileCell("email")).toContain("空值数 2（20%）");
		expect(profileCell("email")).toContain("不同值数 5");
		expect(profileCell("email")).toContain("唯一值数 3");
		expect(profileCell("email")).toContain("探查时间");
		expect(profileCell("status")).toBe("空值数 0（0%）");
		expect(profileCell("empty_col")).toBe("空值数 0");
		expect(profileCell("no_profile")).toBe("尚未探查");
		expect(container.textContent).toContain("抽样 10%");
		expect(container.textContent).toContain("contacts");
		expect(container.textContent).not.toMatch(/hidden_column|secret_|customer@example.com|unapproved value/);
	});

	it("does not render probe values or raw diagnostics when field access fails", () => {
		const columns = [{ id: "field-id", name: "field" }];
		render({
			columns,
			schemaContract: { schemaSource: "openmetadata-cache", columns },
			contractError: { kind: "PENDING_CLASSIFICATION", message: "资产尚未完成定级" },
			dataset: {
				id: "a1",
				__columns: [{ id: "field-id", name: "field", profileJson: '{"nullCount":7}' }],
				__profileJson: '{"rowCount":123456}',
				__rawJson: '{"name":"private_table"}',
			},
		});
		expect(container.textContent).not.toMatch(/字段探查|空值数|123456|private_table/);
	});
});
