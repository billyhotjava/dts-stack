// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	listMetadataStandards: vi.fn(),
	getMetadataStandard: vi.fn(),
	listReferenceCodes: vi.fn(),
	getMetadataStandardReferences: vi.fn(),
	listMetadataStandardVersions: vi.fn(),
	publishMetadataStandard: vi.fn(),
	deprecateMetadataStandard: vi.fn(),
	archiveMetadataStandard: vi.fn(),
	restoreMetadataStandard: vi.fn(),
	listDocumentFileLedger: vi.fn(),
	toastSuccess: vi.fn(),
	toastError: vi.fn(),
}));

vi.mock("@/api/platformApi", () => ({
	listMetadataStandards: mocks.listMetadataStandards,
	getMetadataStandard: mocks.getMetadataStandard,
	listReferenceCodes: mocks.listReferenceCodes,
	getMetadataStandardReferences: mocks.getMetadataStandardReferences,
	listMetadataStandardVersions: mocks.listMetadataStandardVersions,
	publishMetadataStandard: mocks.publishMetadataStandard,
	deprecateMetadataStandard: mocks.deprecateMetadataStandard,
	archiveMetadataStandard: mocks.archiveMetadataStandard,
	restoreMetadataStandard: mocks.restoreMetadataStandard,
	createMetadataStandard: vi.fn(),
	updateMetadataStandard: vi.fn(),
	deleteMetadataStandard: vi.fn(),
}));
vi.mock("./standardDocumentsApi", () => ({
	listDocumentFileLedger: mocks.listDocumentFileLedger,
	downloadDocumentFile: vi.fn(),
}));
vi.mock("@/hooks/useModuleManageAccess", () => ({
	useGovernanceManageAccess: () => true,
}));
vi.mock("./MetadataStandardImportModal", () => ({ MetadataStandardImportModal: () => null }));
vi.mock("./StandardPackageActions", () => ({ StandardPackageActions: () => null }));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: any) => (
		<header>
			<h1>{title}</h1>
			{actions}
		</header>
	),
}));
vi.mock("sonner", () => ({
	toast: { success: mocks.toastSuccess, error: mocks.toastError },
}));

import ElementsPage from "./ElementsPage";

let container: HTMLDivElement;
let root: Root;

