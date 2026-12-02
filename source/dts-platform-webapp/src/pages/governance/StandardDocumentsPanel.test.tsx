// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import useUserStore from "@/store/userStore";
import { StandardDocumentsPanel } from "./StandardDocumentsPanel";

const api = vi.hoisted(() => ({
	groups: vi.fn(),
	files: vi.fn(),
	pending: vi.fn(),
	settings: vi.fn(),
	upload: vi.fn(),
	create: vi.fn(),
	remove: vi.fn(),
	requestDelete: vi.fn(),
	approve: vi.fn(),
	reject: vi.fn(),
	withdraw: vi.fn(),
	download: vi.fn(),
}));
vi.mock("./standardDocumentsApi", () => ({
	listDocumentGroups: api.groups,
	listDocumentFiles: api.files,
	listPendingDocumentFiles: api.pending,
	getDocumentSettings: api.settings,
	uploadDocumentFile: api.upload,
	createDocumentGroup: api.create,
	deleteDocumentFile: api.remove,
	requestDeleteDocumentFile: api.requestDelete,
	approveDocumentFile: api.approve,
	rejectDocumentFile: api.reject,
	withdrawDocumentFile: api.withdraw,
	downloadDocumentFile: api.download,
}));
let container: HTMLDivElement;
let root: Root;
const group = {
	id: "standard-1",
	code: "STD_PROJECT",
	name: "项目数据标准",
	domain: "项目管理",
	currentVersion: "v1",
	status: "DRAFT",
};
const file = {
	id: "file-1",
	fileName: "项目标准.pdf",
	fileSize: 128,
	version: "v1",
	approvalStatus: "ACTIVE",
	createdDate: "2026-11-15T00:00:00Z",
};
const flush = () => act(async () => undefined);
const findButton = (name: string) =>
	Array.from(document.body.querySelectorAll("button")).find((b) => b.textContent?.replace(/\s+/g, "") === name);
const click = async (name: string) => {
	const button = findButton(name);
	expect(button).toBeDefined();
	await act(async () => button?.click());
	await flush();
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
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
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	useUserStore.getState().actions.setUserInfo({ username: "alice", roles: ["ROLE_DEPT_DATA_OWNER"] } as any);
	api.groups.mockResolvedValue({ content: [group], total: 1 });
	api.files.mockResolvedValue([file]);
	api.pending.mockResolvedValue([]);
	api.settings.mockResolvedValue({ allowedExtensions: ["doc", "docx", "pdf"], maxFileSize: 1024 });
	api.withdraw.mockResolvedValue({ id: "pending-1", approvalStatus: "WITHDRAWN" });
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	useUserStore.setState({ userInfo: {}, userToken: {} });
	vi.clearAllMocks();
});

it("opens actual files in the selected standard group for a read-only user", async () => {
	await act(async () => root.render(<StandardDocumentsPanel canManage={false} />));
	await flush();
	expect(container.textContent).toContain("项目数据标准");
	await click("文件管理");
	expect(api.files).toHaveBeenCalledWith("standard-1");
	expect(document.body.textContent).toContain("项目标准.pdf");
	expect(
		Array.from(document.body.querySelectorAll("button")).find((b) => b.textContent?.trim() === "新建分组")?.disabled,
	).toBe(true);
	expect(document.body.querySelector('input[type="file"]')).toBeNull();
});

it("shows a request failure distinctly from an empty file catalogue", async () => {
	api.groups.mockRejectedValueOnce(new Error("标准服务不可用"));
	await act(async () => root.render(<StandardDocumentsPanel canManage={true} />));
	await flush();
	expect(container.textContent).toContain("标准服务不可用");
	expect(container.textContent).not.toContain("暂无标准文件分组");
});

it("keeps an unsuccessful upload visible and reports the server error", async () => {
	api.upload.mockRejectedValueOnce(new Error("附件加密未配置"));
	await act(async () => root.render(<StandardDocumentsPanel canManage={true} />));
	await flush();
	await click("文件管理");
	const input = document.body.querySelector('input[type="file"]') as HTMLInputElement;
	const selected = new File(["%PDF-1.7"], "新标准.pdf", { type: "application/pdf" });
	Object.defineProperty(input, "files", { value: [selected], configurable: true });
	await act(async () => input.dispatchEvent(new Event("change", { bubbles: true })));
	await click("上传文件");
	expect(api.upload).toHaveBeenCalledWith("standard-1", selected, "v1", expect.anything());
	expect(document.body.textContent).toContain("附件加密未配置");
	expect(document.body.textContent).toContain("新标准.pdf");
});

it("requests pending files for maintainers, shows WITHDRAWN tag, and lets submitter withdraw own pending file", async () => {
	const pendingFile = {
		id: "pending-1",
		standardId: "standard-1",
		fileName: "待审制度.doc",
		fileSize: 256,
		version: "v2",
		approvalStatus: "PENDING_CREATE",
		submittedBy: "alice",
		createdDate: "2026-12-02T00:00:00Z",
	};
	const withdrawnFile = {
		id: "withdrawn-1",
		standardId: "standard-1",
		fileName: "已撤回草案.doc",
		fileSize: 200,
		version: "v1.1",
		approvalStatus: "WITHDRAWN",
		submittedBy: "alice",
		createdDate: "2026-12-01T00:00:00Z",
	};
	api.pending.mockResolvedValue([pendingFile]);
	api.files.mockResolvedValue([file, pendingFile, withdrawnFile]);

	await act(async () => root.render(<StandardDocumentsPanel canManage={true} />));
	await flush();

	expect(container.textContent).toContain("待审 1");
	await click("文件管理");
	expect(api.files).toHaveBeenCalledWith("standard-1", { includePending: true });
	expect(document.body.textContent).toContain("待新增审批");
	expect(document.body.textContent).toContain("已撤回");
	// Submitter sees withdraw, not self-approve
	expect(findButton("通过")).toBeUndefined();
	await click("撤回申请");
	await click("确认撤回");
	expect(api.withdraw).toHaveBeenCalledWith("standard-1", "pending-1");
});

it("lets a non-submitter reviewer approve or reject a pending file without showing withdraw", async () => {
	useUserStore.getState().actions.setUserInfo({ username: "bob", roles: ["ROLE_INST_DATA_OWNER"] } as any);
	const pendingFile = {
		id: "pending-2",
		standardId: "standard-1",
		fileName: "他人提交制度.doc",
		fileSize: 256,
		version: "v2",
		approvalStatus: "PENDING_REPLACE",
		submittedBy: "alice",
		createdDate: "2026-12-02T00:00:00Z",
	};
	api.files.mockResolvedValue([file, pendingFile]);

	await act(async () => root.render(<StandardDocumentsPanel canManage={true} />));
	await flush();
	await click("文件管理");
	expect(api.files).toHaveBeenCalledWith("standard-1", { includePending: true });
	expect(findButton("通过")).toBeDefined();
	expect(findButton("驳回")).toBeDefined();
	expect(findButton("撤回申请")).toBeUndefined();
});
