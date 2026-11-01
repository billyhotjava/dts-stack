// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const download = vi.hoisted(() => vi.fn());
vi.mock("@/api/modelSpecImportApi", () => ({ downloadModelImportOfflineKit: download }));
vi.mock("./ReverseImportCheckerDownload", () => ({
	ReverseImportCheckerDownload: ({ planId }: { planId: string }) => (
		<output data-testid="checker-scope">{planId}</output>
	),
}));
import { ReverseImportOfflineKit } from "./ReverseImportOfflineKit";
let host: HTMLDivElement;
let root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
	download.mockReset().mockResolvedValue(new Blob(["kit"]));
	URL.createObjectURL = vi.fn(() => "blob:offline-kit");
	URL.revokeObjectURL = vi.fn();
	vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => undefined);
});
afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
	vi.restoreAllMocks();
});
async function show(id: string, name: string) {
	await act(async () =>
		root.render(<ReverseImportOfflineKit canMaintain initialPlanId={id} plans={[{ id, name, code: id }]} />),
	);
}
it("labels the offline kit's scope as a department public layer", async () => {
	await show("planning", "规划部公共层");
	expect(host.textContent).toContain("部门公共层");
	expect(host.querySelector('select[aria-label="离线开发包部门公共层"]')).not.toBeNull();
});
it("replaces a stale local choice when the available department context changes", async () => {
	await show("planning", "规划部公共层");
	await show("finance", "财务部公共层");
	expect(host.querySelector('[data-testid="checker-scope"]')?.textContent).toBe("finance");
	const button = Array.from(host.querySelectorAll("button")).find((b) => b.textContent?.includes("下载离线开发包"));
	await act(async () => button!.click());
	expect(download).toHaveBeenCalledWith("finance");
});
