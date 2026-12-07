import { beforeEach, expect, it, vi } from "vitest";
import {
	bindDocumentBasisElements,
	downloadDocumentFile,
	generateDocumentGroupCode,
	listDocumentFileLedger,
	listDocumentFileVersions,
	listDocumentFiles,
	listDocumentGroups,
	suggestNextVersion,
	uploadDocumentFile,
	validateDocumentMagicBytes,
	withdrawDocumentFile,
} from "./standardDocumentsApi";

const api = vi.hoisted(() => ({
	list: vi.fn(),
	listAttachments: vi.fn(),
	upload: vi.fn(),
	get: vi.fn(),
	post: vi.fn(),
	put: vi.fn(),
}));
vi.mock("@/api/platformApi", () => ({
	listStandards: api.list,
	listStandardAttachments: api.listAttachments,
	uploadStandardAttachment: api.upload,
}));
vi.mock("@/api/apiClient", () => ({ default: { get: api.get, post: api.post, put: api.put } }));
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

it("queries flat file ledger, version history, and binds basis elements", async () => {
	api.get.mockResolvedValueOnce({ content: [], total: 0, page: 0, size: 10 });
	await listDocumentFileLedger({ keyword: " 制度 ", domain: "管理制度", format: "pdf", status: "pending", page: 1, size: 20 });
	expect(api.get).toHaveBeenCalledWith({
		url: "/modeling/standards/attachments",
		params: { page: 1, size: 20, keyword: "制度", domain: "管理制度", format: "PDF", status: "PENDING" },
	});

	api.get.mockResolvedValueOnce([]);
	await listDocumentFileVersions("std-1", "att-2");
	expect(api.get).toHaveBeenCalledWith({ url: "/modeling/standards/std-1/attachments/att-2/versions" });

	api.put.mockResolvedValueOnce([]);
	await bindDocumentBasisElements("std-1", "att-2", ["el-1"]);
	expect(api.put).toHaveBeenCalledWith({
		url: "/modeling/standards/std-1/attachments/att-2/basis-elements",
		data: { elementIds: ["el-1"] },
		_skipErrorToast: true,
	});
});

it("suggests next version, generates valid group codes, and checks magic bytes for spoofed PDF", async () => {
	expect(suggestNextVersion("v1")).toBe("v2");
	expect(suggestNextVersion("v1.2")).toBe("v1.3");
	expect(generateDocumentGroupCode("数据总则")).toMatch(/^[A-Za-z][A-Za-z0-9_-]{0,63}$/);

	const validPdf = new File(["%PDF-1.7 body"], "ok.pdf", { type: "application/pdf" });
	expect(await validateDocumentMagicBytes(validPdf)).toBeNull();

	const fakePdf = new File(["plain text"], "spoof.pdf", { type: "application/pdf" });
	expect(await validateDocumentMagicBytes(fakePdf)).toContain("签名");
});
