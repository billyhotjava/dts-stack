// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
	createQualityRule: vi.fn(),
	listCleansingFunctions: vi.fn(),
	listQualityRules: vi.fn(),
	listQualityTemplates: vi.fn(),
	previewTemplateSQL: vi.fn(),
	updateQualityRule: vi.fn(),
}));
vi.mock("@/api/platformApi", () => api);
vi.mock("./useDefaultLakeDatasets", () => ({
	useDefaultLakeDatasets: () => ({
		datasets: [
			{
				id: "dataset-1",
				name: "目标表",
				schemaName: "dwd",
				tableName: "ods_orders",
				hiveDatabase: "dwd",
				hiveTable: "ods_orders",
			},
		],
		loading: false,
		message: "",
		lakeName: "默认数据湖",
	}),
}));
vi.mock("./useQualityAccess", () => ({ useQualityMaintainerAccess: () => true }));

import { RuleEditorPage } from "./RuleEditorPage";

let root: Root;
let container: HTMLDivElement;
const rule = {
	id: "rule-1",
	name: "订单规则",
	type: "COMPLETENESS",
	severity: "MEDIUM",
	datasetId: "dataset-1",
	enabled: true,
	latestVersion: {
		id: "version-8",
		ruleId: "rule-1",
		version: 8,
		status: "PUBLISHED",
		definition: '{"sql":"select 1"}',
	},
};
const Location = () => <output data-testid="location">{useLocation().pathname + useLocation().search}</output>;
const render = async (entry: string) => {
	await act(async () =>
		root.render(
			<MemoryRouter initialEntries={[entry]}>
				<Routes>
					<Route
						path="/governance/rules/catalog/new"
						element={
							<>
								<RuleEditorPage />
								<Location />
							</>
						}
					/>
					<Route
						path="/governance/rules/catalog/:ruleId/edit"
						element={
							<>
								<RuleEditorPage />
								<Location />
							</>
						}
					/>
					<Route path="*" element={<Location />} />
				</Routes>
			</MemoryRouter>,
		),
	);
};
const flush = async () => act(async () => Promise.resolve());

beforeEach(() => {
	vi.clearAllMocks();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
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
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	api.listQualityRules.mockResolvedValue([rule]);
	api.listQualityTemplates.mockResolvedValue([]);
	api.listCleansingFunctions.mockResolvedValue([
		{
			id: "fn-1",
			code: "FILL_DEFAULT",
			name: "空值填充默认值",
			requiredParams: ["default_value"],
			parameterless: false,
		},
	]);
	api.createQualityRule.mockResolvedValue({ id: "rule-created" });
	api.updateQualityRule.mockResolvedValue({ ...rule, latestVersion: { ...rule.latestVersion, version: 9 } });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.restoreAllMocks();
});

