// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const apiMocks = vi.hoisted(() => ({ getDomainTree: vi.fn() }));
vi.mock("@/api/platformApi", () => ({ getDomainTree: apiMocks.getDomainTree }));

import { notifyCatalogDomainsChanged } from "@/api/catalogDomainEvents";
import { useCatalogDomainOptions } from "./useCatalogDomainOptions";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Probe() {
	const { options, loading } = useCatalogDomainOptions();
	return <output>{loading ? "loading" : options.map((option) => option.label).join("|") || "暂无可用数据域"}</output>;
}

const flush = async () => {
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 0));
	});
};

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	apiMocks.getDomainTree.mockReset();
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("useCatalogDomainOptions", () => {
	it("refreshes mounted selectors after a data domain is created, without a page reload", async () => {
		apiMocks.getDomainTree.mockResolvedValueOnce([{ id: "biz", name: "设备业务", children: [] }]);
		await act(async () => root.render(<Probe />));
		await flush();
		expect(container.textContent).toBe("设备业务");

		apiMocks.getDomainTree.mockResolvedValueOnce([
			{ id: "biz", name: "设备业务", children: [{ id: "eqp", name: "设备采购(EQP)" }] },
		]);
		await act(async () => notifyCatalogDomainsChanged());
		await flush();
		expect(container.textContent).toBe("设备业务|设备业务 / 设备采购(EQP)");
	});

	it("revalidates the session cache when a selector mounts again", async () => {
		apiMocks.getDomainTree.mockResolvedValue([{ id: "a", name: "旧数据域" }]);
		await act(async () => root.render(<Probe />));
		await flush();
		await act(async () => root.render(<div />));

		apiMocks.getDomainTree.mockResolvedValue([
			{ id: "a", name: "旧数据域" },
			{ id: "b", name: "新数据域" },
		]);
		await act(async () => root.render(<Probe />));
		// The cached tree is shown at once, then replaced by the server's current tree.
		expect(container.textContent).toContain("旧数据域");
		await flush();
		expect(container.textContent).toBe("旧数据域|新数据域");
	});
});
