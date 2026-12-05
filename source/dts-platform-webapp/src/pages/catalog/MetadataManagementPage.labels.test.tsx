// @vitest-environment jsdom
import { act } from "react";
import { App } from "antd";
import { createRoot } from "react-dom/client";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import MetadataManagementPage from "./MetadataManagementPage";

const api = vi.hoisted(() => ({
	list: vi.fn().mockResolvedValue({
		content: [
			{
				id: "a1",
				name: "known",
				domainId: "11111111-1111-1111-1111-111111111111",
				domain: "11111111-1111-1111-1111-111111111111",
				matchStatus: "MATCHED",
			},
			{
				id: "a2",
				name: "legacy",
				domainId: "22222222-2222-2222-2222-222222222222",
				domain: "22222222-2222-2222-2222-222222222222",
				matchStatus: "DTS_NATIVE",
			},
			{ id: "a3", name: "unassigned", syncStatus: "SOURCE_MISSING" },
		],
		total: 3,
	}),
	params: new URLSearchParams(),
	update: vi.fn(),
}));
vi.mock("@/api/platformApi", () => ({
	listCatalogGovernanceIntakeAssets: api.list,
	listCatalogAssetsV2: api.list,
	getCatalogAssetV2: vi.fn(),
	updateCatalogAssetV2Governance: vi.fn(),
}));
vi.mock("@/hooks/useModuleManageAccess", () => ({ useCatalogMaintainerAccess: () => true }));
vi.mock("@/hooks/useCatalogDomainOptions", () => ({
	useCatalogDomainOptions: () => ({ labelByKey: { "11111111-1111-1111-1111-111111111111": "设备制造数据域" } }),
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("react-router", () => ({ useSearchParams: () => [api.params, api.update] }));
vi.mock("@/components/table", () => ({
	CompactTable: ({ columns, dataSource }: any) => (
		<div>
			{dataSource.map((row: any) => (
				<div key={row.id}>
					{columns.map((c: any, i: number) => (
						<span key={i}>{c.render ? c.render(row[c.dataIndex], row) : row[c.dataIndex]}</span>
					))}
				</div>
			))}
		</div>
	),
}));

let cleanup: (() => void) | undefined;
beforeAll(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: vi.fn().mockImplementation(() => ({
			matches: false,
			addListener: vi.fn(),
			removeListener: vi.fn(),
			addEventListener: vi.fn(),
			removeEventListener: vi.fn(),
		})),
	});
});
afterEach(() => cleanup?.());

it("resolves known domain identities and distinguishes unresolved references from unassigned assets", async () => {
	const container = document.createElement("div");
	document.body.appendChild(container);
	const root = createRoot(container);
	cleanup = () => {
		act(() => root.unmount());
		container.remove();
	};
	await act(async () => {
		root.render(
			<App>
				<MetadataManagementPage />
			</App>,
		);
	});
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 330));
	});
	expect(api.list).toHaveBeenCalled();
	expect(container.textContent).toContain("设备制造数据域");
	expect(container.textContent).toContain("待确认数据域");
	expect(container.textContent).toContain("缺业务归属数据域");
	expect(container.textContent).toContain("平台原生资产");
	expect(container.textContent).not.toMatch(/[12]{8}-[12]{4}-[12]{4}-[12]{4}-[12]{12}/);
	expect(container.textContent).not.toContain("DTS_NATIVE");
	expect(container.textContent?.match(/源端已不存在/g)).toHaveLength(1);
	expect(container.textContent).not.toContain("SOURCE_MISSING");
});
