// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import useUserStore from "@/store/userStore";

const mocks = vi.hoisted(() => ({
	canManage: true,
	listLedger: vi.fn(),
	listGroups: vi.fn(),
	getSettings: vi.fn(),
	listVersions: vi.fn(),
	bindBasisElements: vi.fn(),
	upload: vi.fn(),
	createGroup: vi.fn(),
	deleteGroup: vi.fn(),
	download: vi.fn(),
	approve: vi.fn(),
	reject: vi.fn(),
	withdraw: vi.fn(),
	requestDelete: vi.fn(),
	listMetadataStandards: vi.fn(),
	toastSuccess: vi.fn(),
	toastError: vi.fn(),
}));

vi.mock("@/hooks/useModuleManageAccess", () => ({
	useGovernanceManageAccess: () => mocks.canManage,
}));
vi.mock("@/api/platformApi", () => ({
	listMetadataStandards: mocks.listMetadataStandards,
}));
vi.mock("./standardDocumentsApi", async (importOriginal) => {
	const actual = await importOriginal<typeof import("./standardDocumentsApi")>();
	return {
		...actual,
		listDocumentFileLedger: mocks.listLedger,
		listDocumentGroups: mocks.listGroups,
		getDocumentSettings: mocks.getSettings,
		listDocumentFileVersions: mocks.listVersions,
		bindDocumentBasisElements: mocks.bindBasisElements,
		uploadDocumentFile: mocks.upload,
		createDocumentGroup: mocks.createGroup,
		deleteDocumentGroup: mocks.deleteGroup,
		downloadDocumentFile: mocks.download,
		approveDocumentFile: mocks.approve,
		rejectDocumentFile: mocks.reject,
		withdrawDocumentFile: mocks.withdraw,
		requestDeleteDocumentFile: mocks.requestDelete,
	};
});
vi.mock("sonner", () => ({
	toast: { success: mocks.toastSuccess, error: mocks.toastError },
}));

import StandardDocumentsPage from "./StandardDocumentsPage";

let container: HTMLDivElement;
let root: Root;

const flush = () =>
	act(async () => {
		await Promise.resolve();
		await Promise.resolve();
	});

const findButton = (label: string) =>
	Array.from(document.body.querySelectorAll("button")).find(
		(btn) => btn.textContent?.replace(/\s+/g, "") === label.replace(/\s+/g, ""),
	) as HTMLButtonElement | undefined;

const clickButton = async (label: string) => {
	const btn = findButton(label);
	expect(btn, `expected button "${label}"`).toBeDefined();
	await act(async () => btn?.click());
	await flush();
};

const activeDoc = {
	id: "att-v2",
	standardId: "std-group-1",
	standardCode: "DOC_GOV_01",
	standardName: "数据管理总则",
	standardDomain: "管理制度",
	format: "PDF",
	fileName: "数据管理总则-v2.pdf",
	fileSize: 4096,
	version: "v2",
	approvalStatus: "ACTIVE",
	versionCount: 2,
	createdDate: "2026-12-01T00:00:00Z",
	submittedBy: "alice",
	approvedBy: "bob",
	referencedElements: [
		{
			elementId: "elem-1",
			fieldNameCn: "手机号码",
			fieldNameEn: "mobile_no",
			domain: "用户域",
			status: "ACTIVE",
			elementVersion: 1,
			basisAttachmentId: "att-v1",
			basisVersion: "v1",
			currentVersion: "v2",
			outdated: true,
		},
	],
};

const pendingDoc = {
	id: "att-pending-1",
	standardId: "std-group-1",
	standardCode: "DOC_GOV_01",
	standardName: "数据管理总则",
	standardDomain: "管理制度",
	format: "DOCX",
	fileName: "数据管理总则-v3.docx",
	fileSize: 8192,
	version: "v3",
	approvalStatus: "PENDING_REPLACE",
	submittedBy: "alice",
	changeReason: "2026年度修订",
	createdDate: "2026-12-05T00:00:00Z",
	referencedElements: [],
};

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: vi.fn().mockImplementation(() => ({
			matches: false,
			addListener: vi.fn(),
			removeListener: vi.fn(),
			addEventListener: vi.fn(),
			removeEventListener: vi.fn(),
			dispatchEvent: vi.fn(),
		})),
	});
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	mocks.canManage = true;
	useUserStore.getState().actions.setUserInfo({ username: "bob", roles: ["ROLE_INST_DATA_OWNER"] } as any);

	mocks.listLedger.mockResolvedValue({
		content: [activeDoc, pendingDoc],
		total: 2,
		page: 0,
		size: 10,
		counts: { all: 2, active: 1, pending: 1, archived: 1, rejected: 0 },
	});
	mocks.listGroups.mockResolvedValue({
		content: [{ id: "std-group-1", code: "DOC_GOV_01", name: "数据管理总则", domain: "管理制度", currentVersion: "v2" }],
		total: 1,
	});
	mocks.getSettings.mockResolvedValue({ allowedExtensions: ["doc", "docx", "pdf"], maxFileSize: 20 * 1024 * 1024 });
	mocks.listMetadataStandards.mockResolvedValue({
		content: [{ id: "elem-1", fieldNameCn: "手机号码", fieldNameEn: "mobile_no", domain: "用户域", status: "ACTIVE" }],
	});
	mocks.listVersions.mockResolvedValue([
		activeDoc,
		{
			...activeDoc,
			id: "att-v1",
			fileName: "数据管理总则-v1.pdf",
			version: "v1",
			approvalStatus: "ARCHIVED",
		},
	]);
	mocks.bindBasisElements.mockResolvedValue([
		{ ...activeDoc.referencedElements[0], basisAttachmentId: "att-v2", basisVersion: "v2", outdated: false },
	]);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useUserStore.setState({ userInfo: {}, userToken: {} });
	vi.clearAllMocks();
});

