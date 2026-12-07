// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const routerPush = vi.fn();
const routerReplace = vi.fn();
const getCatalogAssetsOverviewMock = vi.fn();
const getDomainTreeMock = vi.fn();

vi.mock("@/routes/hooks", () => ({
	useRouter: () => ({ push: routerPush, replace: routerReplace }),
}));

vi.mock("@/api/platformApi", () => ({
	getCatalogAssetsOverview: (...args: unknown[]) => getCatalogAssetsOverviewMock(...args),
	getDomainTree: (...args: unknown[]) => getDomainTreeMock(...args),
}));

vi.mock("@/components/chart", () => ({
	Chart: () => <div data-testid="mock-chart" />,
}));

vi.mock("./assets/AssetLifecycleMetricsSection", () => ({
	AssetLifecycleMetricsSection: () => <div data-testid="mock-lifecycle" />,
}));

import AssetOverviewPage from "./AssetOverviewPage";

describe("AssetOverviewPage domain & KPI drill-down", () => {
	let container: HTMLDivElement;
	let root: Root;

	beforeEach(() => {
		(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
		if (!window.matchMedia) {
			Object.defineProperty(window, "matchMedia", {
				writable: true,
				value: (query: string) => ({
					matches: false,
					media: query,
					onchange: null,
					addListener: () => undefined,
					removeListener: () => undefined,
					addEventListener: () => undefined,
					removeEventListener: () => undefined,
					dispatchEvent: () => false,
				}),
			});
		}
		container = document.createElement("div");
		document.body.appendChild(container);
		root = createRoot(container);
		routerPush.mockReset();
		routerReplace.mockReset();
		getDomainTreeMock.mockResolvedValue({
			tree: [{ id: "dom-fin", name: "财务域", code: "FIN", children: [] }],
			stats: {
				all: { total: 12, attention: 3 },
				unassigned: { total: 2, attention: 1 },
				byDomain: { "dom-fin": { total: 10, attention: 2 } },
				truncated: false,
			},
		});
		getCatalogAssetsOverviewMock.mockResolvedValue({
			total: 12,
			attention: 3,
			unclassified: 4,
			tagged: 6,
			tagCoveragePercent: 50,
			eligibilityCounts: { ELIGIBLE: 9, CONDITIONAL: 1, BLOCKED: 2 },
			governanceStatusCounts: { READY: 9, INCOMPLETE: 3 },
			byDomain: { "dom-fin": { total: 10, attention: 2 } },
			missingDomain: 2,
			truncated: false,
		});
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		container.remove();
	});

	const flush = async () => {
		await act(async () => {
			await new Promise((resolve) => setTimeout(resolve, 20));
		});
	};

	it("drills down from all 4 KPI cards and domain quick pills preserving domain scope", async () => {
		await act(async () =>
			root.render(
				<MemoryRouter initialEntries={["/catalog/assets?domain=dom-fin"]}>
					<AssetOverviewPage />
				</MemoryRouter>,
			),
		);
		await flush();

		const totalBtn = container.querySelector('[data-testid="kpi-total"]')?.closest("button");
		expect(totalBtn).toBeTruthy();
		await act(async () => {
			totalBtn?.click();
		});
		expect(routerPush).toHaveBeenLastCalledWith("/catalog/search?view=table&domain=dom-fin");

		const attentionBtn = container.querySelector('[data-testid="kpi-attention"]') as HTMLButtonElement | null;
		expect(attentionBtn).toBeTruthy();
		await act(async () => {
			attentionBtn?.click();
		});
		expect(routerPush).toHaveBeenLastCalledWith("/catalog/search?view=table&domain=dom-fin&eligibility=BLOCKED");

		const unclassifiedBtn = container.querySelector('[data-testid="kpi-unclassified"]') as HTMLButtonElement | null;
		await act(async () => {
			unclassifiedBtn?.click();
		});
		expect(routerPush).toHaveBeenLastCalledWith("/catalog/search?view=table&domain=dom-fin&unclassified=1");

		const tagBtn = container.querySelector('[data-testid="kpi-tag-coverage"]')?.closest("button");
		await act(async () => {
			tagBtn?.click();
		});
		expect(routerPush).toHaveBeenLastCalledWith("/catalog/search?view=table&domain=dom-fin&tab=catalog-tags");

		const pills = container.querySelectorAll('[data-testid="domain-bars-drill-pills"] button');
		expect(pills.length).toBeGreaterThanOrEqual(2);
		await act(async () => {
			(pills[0] as HTMLButtonElement).click();
		});
		expect(routerPush).toHaveBeenLastCalledWith("/catalog/search?view=table&domain=dom-fin");
	});
});
