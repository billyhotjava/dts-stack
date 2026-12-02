import { beforeEach, expect, it, vi } from "vitest";
import {
	downloadDocumentFile,
	listDocumentFiles,
	listDocumentGroups,
	uploadDocumentFile,
	withdrawDocumentFile,
} from "./standardDocumentsApi";

const api = vi.hoisted(() => ({ list: vi.fn(), listAttachments: vi.fn(), upload: vi.fn(), get: vi.fn(), post: vi.fn() }));
vi.mock("@/api/platformApi", () => ({
	listStandards: api.list,
	listStandardAttachments: api.listAttachments,
	uploadStandardAttachment: api.upload,
}));
vi.mock("@/api/apiClient", () => ({ default: { get: api.get, post: api.post } }));
const settings = { allowedExtensions: ["doc", "docx", "pdf"], maxFileSize: 1024 };
beforeEach(() => vi.clearAllMocks());
it("requests the actual catalogue page and trims its search", async () => {
	api.list.mockResolvedValue({ content: [], total: 0 });
	await expect(listDocumentGroups(" 项目 ", 2, 20)).resolves.toEqual({ content: [], total: 0 });
	expect(api.list).toHaveBeenCalledWith({ keyword: "项目", page: 2, size: 20 });
});
it("passes trimmed domain when filtering document groups by domain", async () => {
	api.list.mockResolvedValue({ content: [], total: 0 });
	await listDocumentGroups("", 0, 10, " 项目管理 ");
	expect(api.list).toHaveBeenCalledWith({ keyword: undefined, page: 0, size: 10, domain: "项目管理" });
});
it("passes includePending only when explicitly requested", async () => {
	api.listAttachments.mockResolvedValue([]);
	await listDocumentFiles("standard-1");
	expect(api.listAttachments).toHaveBeenLastCalledWith("standard-1");
	await listDocumentFiles("standard-1", { includePending: true });
	expect(api.listAttachments).toHaveBeenLastCalledWith("standard-1", true);
});
it("posts withdraw request to the attachment withdraw endpoint", async () => {
	api.post.mockResolvedValue({ id: "file-1", approvalStatus: "WITHDRAWN" });
	await expect(withdrawDocumentFile("standard-1", "file-1")).resolves.toEqual({
		id: "file-1",
		approvalStatus: "WITHDRAWN",
	});
	expect(api.post).toHaveBeenCalledWith({
		url: "/modeling/standards/standard-1/attachments/file-1/withdraw",
		_skipErrorToast: true,
	});
});
it("uses authenticated API download rather than an unprotected browser URL", async () => {
	await downloadDocumentFile("standard-1", "file-1");
	expect(api.get).toHaveBeenCalledWith({
		url: "/modeling/standards/standard-1/attachments/file-1/download",
		responseType: "blob",
	});
});
it("submits the selected file and explicit version as multipart data", async () => {
	const file = new File(["%PDF-1.7"], "标准.PDF");
	await uploadDocumentFile("standard-1", file, " v2 ", settings);
	const [id, body] = api.upload.mock.calls[0];
	expect(id).toBe("standard-1");
	expect(body.get("version")).toBe("v2");
	expect(body.get("file").name).toBe("标准.PDF");
});
it("rejects an unsupported extension before sending a file", () => {
	expect(() => uploadDocumentFile("standard-1", new File(["abc"], "bad.exe"), "v1", settings)).toThrow(
		"不支持的文件格式",
	);
	expect(api.upload).not.toHaveBeenCalled();
});
it("rejects empty files, oversized files and a missing version", () => {
	expect(() => uploadDocumentFile("s", new File([], "a.pdf"), "v1", settings)).toThrow("非空文件");
	expect(() => uploadDocumentFile("s", new File([new Uint8Array(1025)], "a.pdf"), "v1", settings)).toThrow("超过");
	expect(() => uploadDocumentFile("s", new File(["pdf"], "a.pdf"), " ", settings)).toThrow("版本");
	expect(api.upload).not.toHaveBeenCalled();
});
it("propagates an upload failure instead of returning a successful default", async () => {
	api.upload.mockRejectedValueOnce(new Error("存储不可用"));
	await expect(uploadDocumentFile("s", new File(["pdf"], "a.pdf"), "v1", settings)).rejects.toThrow("存储不可用");
});
