// @vitest-environment jsdom
import { Form } from "antd";
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, useLocation } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AccessPlanFormValues } from "@/pages/foundation/access/accessPlan.types";

const accessMocks = vi.hoisted(() => ({
	selections: vi.fn(),
	getDefaultDestinationStatus: vi.fn(),
	discoverTables: vi.fn(),
}));

vi.mock("@/api/services/dataSourcesService", () => ({
	default: { selections: accessMocks.selections },
}));

vi.mock("@/api/ingestion", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/ingestion")>();
	return {
		...actual,
		ingestionTaskAPI: {
			...actual.ingestionTaskAPI,
			getDefaultDestinationStatus: accessMocks.getDefaultDestinationStatus,
			discoverTables: accessMocks.discoverTables,
		},
	};
});

import { accessPrefillFromSearch } from "@/pages/foundation/access/AccessWorkspace";
import {
	extractAccessPlanPrefill,
	stripAccessPlanPrefillFromSearch,
	useAccessPlanWizard,
} from "@/pages/foundation/access/useAccessPlanWizard";
import {
	SUGGESTED_INGESTION_BUTTON_LABEL,
	SuggestedIngestionActionButton,
} from "./SuggestedIngestionActionButton";

describe("GAP-32 suggested ingestion action and wizard prefill handoff", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		vi.clearAllMocks();
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		accessMocks.selections.mockImplementation(async (params?: { capability?: string }) => {
			if (params?.capability === "DBT_TARGET") {
				return {
					capability: "DBT_TARGET",
					defaultDataSourceId: "target-1",
					items: [{ id: "target-1", name: "默认湖", type: "postgresql", recommended: true }],
				};
			}
			return {
				capability: "INGESTION_SOURCE",
				items: [{ id: "ext-src-1", name: "ERP PostgreSQL", type: "postgresql" }],
			};
		});
		accessMocks.getDefaultDestinationStatus.mockResolvedValue({
			available: true,
			writerTypeReady: true,
			writerConfigReady: true,
			writerType: "postgresqlwriter",
			destinationName: "默认湖",
		});
		accessMocks.discoverTables.mockResolvedValue([
			{ schema: "erp_ods", name: "sales_orders", type: "TABLE" },
			{ schema: "erp_ods", name: "customers", type: "TABLE" },
		]);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
		document.body.innerHTML = "";
	});

	it("navigates to the database access plan wizard with prefill query params when clicked", async () => {
		let observedPath = "";
		function LocationSpy() {
			const loc = useLocation();
			observedPath = `${loc.pathname}${loc.search}`;
			return null;
		}
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/data-modeling/dimensions/workbench"]}>
					<SuggestedIngestionActionButton
						action={{
							actionType: "INGEST_TO_EXECUTION_TARGET",
							label: "前往数据接入将外部源表同步至模型执行目标库",
							sourceDataSourceId: "ext-src-1",
							schemaName: "erp_ods",
							tableName: "sales_orders",
							recommendedRoute:
								"/foundation/data-sources/access?prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders",
						}}
					/>
					<LocationSpy />
				</MemoryRouter>,
			);
		});

		const button = container.querySelector(
			'[data-testid="modeling-suggested-ingestion-action"]',
		) as HTMLButtonElement | null;
		expect(button).not.toBeNull();
		expect(button?.textContent).toContain(SUGGESTED_INGESTION_BUTTON_LABEL);

		await act(async () => {
			button?.click();
		});

		expect(observedPath).toBe(
			"/foundation/data-sources/access/new?prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders&kind=database",
		);
	});

	it("prefills database source and selected table from URL query params and clears them after consumption", async () => {
		expect(accessPrefillFromSearch("?prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders")).toEqual({
			prefillSourceId: "ext-src-1",
			prefillTable: "erp_ods.sales_orders",
		});
		expect(extractAccessPlanPrefill("?kind=database&prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders")).toEqual({
			prefillSourceId: "ext-src-1",
			prefillTable: "erp_ods.sales_orders",
		});
		expect(stripAccessPlanPrefillFromSearch("?kind=database&prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders")).toBe(
			"?kind=database",
		);

		let formRef!: ReturnType<typeof Form.useForm<AccessPlanFormValues>>[0];
		let wizardRef!: ReturnType<typeof useAccessPlanWizard>;
		let observedSearch = "";

		function WizardHarness() {
			const [form] = Form.useForm<AccessPlanFormValues>();
			const loc = useLocation();
			observedSearch = loc.search;
			formRef = form;
			wizardRef = useAccessPlanWizard({ kind: "database", form });
			if (wizardRef.loading) return createElement("div", null, "loading");
			return createElement(
				Form,
				{ form, initialValues: { tableSelectionMode: "all", selectedTables: [] } },
				createElement("div", null, "ready"),
			);
		}

		await act(async () => {
			root.render(
				<MemoryRouter
					initialEntries={[
						"/foundation/data-sources/access/new?kind=database&prefillSourceId=ext-src-1&prefillTable=erp_ods.sales_orders",
					]}
				>
					<WizardHarness />
				</MemoryRouter>,
			);
		});
		await act(async () => {
			await Promise.resolve();
			await Promise.resolve();
		});

		expect(wizardRef.loading).toBe(false);
		expect(formRef.getFieldValue("sourceDataSourceId")).toBe("ext-src-1");
		expect(formRef.getFieldValue("tableSelectionMode")).toBe("manual");
		expect(formRef.getFieldValue("selectedTables")).toEqual(["erp_ods.sales_orders"]);
		expect(accessMocks.discoverTables).toHaveBeenCalledWith(
			expect.objectContaining({ source: { dataSourceId: "ext-src-1" } }),
		);
		expect(observedSearch).toBe("?kind=database");
	});
});
