// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	listPlanningCatalogDomains: vi.fn(),
	createPlanningCatalogDomain: vi.fn(),
	updatePlanningCatalogDomain: vi.fn(),
}));

vi.mock("./services/planningCatalogDomainService", () => ({
	listPlanningCatalogDomains: mocks.listPlanningCatalogDomains,
	createPlanningCatalogDomain: mocks.createPlanningCatalogDomain,
	updatePlanningCatalogDomain: mocks.updatePlanningCatalogDomain,
	deletePlanningCatalogDomain: vi.fn(),
}));
import { CatalogDomainForm } from "./PlanningCatalogEditors";

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.clearAllMocks();
});

describe("CatalogDomainForm global architecture context", () => {
	it("loads all active data domains directly and keeps the optional parent selector editable", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "category-1", code: "FIN", name: "财务", parentId: null },
			{ id: "category-2", code: "RND", name: "研发", parentId: null },
			{ id: "domain-1", code: "BUDGET", name: "预算域", parentId: "category-1" },
		]);

		await act(async () =>
			root.render(<CatalogDomainForm canMaintain initial={null} onDone={vi.fn()} view="domains" />),
		);
		await act(async () => undefined);

		const selector = container.querySelector("select") as HTMLSelectElement;
		expect(selector).not.toBeNull();
		expect(selector.disabled).toBe(false);
		expect([...selector.options].map((option) => option.value)).toEqual(["", "category-1", "category-2", "domain-1"]);
		expect(selector.value).toBe("");
		expect(container.textContent).not.toContain("建模策略");
	});

	it("defaults to top-level data domain without requiring a parent when one domain exists", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "category-1", code: "FIN", name: "财务", parentId: null },
		]);

		await act(async () =>
			root.render(<CatalogDomainForm canMaintain initial={null} onDone={vi.fn()} view="domains" />),
		);
		await act(async () => undefined);

		const selector = container.querySelector("select") as HTMLSelectElement;
		expect(selector.value).toBe("");
		expect(container.textContent).toContain("上级数据域（可选）");
	});

	it("fills in a missing code by updating the original domain", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([
			{ id: "parent-id", code: "S10", name: "研究所业务", parentId: null },
		]);
		const onDone = vi.fn().mockResolvedValue(undefined);
		await act(async () =>
			root.render(
				<CatalogDomainForm
					canMaintain
					initial={{ id: "equipment-id", code: "", name: "设备域", parentId: "parent-id" }}
					onDone={onDone}
					view="domains"
				/>,
			),
		);
		const [code, name] = container.querySelectorAll("input");
		expect(name.value).toBe("设备域");
		expect(code.disabled).toBe(false);
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(code, " EQP ");
			code.dispatchEvent(new Event("input", { bubbles: true }));
		});
		const save = [...container.querySelectorAll("button")].find((button) => button.textContent === "保存数据域");
		expect(save).toBeDefined();
		await act(async () => save?.click());
		expect(mocks.updatePlanningCatalogDomain).toHaveBeenCalledWith(
			"equipment-id",
			expect.objectContaining({ code: "EQP", name: "设备域", parentId: "parent-id" }),
			{ fillMissingCode: true },
		);
		expect(mocks.createPlanningCatalogDomain).not.toHaveBeenCalled();
	});

	it("keeps the entered code and reports a conflict without closing the editor", async () => {
		mocks.listPlanningCatalogDomains.mockResolvedValue([]);
		mocks.updatePlanningCatalogDomain.mockRejectedValueOnce({
			response: { status: 409, data: { code: "CATALOG_DOMAIN_CODE_CONFLICT" } },
		});
		const onDone = vi.fn();
		await act(async () =>
			root.render(
				<CatalogDomainForm canMaintain initial={{ id: "equipment-id", code: "", name: "设备域" }} onDone={onDone} />,
			),
		);
		const code = container.querySelector("input")!;
		await act(async () => {
			Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(code, "FINANCE");
			code.dispatchEvent(new Event("input", { bubbles: true }));
		});
		const save = [...container.querySelectorAll("button")].find((button) => button.textContent === "保存数据域");
		await act(async () => save?.click());

		expect(container.querySelector('[role="alert"]')?.textContent).toContain("数据域编码已存在");
		expect(code.value).toBe("FINANCE");
		expect(onDone).not.toHaveBeenCalled();
		expect(mocks.createPlanningCatalogDomain).not.toHaveBeenCalled();
	});
});
