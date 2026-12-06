// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	listAuditLogs: vi.fn(),
	apiGet: vi.fn(),
	messageSuccess: vi.fn(),
	messageError: vi.fn(),
}));

vi.mock("@/api/platformApi", () => ({
	listAuditLogs: mocks.listAuditLogs,
}));

vi.mock("@/api/apiClient", () => ({
	default: {
		get: mocks.apiGet,
	},
}));

vi.mock("antd", async (original) => {
	const actual = await original<typeof import("antd")>();
	return {
		...actual,
		message: {
			...actual.message,
			success: mocks.messageSuccess,
			error: mocks.messageError,
		},
	};
});

import { OpsStructuredAuditLogPanel } from "./OpsStructuredAuditLogPanel";

let root: Root;
let container: HTMLDivElement;

beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
			dispatchEvent: () => false,
		}),
	});
});

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	mocks.listAuditLogs.mockReset();
	mocks.apiGet.mockReset();
	mocks.messageSuccess.mockReset();
	mocks.messageError.mockReset();
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

async function flush() {
	await act(async () => {
		await Promise.resolve();
		await Promise.resolve();
	});
}

it("renders faultSummaryOnly banner, hides success-only filter, and exports CSV via authenticated Blob request with active filters", async () => {
	mocks.listAuditLogs.mockResolvedValue({
		faultSummaryOnly: true,
		totalElements: 1,
		content: [
			{
				id: 101,
				occurredAt: "2026-12-06T08:00:00Z",
				clientIp: "10.10.1.5",
				targetIp: "10.88.1.5",
				operationName: "导出数据集",
				httpMethod: "GET",
				requestUri: "/api/catalog/export",
				result: "FAILED",
				httpStatus: 403,
				affectedFeature: "数据资产",
				errorMessage: "ACCESS_DENIED: 无权访问",
			},
		],
	});
	const blob = new Blob(["id,result\n101,FAILED\n"], { type: "text/csv" });
	mocks.apiGet.mockResolvedValue(blob);

	const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);
	const createObjectUrlSpy = vi.fn(() => "blob:http://localhost/audit-logs.csv");
	const revokeObjectUrlSpy = vi.fn();
	const originalCreateObjectURL = URL.createObjectURL;
	const originalRevokeObjectURL = URL.revokeObjectURL;
	URL.createObjectURL = createObjectUrlSpy;
	URL.revokeObjectURL = revokeObjectUrlSpy;
	const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});

	try {
		await act(async () => {
			root.render(<OpsStructuredAuditLogPanel />);
		});
		await flush();

		expect(container.textContent).toContain("运维故障摘要模式");
		expect(container.textContent).toContain("导出数据集");
		expect(container.textContent).not.toContain("仅看错误日志");

		const targetIpInput = container.querySelector('input[placeholder="目标IP筛选"]') as HTMLInputElement;
		const featureInput = container.querySelector('input[placeholder="受影响功能筛选"]') as HTMLInputElement;
		expect(targetIpInput).toBeTruthy();
		expect(featureInput).toBeTruthy();

		await act(async () => {
			const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			setter?.call(targetIpInput, "10.88.1.5");
			targetIpInput.dispatchEvent(new Event("input", { bubbles: true }));
			setter?.call(featureInput, "数据资产");
			featureInput.dispatchEvent(new Event("input", { bubbles: true }));
		});
		await flush();

		const exportBtn = Array.from(container.querySelectorAll("button")).find((btn) =>
			btn.textContent?.includes("导出 CSV"),
		);
		expect(exportBtn).toBeTruthy();

		await act(async () => {
			exportBtn!.click();
		});
		await flush();

		expect(openSpy).not.toHaveBeenCalled();
		expect(mocks.apiGet).toHaveBeenCalledWith(
			expect.objectContaining({
				url: "/security/audit-logs/export",
				responseType: "blob",
				headers: { Accept: "text/csv" },
				params: expect.objectContaining({
					targetIp: "10.88.1.5",
					affectedFeature: "数据资产",
				}),
			}),
		);
		expect(createObjectUrlSpy).toHaveBeenCalledWith(blob);
		expect(clickSpy).toHaveBeenCalledTimes(1);
		expect(revokeObjectUrlSpy).toHaveBeenCalledWith("blob:http://localhost/audit-logs.csv");
	} finally {
		openSpy.mockRestore();
		clickSpy.mockRestore();
		URL.createObjectURL = originalCreateObjectURL;
		URL.revokeObjectURL = originalRevokeObjectURL;
	}
});