describe("model-bound RuleEditor", () => {
	it("uses the fixed model dataset and loaded version, then returns only to a safe internal route", async () => {
		const returnTo =
			"/data-modeling/dimensions/workbench?modelSpecId=model-1&candidateId=candidate-1&environment=prod&step=verification";
		await render(`/governance/rules/catalog/rule-1/edit?datasetId=dataset-1&returnTo=${encodeURIComponent(returnTo)}`);
		await flush();
		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();
		expect(api.updateQualityRule).toHaveBeenCalledWith(
			"rule-1",
			expect.objectContaining({ datasetId: "dataset-1", expectedVersion: 8 }),
		);
		expect(container.querySelector('[data-testid="location"]')?.textContent).toBe(returnTo);
	});

	it("rejects an external returnTo and keeps navigation inside the quality workspace", async () => {
		await render("/governance/rules/catalog/rule-1/edit?datasetId=dataset-1&returnTo=https%3A%2F%2Fevil.example");
		await flush();
		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();
		expect(container.querySelector('[data-testid="location"]')?.textContent).toBe("/governance/rules/catalog/rule-1");
	});

	it("preserves templateCode, params, column, fieldRefs and passes datasetId on template create", async () => {
		api.listQualityTemplates.mockResolvedValue([
			{
				id: "tpl-not-null",
				code: "NOT_NULL",
				name: "非空检查",
				category: "COMPLETENESS",
				severityDefault: "HIGH",
				paramSchema: [
					{ name: "table", type: "table_select", required: true },
					{ name: "column", type: "column_select", required: true },
				],
			},
		]);
		api.previewTemplateSQL.mockResolvedValue({
			sql: "SELECT id FROM dwd.ods_orders WHERE vendor_name IS NULL",
		});

		await render("/governance/rules/catalog/new?datasetId=dataset-1&templateId=tpl-not-null");
		await flush();
		await flush();

		const templateTextarea = Array.from(container.querySelectorAll("textarea")).find((el) =>
			el.value.trim().startsWith("{"),
		) as HTMLTextAreaElement;
		expect(templateTextarea).toBeTruthy();

		await act(async () => {
			const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
			setter?.call(templateTextarea, '{"column":"vendor_name"}');
			templateTextarea.dispatchEvent(new Event("input", { bubbles: true }));
			templateTextarea.dispatchEvent(new Event("change", { bubbles: true }));
		});
		await flush();

		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();

		expect(api.previewTemplateSQL).toHaveBeenCalledWith(
			"tpl-not-null",
			{ column: "vendor_name", table: "dwd.ods_orders" },
			{ datasetId: "dataset-1" },
		);
		expect(api.createQualityRule).toHaveBeenCalledWith(
			expect.objectContaining({
				template: true,
				definition: expect.objectContaining({
					sql: "SELECT id FROM dwd.ods_orders WHERE vendor_name IS NULL",
					templateCode: "NOT_NULL",
					column: "vendor_name",
					fieldRefs: ["vendor_name"],
					params: { column: "vendor_name", table: "dwd.ods_orders" },
				}),
				bindings: [{ datasetId: "dataset-1", scopeType: "DATASET", fieldRefs: ["vendor_name"] }],
			}),
		);
	});

	it("hydrates and preserves template metadata, cleansingFunctions, cleansingParams and fieldRefs on edit", async () => {
		const richRule = {
			id: "rule-rich",
			name: "标准及清洗规则",
			type: "STANDARD_DERIVED",
			severity: "HIGH",
			datasetId: "dataset-1",
			template: true,
			enabled: true,
			bindings: [{ datasetId: "dataset-1", fieldRefs: ["vendor_name"] }],
			latestVersion: {
				id: "ver-2",
				ruleId: "rule-rich",
				version: 2,
				status: "PUBLISHED",
				definition: JSON.stringify({
					sql: "SELECT id FROM dwd.ods_orders WHERE vendor_name IS NULL",
					templateCode: "NOT_NULL",
					params: { table: "dwd.ods_orders", column: "vendor_name" },
					column: "vendor_name",
					fieldRefs: ["vendor_name"],
					cleansingFunctions: ["FILL_DEFAULT"],
					cleansingParams: { default_value: "UNKNOWN" },
					nullable: false,
				}),
			},
		};
		api.listQualityRules.mockResolvedValue([richRule]);
		api.updateQualityRule.mockResolvedValue({ ...richRule, latestVersion: { ...richRule.latestVersion, version: 3 } });

		await render("/governance/rules/catalog/rule-rich/edit");
		await flush();
		await flush();

		expect(container.textContent).toContain("标准校验");
		expect(container.textContent).toContain("关联数据清洗模型（可选）");

		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();

		expect(api.updateQualityRule).toHaveBeenCalledWith(
			"rule-rich",
			expect.objectContaining({
				type: "STANDARD_DERIVED",
				template: true,
				definition: expect.objectContaining({
					templateCode: "NOT_NULL",
					column: "vendor_name",
					fieldRefs: ["vendor_name"],
					cleansingFunctions: ["FILL_DEFAULT"],
					cleansingParams: { default_value: "UNKNOWN" },
					nullable: false,
				}),
				bindings: [{ datasetId: "dataset-1", scopeType: "DATASET", fieldRefs: ["vendor_name"] }],
			}),
		);
	});

	it("clears stale definition.column and targetColumns when updating fieldRefs to multiple columns on edit", async () => {
		const multiColRule = {
			id: "rule-multi",
			name: "单列改多列规则",
			type: "COMPLETENESS",
			severity: "MEDIUM",
			datasetId: "dataset-1",
			enabled: true,
			bindings: [{ datasetId: "dataset-1", fieldRefs: ["old_col"] }],
			latestVersion: {
				id: "ver-1",
				ruleId: "rule-multi",
				version: 1,
				status: "PUBLISHED",
				definition: JSON.stringify({
					sql: "SELECT id FROM dwd.ods_orders WHERE old_col IS NULL",
					column: "old_col",
					targetColumns: ["old_col"],
					fieldRefs: ["old_col"],
				}),
			},
		};
		api.listQualityRules.mockResolvedValue([multiColRule]);
		api.updateQualityRule.mockResolvedValue({ ...multiColRule, latestVersion: { ...multiColRule.latestVersion, version: 2 } });

		await render("/governance/rules/catalog/rule-multi/edit");
		await flush();
		await flush();

		const fieldRefsInput = container.querySelector("#fieldRefs") as HTMLInputElement;
		expect(fieldRefsInput).toBeTruthy();

		const removeButtons = Array.from(
			fieldRefsInput.closest(".ant-select")?.querySelectorAll(".ant-select-selection-item-remove") || [],
		) as HTMLElement[];
		for (const btn of removeButtons) {
			await act(async () => {
				btn.click();
			});
		}

		await act(async () => {
			const input = container.querySelector("#fieldRefs") as HTMLInputElement;
			input.closest(".ant-select-selector")?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true }));
			input.focus();
			const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			setter?.call(input, "col_a,col_b");
			input.dispatchEvent(new Event("input", { bubbles: true }));
			input.dispatchEvent(new Event("change", { bubbles: true }));
		});
		await act(async () => {
			const input = container.querySelector("#fieldRefs") as HTMLInputElement;
			input.dispatchEvent(
				new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true }),
			);
		});
		await flush();
		await flush();

		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();

		expect(api.updateQualityRule).toHaveBeenCalledTimes(1);
		const payload = api.updateQualityRule.mock.calls[0][1] as {
			definition: Record<string, unknown>;
			bindings: Array<Record<string, unknown>>;
		};
		expect(payload.definition.column).toBeUndefined();
		expect(payload.definition.targetColumns).toBeUndefined();
		expect(payload.definition.fieldRefs).toEqual(["col_a", "col_b"]);
		expect(payload.bindings).toEqual([{ datasetId: "dataset-1", scopeType: "DATASET", fieldRefs: ["col_a", "col_b"] }]);
	});

	it("does not copy template def.params into cleansingParams on edit when cleansingFunctions is empty", async () => {
		const templateOnlyRule = {
			id: "rule-tpl-edit",
			name: "模板未选清洗规则",
			type: "COMPLETENESS",
			severity: "MEDIUM",
			datasetId: "dataset-1",
			template: true,
			enabled: true,
			bindings: [{ datasetId: "dataset-1", fieldRefs: ["vendor_name"] }],
			latestVersion: {
				id: "ver-4",
				ruleId: "rule-tpl-edit",
				version: 4,
				status: "PUBLISHED",
				definition: JSON.stringify({
					sql: "SELECT id FROM dwd.ods_orders WHERE vendor_name IS NULL",
					templateCode: "NOT_NULL",
					params: { table: "dwd.ods_orders", column: "vendor_name" },
					column: "vendor_name",
					fieldRefs: ["vendor_name"],
				}),
			},
		};
		api.listQualityRules.mockResolvedValue([templateOnlyRule]);
		api.updateQualityRule.mockResolvedValue({
			...templateOnlyRule,
			latestVersion: { ...templateOnlyRule.latestVersion, version: 5 },
		});

		await render("/governance/rules/catalog/rule-tpl-edit/edit");
		await flush();
		await flush();

		const save = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent === "保存规则",
		) as HTMLButtonElement;
		await act(async () => save.click());
		await flush();

		expect(api.updateQualityRule).toHaveBeenCalledTimes(1);
		const payload = api.updateQualityRule.mock.calls[0][1] as {
			definition: Record<string, unknown>;
		};
		expect(payload.definition.cleansingParams).toBeUndefined();
		expect(payload.definition.params).toEqual({ table: "dwd.ods_orders", column: "vendor_name" });
	});
});