beforeAll(() => {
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
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	mocks.listReferenceCodes.mockResolvedValue({ content: [] });
	mocks.listDocumentFileLedger.mockResolvedValue({ content: [], total: 0, page: 0, size: 200 });
	mocks.getMetadataStandardReferences.mockResolvedValue({ totalReferences: 0, items: [] });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

describe("ElementsPage lifecycle & version history (GAP-35)", () => {
	it("shows status & version columns, loads version history in detail drawer, and publishes a draft standard", async () => {
		const draftRow = {
			id: "std-1",
			fieldNameCn: "手机号码",
			fieldNameEn: "mobile_no",
			dataType: "VARCHAR",
			dataLength: 11,
			domain: "用户域",
			description: "11位手机号",
			securityLevel: "INTERNAL",
			status: "DRAFT",
			version: 1,
		};
		const activeRow = {
			...draftRow,
			status: "ACTIVE",
			publishedBy: "steward",
			publishedAt: "2026-12-05T07:30:00Z",
		};
		mocks.listMetadataStandards
			.mockResolvedValueOnce({ content: [draftRow], total: 1, page: 0, size: 10 })
			.mockResolvedValueOnce({ content: [activeRow], total: 1, page: 0, size: 10 });
		mocks.listMetadataStandardVersions
			.mockResolvedValueOnce([
				{
					id: "v-1",
					standardId: "std-1",
					version: 1,
					status: "DRAFT",
					actionType: "CREATE",
					changeSummary: "创建字段标准",
					fieldNameCn: "手机号码",
					fieldNameEn: "mobile_no",
					dataType: "VARCHAR",
					dataLength: 11,
					domain: "用户域",
					securityLevel: "INTERNAL",
					snapshotBy: "alice",
					snapshotAt: "2026-12-05T07:00:00Z",
				},
			])
			.mockResolvedValueOnce([
				{
					id: "v-2",
					standardId: "std-1",
					version: 1,
					status: "ACTIVE",
					actionType: "PUBLISH",
					changeSummary: "发布生效",
					fieldNameCn: "手机号码",
					fieldNameEn: "mobile_no",
					dataType: "VARCHAR",
					dataLength: 11,
					domain: "用户域",
					securityLevel: "INTERNAL",
					snapshotBy: "steward",
					snapshotAt: "2026-12-05T07:30:00Z",
				},
			]);
		mocks.publishMetadataStandard.mockResolvedValueOnce(activeRow);

		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/standards/elements"]}>
					<ElementsPage />
				</MemoryRouter>,
			);
		});
		await act(async () => Promise.resolve());

		expect(container.textContent).toContain("草稿");
		expect(container.textContent).toContain("V1");

		const detailBtn = container.querySelector('[data-testid="governance-elements-view-references"]') as HTMLButtonElement;
		expect(detailBtn).toBeTruthy();
		await act(async () => detailBtn.click());
		await act(async () => Promise.resolve());

		expect(mocks.listMetadataStandardVersions).toHaveBeenCalledWith("std-1");
		const historySection = document.querySelector('[data-testid="governance-elements-version-history"]');
		expect(historySection?.textContent).toContain("创建字段标准");

		const publishBtn = document.querySelector('[data-testid="governance-elements-publish"]') as HTMLButtonElement;
		expect(publishBtn).toBeTruthy();
		await act(async () => publishBtn.click());

		const confirmPublish = [...document.querySelectorAll("button")].find(
			(btn) => btn.textContent?.replace(/\s/g, "") === "确认发布",
		) as HTMLButtonElement;
		expect(confirmPublish).toBeTruthy();
		await act(async () => confirmPublish.click());
		await act(async () => Promise.resolve());

		expect(mocks.publishMetadataStandard).toHaveBeenCalledWith("std-1", undefined);
		expect(mocks.toastSuccess).toHaveBeenCalledWith("字段标准已发布生效");
	});

	it("redirects legacy ?tab=documents to standalone standard documents route and opens ?elementId detail with basis documents", async () => {
		const rowWithBasis = {
			id: "std-1",
			fieldNameCn: "手机号码",
			fieldNameEn: "mobile_no",
			dataType: "VARCHAR",
			dataLength: 11,
			domain: "用户域",
			description: "11位手机号",
			securityLevel: "INTERNAL",
			status: "DRAFT",
			version: 1,
			basisDocuments: [
				{
					documentStandardId: "doc-std-1",
					documentStandardName: "数据管理总则",
					attachmentId: "att-v1",
					fileName: "数据管理总则-v1.pdf",
					basisVersion: "v1",
					currentAttachmentId: "att-v2",
					currentFileName: "数据管理总则-v2.pdf",
					currentVersion: "v2",
					outdated: true,
					archived: false,
				},
			],
		};
		mocks.listMetadataStandards.mockResolvedValue({ content: [rowWithBasis], total: 1, page: 0, size: 10 });
		mocks.getMetadataStandard.mockResolvedValue(rowWithBasis);
		mocks.listMetadataStandardVersions.mockResolvedValue([
			{
				id: "v-rb",
				standardId: "std-1",
				version: 1,
				status: "DRAFT",
				actionType: "ROLLBACK",
				changeSummary: "标准包导入回滚还原",
				fieldNameCn: "手机号码",
				fieldNameEn: "mobile_no",
				dataType: "VARCHAR",
				domain: "用户域",
				securityLevel: "INTERNAL",
				snapshotBy: "tester",
				snapshotAt: "2026-12-06T08:00:00Z",
				basisDocuments: rowWithBasis.basisDocuments,
			},
		]);

		let currentLocation = "";
		const LocationObserver = () => {
			const loc = useLocation();
			currentLocation = `${loc.pathname}${loc.search}`;
			return null;
		};

		// 1. Legacy ?tab=documents redirects to /data-modeling/standards/documents
		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/governance/standards/elements?tab=documents&status=PENDING"]}>
					<LocationObserver />
					<Routes>
						<Route path="/governance/standards/elements" element={<ElementsPage />} />
						<Route
							path="/data-modeling/standards/documents"
							element={<div data-testid="standalone-documents-route">独立标准文件页</div>}
						/>
					</Routes>
				</MemoryRouter>,
			);
		});
		await act(async () => Promise.resolve());

		expect(currentLocation).toBe("/data-modeling/standards/documents?status=PENDING");
		expect(container.querySelector('[data-testid="standalone-documents-route"]')).toBeTruthy();

		// 2. Deep-link ?elementId=std-1 auto-opens detail card showing outdated basis document warning and version snapshot
		await act(async () => {
			root.render(
				<MemoryRouter key="element-deep-link" initialEntries={["/governance/standards/elements?elementId=std-1"]}>
					<ElementsPage />
				</MemoryRouter>,
			);
		});
		await act(async () => Promise.resolve());
		await act(async () => Promise.resolve());

		const detailPanel = container.querySelector('[data-testid="governance-elements-detail-panel"]');
		expect(detailPanel).toBeTruthy();
		expect(detailPanel?.textContent).toContain("回滚");
		expect(detailPanel?.textContent).toContain("数据管理总则-v1.pdf");
		expect(detailPanel?.textContent).toContain("文件已升版（v1 → v2，待核对）");
	});
});
