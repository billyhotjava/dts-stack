// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ModelWorkbenchCatalogEntry } from "@/api/modelSpecApi";
import { ModelWorkbenchObjectDirectory } from "./ModelWorkbenchObjectDirectory";

const mocks = vi.hoisted(() => ({ listPage: vi.fn() }));
vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	listModelWorkbenchCatalogPage: mocks.listPage,
}));

const sampleEntries: ModelWorkbenchCatalogEntry[] = [
	{
		kind: "MODEL_SPEC",
		id: "ads-1",
		name: "biz_ads_patent_board",
		code: "biz_ads_patent_board",
		planId: "plan-1",
		domainId: "domain-1",
		objectType: "APPLICATION",
		layer: "ADS",
		status: "DRAFT",
		revision: 1,
	},
	{
		kind: "MODEL_SPEC",
		id: "dwd-1",
		name: "biz_dwd_patent_register",
		code: "biz_dwd_patent_register",
		planId: "plan-1",
		domainId: "domain-1",
		objectType: "FACT",
		layer: "DWD",
		status: "DRAFT",
		revision: 2,
	},
	{
		kind: "MODEL_SPEC",
		id: "dws-1",
		name: "biz_dws_patent_monthly",
		code: "biz_dws_patent_monthly",
		planId: "plan-1",
		domainId: "domain-1",
		objectType: "SUMMARY",
		layer: "DWS",
		status: "PUBLISHED",
		revision: 3,
	},
	{
		kind: "MODEL_SPEC",
		id: "dim-1",
		name: "dim_patent_lifecycle_status",
		code: "dim_patent_lifecycle_status",
		planId: "plan-1",
		domainId: "domain-1",
		objectType: "DIMENSION",
		layer: "DWD",
		status: "DRAFT",
		revision: 1,
	},
	{
		kind: "MODEL_SPEC",
		id: "ods-1",
		name: "ods_patent_register",
		code: "ods_patent_register",
		planId: "plan-1",
		domainId: "domain-1",
		objectType: "SOURCE",
		layer: "ODS",
		status: "PUBLISHED",
		revision: 1,
	},
];

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	vi.useFakeTimers();
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	mocks.listPage.mockReset().mockResolvedValue({
		content: sampleEntries,
		totalElements: sampleEntries.length,
		page: 0,
		size: 50,
		totalPages: 1,
	});
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.useRealTimers();
});

describe("ModelWorkbenchObjectDirectory hierarchical tree", () => {
	it("groups models in canonical warehouse order with icons, active highlight, and collapsible layers", async () => {
		const onOpen = vi.fn();
		await act(async () => {
			root.render(
				<ModelWorkbenchObjectDirectory
					onOpen={onOpen}
					activeEntryKey="MODEL_SPEC:dwd-1"
					openEntryKeys={new Set(["MODEL_SPEC:dwd-1", "MODEL_SPEC:ads-1"])}
					dirtyEntryKeys={new Set(["MODEL_SPEC:dwd-1"])}
				/>,
			);
		});
		await act(async () => {
			await vi.advanceTimersByTimeAsync(250);
		});

		const groups = Array.from(container.querySelectorAll<HTMLElement>(".dmx-dir-group")).map((el) =>
			el.getAttribute("aria-label"),
		);
		expect(groups).toEqual(["ODS 贴源层", "DIM 公共维度", "DWD 明细事实层", "DWS 汇总层", "ADS 应用层"]);

		const activeBtn = container.querySelector<HTMLButtonElement>('.dmx-dir-item__btn[aria-current="true"]');
		expect(activeBtn?.textContent).toBe("biz_dwd_patent_register");
		expect(activeBtn?.querySelector(".dmx-dir-item__meta")).toBeNull();
		expect(activeBtn?.querySelector(".dmx-dir-item__dot--dirty")).not.toBeNull();
		expect(activeBtn?.querySelector("svg")).not.toBeNull();

		await act(async () => activeBtn?.click());
		expect(onOpen).toHaveBeenCalledWith(expect.objectContaining({ id: "dwd-1" }));

		// Collapse ODS group and verify its children hide while others stay expanded
		const odsHeader = container.querySelector<HTMLButtonElement>(
			'section[aria-label="ODS 贴源层"] .dmx-dir-group__header',
		);
		expect(odsHeader?.getAttribute("aria-expanded")).toBe("true");
		await act(async () => odsHeader?.click());
		expect(odsHeader?.getAttribute("aria-expanded")).toBe("false");
		expect(container.querySelector('section[aria-label="ODS 贴源层"] .dmx-dir-group__list')).toBeNull();
		expect(container.querySelector('section[aria-label="DWD 明细事实层"] .dmx-dir-group__list')).not.toBeNull();
	});
});
