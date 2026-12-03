// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { extractDownloadErrorMessage } from "./UnstructuredAssetPanel";

describe("UnstructuredAssetPanel download Blob error parsing (GAP-34B)", () => {
	it("extracts exact Chinese denial reason from JHipster ProblemDetail JSON inside err.response.data Blob", async () => {
		const blob = new Blob(
			[
				JSON.stringify({
					type: "https://www.jhipster.tech/problem/problem-with-message",
					title: "Forbidden",
					status: 403,
					detail: '403 FORBIDDEN "当前账号密级权限不足，无法访问该文件资产"',
					message: "error.http.403",
				}),
			],
			{ type: "application/problem+json" },
		);

		const msg = await extractDownloadErrorMessage(
			{
				message: "Request failed with status code 403",
				response: { status: 403, data: blob },
			},
			"文件下载失败，请确认密级与部门权限",
		);

		expect(msg).toBe("当前账号密级权限不足，无法访问该文件资产");
	});

	it("extracts message field from JSON Blob inside err.response.data", async () => {
		const blob = new Blob(
			[JSON.stringify({ status: 403, message: "当前部门上下文无权访问该文件资产" })],
			{ type: "application/json" },
		);

		const msg = await extractDownloadErrorMessage(
			{
				message: "Forbidden",
				response: { status: 403, data: blob },
			},
			"文件下载失败，请确认密级与部门权限",
		);

		expect(msg).toBe("当前部门上下文无权访问该文件资产");
	});

	it("supports err.data Blob with title fallback when message/detail are absent", async () => {
		const blob = new Blob([JSON.stringify({ title: "文件密级高于当前授权等级" })], {
			type: "application/json",
		});

		const msg = await extractDownloadErrorMessage(
			{ data: blob },
			"文件下载失败，请确认密级与部门权限",
		);

		expect(msg).toBe("文件密级高于当前授权等级");
	});

	it("falls back cleanly when Blob contains non-JSON HTML or error has no Blob", async () => {
		const htmlBlob = new Blob(["<html><body>403 Forbidden</body></html>"], { type: "text/html" });

		const htmlMsg = await extractDownloadErrorMessage(
			{ response: { status: 403, data: htmlBlob } },
			"文件下载失败，请确认密级与部门权限",
		);
		expect(htmlMsg).toBe("文件下载失败，请确认密级与部门权限");

		const plainMsg = await extractDownloadErrorMessage(
			{ response: { status: 403, data: { detail: '403 FORBIDDEN "部门不匹配"' } } },
			"文件下载失败，请确认密级与部门权限",
		);
		expect(plainMsg).toBe("部门不匹配");
	});
});