describe("StandardDocumentsPage standalone workbench", () => {
	it("renders flat file ledger with bidirectional stale-version hints, detail binding, and version history", async () => {
		let currentPath = "";
		const LocationTracker = () => {
			const loc = useLocation();
			currentPath = `${loc.pathname}${loc.search}`;
			return null;
		};

		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/data-modeling/standards/documents"]}>
					<LocationTracker />
					<Routes>
						<Route path="/data-modeling/standards/documents" element={<StandardDocumentsPage />} />
						<Route path="/governance/standards/elements" element={<div data-testid="elements-landing">字段标准</div>} />
					</Routes>
				</MemoryRouter>,
			);
		});
		await flush();

		expect(mocks.listLedger).toHaveBeenCalledWith(expect.objectContaining({ status: "ALL", page: 0, size: 10 }));
		expect(container.textContent).toContain("数据管理总则-v2.pdf");
		expect(container.textContent).toContain("手机号码");
		expect(container.textContent).toContain("1 项待核对");
		expect(container.textContent).toContain("历史归档 (1)");

		// Open detail modal & confirm saving bidirectional link
		await clickButton("详情");
		const detailModal = document.body.querySelector('[data-testid="standard-document-detail-modal"]');
		expect(detailModal).toBeTruthy();
		expect(detailModal?.textContent).toContain("文件已升版（v1 → v2，待核对）");

		const saveBindBtn = document.body.querySelector('[data-testid="detail-save-basis-elements"]') as HTMLButtonElement;
		expect(saveBindBtn).toBeTruthy();
		await act(async () => saveBindBtn.click());
		await flush();
		expect(mocks.bindBasisElements).toHaveBeenCalledWith("std-group-1", "att-v2", ["elem-1"]);

		// Switch to version history modal
		await clickButton("查看版本历史");
		expect(mocks.listVersions).toHaveBeenCalledWith("std-group-1", "att-v2");
		const historyModal = document.body.querySelector('[data-testid="standard-document-history-modal"]');
		expect(historyModal?.textContent).toContain("数据管理总则-v1.pdf");
		expect(historyModal?.textContent).toContain("已归档");
		expect(currentPath).toBe("/data-modeling/standards/documents");
	});

	it("hides maintainer tabs/actions for read-only users and respects strict non-self-review for submitter", async () => {
		mocks.canManage = false;
		mocks.listLedger.mockResolvedValueOnce({
			content: [activeDoc],
			total: 1,
			page: 0,
			size: 10,
			counts: { all: 1, active: 1, pending: 0, archived: 0, rejected: 0 },
		});

		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/data-modeling/standards/documents"]}>
					<StandardDocumentsPage />
				</MemoryRouter>,
			);
		});
		await flush();

		expect(container.textContent).not.toContain("待审批");
		expect(container.textContent).not.toContain("历史归档");
		const uploadBtn = container.querySelector('[data-testid="standard-documents-upload-btn"]') as HTMLButtonElement;
		expect(uploadBtn?.disabled).toBe(true);
	});

	it("honors ?status=PENDING deep link and separates submitter withdraw from reviewer approve/reject", async () => {
		useUserStore.getState().actions.setUserInfo({ username: "alice", roles: ["ROLE_DEPT_DATA_OWNER"] } as any);
		mocks.listLedger.mockResolvedValue({
			content: [pendingDoc],
			total: 1,
			page: 0,
			size: 10,
			counts: { all: 2, active: 1, pending: 1, archived: 1, rejected: 0 },
		});
		mocks.withdraw.mockResolvedValue({ ...pendingDoc, approvalStatus: "WITHDRAWN" });

		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/data-modeling/standards/documents?status=PENDING"]}>
					<StandardDocumentsPage />
				</MemoryRouter>,
			);
		});
		await flush();

		expect(mocks.listLedger).toHaveBeenCalledWith(expect.objectContaining({ status: "PENDING" }));
		expect(findButton("通过")).toBeUndefined();
		expect(findButton("驳回")).toBeUndefined();
		await clickButton("撤回申请");
		await clickButton("确认撤回");
		expect(mocks.withdraw).toHaveBeenCalledWith("std-group-1", "att-pending-1");
	});

	it("shows server 409 reference-block details when delete request is rejected due to linked field standards", async () => {
		mocks.requestDelete.mockRejectedValueOnce({
			response: {
				data: {
					detail: "该标准文件仍被 1 项在用字段标准作为依据引用，请先解除关联后再删除：手机号码(mobile_no)",
				},
			},
		});

		await act(async () => {
			root.render(
				<MemoryRouter initialEntries={["/data-modeling/standards/documents"]}>
					<StandardDocumentsPage />
				</MemoryRouter>,
			);
		});
		await flush();

		await clickButton("申请删除");
		await clickButton("提交删除申请");
		expect(document.body.textContent).toContain("该标准文件仍被 1 项在用字段标准作为依据引用");
	});
});
