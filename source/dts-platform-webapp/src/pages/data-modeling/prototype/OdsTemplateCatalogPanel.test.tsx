// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { OdsTemplate } from "@/api/odsTemplateApi";
import { OdsTemplateCatalogPanel } from "./OdsTemplateCatalogPanel";

const mocks = vi.hoisted(() => ({
	list: vi.fn(),
	get: vi.fn(),
	navigate: vi.fn(),
}));

vi.mock("@/api/odsTemplateApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("@/api/odsTemplateApi")>();
	return {
		...actual,
		listOdsTemplates: mocks.list,
		getOdsTemplate: mocks.get,
	};
});

vi.mock("react-router", async (importOriginal) => {
	const actual = await importOriginal<typeof import("react-router")>();
	return {
		...actual,
		useNavigate: () => mocks.navigate,
	};
});

const sampleTemplate: OdsTemplate = {
	id: "tpl-finance-1",
	code: "ods_fin_voucher",
	packageKey: "finance",
	schemaName: "public",
	tableName: "ods_fin_voucher",
	displayName: "财务凭证贴源模板",
	description: "财务凭证标准 ODS 字段模板",
	domainId: "dom-1",
	revision: 2,
	columns: [
		{ name: "voucher_no", label: "凭证号", dataType: "varchar", length: 64, nullable: false, primaryKey: true },
		{ name: "amount", label: "金额", dataType: "numeric", precision: 18, scale: 2, nullable: true },
	],
	updatedAt: "2026-11-22T08:00:00Z",
};

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
	window.matchMedia ??= (query: string) => ({
		matches: false,
		media: query,
		onchange: null,
		addListener: () => {},
		removeListener: () => {},
		addEventListener: () => {},
		removeEventListener: () => {},
		dispatchEvent: () => false,
	});
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	mocks.list.mockResolvedValue([sampleTemplate]);
	mocks.get.mockResolvedValue(sampleTemplate);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	document.body.innerHTML = "";
});

it("opens the built-in RES model wizard even when no package templates are available", async () => {
	mocks.list.mockResolvedValue([]);
	const onCreateRes = vi.fn();
	await act(async () =>
		root.render(
			<MemoryRouter>
				<OdsTemplateCatalogPanel domains={[]} onCreateRes={onCreateRes} />
			</MemoryRouter>,
		),
	);
	const create = Array.from(container.querySelectorAll("button")).find((btn) =>
		btn.textContent?.includes("创建 RES-01"),
	);
	await act(async () => create?.click());
	expect(onCreateRes).toHaveBeenCalledOnce();
	expect(mocks.navigate).not.toHaveBeenCalled();
});

it("lists ODS templates, opens the detail panel with columns, and navigates to Data Integration with templateId", async () => {
	await act(async () =>
		root.render(
			<MemoryRouter>
				<OdsTemplateCatalogPanel domains={[{ id: "dom-1", name: "财务域" } as any]} />
			</MemoryRouter>,
		),
	);

	expect(container.textContent).toContain("财务凭证贴源模板");
	expect(container.textContent).toContain("ods_fin_voucher");
	expect(container.textContent).toContain("public.ods_fin_voucher");
	expect(container.textContent).toContain("V2");

	const ingestBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
		btn.textContent?.includes("按模板创建接入"),
	);
	expect(ingestBtn).toBeDefined();
	await act(async () => ingestBtn?.click());
	expect(mocks.navigate).toHaveBeenCalledWith("/foundation/data-sources/access/new?kind=file&templateId=tpl-finance-1");

	const detailBtn = Array.from(container.querySelectorAll("button")).find(
		(btn) => btn.textContent?.replace(/\s+/g, "") === "查看",
	);
	expect(detailBtn).toBeDefined();
	await act(async () => detailBtn?.click());
	expect(container.querySelector('[data-testid="ods-template-detail-panel"]')?.textContent).toContain("V2");
	expect(document.body.textContent).toContain("voucher_no");
	expect(document.body.textContent).toContain("凭证号");
	expect(document.body.textContent).toContain("varchar(64)");
});
