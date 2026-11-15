// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { StandardDocumentsPanel } from "./StandardDocumentsPanel";

const api = vi.hoisted(() => ({
	groups: vi.fn(),
	files: vi.fn(),
	settings: vi.fn(),
	upload: vi.fn(),
	create: vi.fn(),
	remove: vi.fn(),
	download: vi.fn(),
}));
vi.mock("./standardDocumentsApi", () => ({
	listDocumentGroups: api.groups,
	listDocumentFiles: api.files,
	getDocumentSettings: api.settings,
	uploadDocumentFile: api.upload,
	createDocumentGroup: api.create,
	deleteDocumentFile: api.remove,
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
	createdDate: "2026-11-15T00:00:00Z",
};
const flush = () => act(async () => undefined);
const click = async (name: string) => {
	const button = Array.from(document.body.querySelectorAll("button")).find((b) => b.textContent?.trim() === name);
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
	api.groups.mockResolvedValue({ content: [group], total: 1 });
	api.files.mockResolvedValue([file]);
	api.settings.mockResolvedValue({ allowedExtensions: ["doc", "docx", "pdf"], maxFileSize: 1024 });
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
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
