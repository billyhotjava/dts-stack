// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";

const mocks = vi.hoisted(() => ({
	create: vi.fn(),
	update: vi.fn(),
	confirm: vi.fn(),
	retire: vi.fn(),
	categories: vi.fn(),
	confirmDialog: vi.fn(),
}));
vi.mock("@/utils/confirmDialog", () => ({ confirmDialog: mocks.confirmDialog }));
vi.mock("@/api/apiClient", () => ({ default: {} }));
vi.mock("@/api/dataMartApi", () => ({
	createDataMart: mocks.create,
	updateDataMart: mocks.update,
	confirmDataMart: mocks.confirm,
	retireDataMart: mocks.retire,
	listDataMarts: vi.fn(),
}));
vi.mock("./services/planningCatalogDomainService", () => ({ listPlanningCatalogDomains: mocks.categories }));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (error: any, fallback: string) => ({
		message: fallback,
		code: error.response?.data?.errorCode,
	}),
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ children, disabled, onClick }: any) => (
		<button disabled={disabled} onClick={onClick}>
			{children}
		</button>
	),
}));
import { DataMartForm } from "./PlanningEditors";
let container: HTMLDivElement;
let root: Root;
const fixture: DataMartView = {
	id: "mart-1",
	code: "RISK_MART",
	name: "风险集市",
	purpose: "风险分析",
	ownerId: "owner-1",
	businessCategoryIds: ["category-1"],
	status: "CURRENT",
	revision: 2,
	checksum: "a".repeat(64),
	usageCount: 0,
	createdAt: "2026-10-10T00:00:00Z",
	updatedAt: "2026-10-10T00:00:00Z",
};
const flush = async () => {
	await act(async () => {
		await Promise.resolve();
	});
};
async function render(initial: DataMartView | null, canMaintain = true) {
	const onDone = vi.fn().mockResolvedValue(undefined);
	await act(async () =>
		root.render(<DataMartForm initial={initial} canMaintain={canMaintain} ownerId="owner-1" onDone={onDone} />),
	);
	await flush();
	return onDone;
}
function input(label: string): HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement {
	const parent = [...container.querySelectorAll("label")].find(
		(el) => el.querySelector("span")?.textContent === label,
	)!;
	return parent.querySelector("input,textarea,select")!;
}
async function type(label: string, value: string) {
	const element = input(label);
	const prototype = element.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
	await act(async () => {
		Object.getOwnPropertyDescriptor(prototype, "value")!.set!.call(element, value);
		element.dispatchEvent(new Event("input", { bubbles: true }));
	});
}
async function save() {
	const button = [...container.querySelectorAll("button")].find((el) =>
		/保存数据集市|新建数据集市/.test(el.textContent || ""),
	)!;
	await act(async () => button.click());
	await flush();
}
async function fillNew(code: string) {
	await type("英文缩写", code);
	await type("中文名称", "风险集市");
	await type("用途说明", "风险分析");
}
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	mocks.categories.mockResolvedValue([{ id: "category-1", code: "RISK", name: "风险管理", parentId: null }]);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
describe("data mart lifecycle and code validation", () => {
	it("publishes a draft only after the system confirm dialog is accepted", async () => {
		const initial = { ...fixture, status: "DRAFT" as const };
		const onDone = await render(initial);
		const publish = [...container.querySelectorAll("button")].find((el) => el.textContent === "确认发布")!;
		mocks.confirmDialog.mockResolvedValueOnce(false);
		await act(async () => publish.click());
		await flush();
		expect(mocks.confirm).not.toHaveBeenCalled();
		mocks.confirmDialog.mockResolvedValueOnce(true);
		await act(async () => publish.click());
		await flush();
		expect(mocks.confirmDialog).toHaveBeenLastCalledWith(expect.objectContaining({ title: "确认发布数据集市" }));
		expect(mocks.confirm).toHaveBeenCalledWith(initial);
		expect(onDone).toHaveBeenCalledWith("数据集市已确认发布");
	});
	it("shows retired data marts as read-only and never sends a save request", async () => {
		await render({ ...fixture, status: "RETIRED" });
		expect(container.textContent).toContain("已退役的数据集市仅供查看");
		for (const label of ["英文缩写", "中文名称", "关联数据域", "用途说明"]) expect(input(label).disabled).toBe(true);
		await save();
		expect(mocks.update).not.toHaveBeenCalled();
		expect(mocks.create).not.toHaveBeenCalled();
	});
	it.each(["DRAFT", "CURRENT"] as const)("still updates %s data marts", async (status) => {
		const initial = { ...fixture, status };
		const onDone = await render(initial);
		await type("中文名称", "风险分析集市");
		await save();
		expect(mocks.update).toHaveBeenCalledWith(initial, {
			name: "风险分析集市",
			purpose: fixture.purpose,
			ownerId: fixture.ownerId,
			businessCategoryIds: fixture.businessCategoryIds,
		});
		expect(onDone).toHaveBeenCalledWith("数据集市已更新");
	});
	it.each(["RISK_MART_V1.0", "风险集市", "1RISK", "RISK MART", "A", "A".repeat(65)])(
		"rejects invalid code %s before submitting",
		async (code) => {
			await render(null);
			await fillNew(code);
			await save();
			expect(mocks.create).not.toHaveBeenCalled();
			expect(container.querySelector('[role="alert"]')?.textContent).toContain("2-64");
			expect(document.activeElement).toBe(input("英文缩写"));
		},
	);
	it("normalizes lowercase codes without silently replacing punctuation", async () => {
		const onDone = await render(null);
		await fillNew(" risk_mart_v1_0 ");
		await save();
		expect(mocks.create).toHaveBeenCalledWith(
			expect.objectContaining({
				code: "RISK_MART_V1_0",
				name: "风险集市",
				purpose: "风险分析",
				ownerId: "owner-1",
				businessCategoryIds: ["category-1"],
			}),
		);
		expect(onDone).toHaveBeenCalledWith("数据集市已创建");
	});
	it.each(["AB", "A".repeat(64)])("accepts valid code boundary %s", async (code) => {
		await render(null);
		await fillNew(code);
		await save();
		expect(mocks.create).toHaveBeenCalledWith(expect.objectContaining({ code }));
	});
	it("keeps permission-denied forms read-only", async () => {
		await render(fixture, false);
		expect(input("中文名称").disabled).toBe(true);
		await save();
		expect(mocks.update).not.toHaveBeenCalled();
	});
	it("locks an open form when the server reports retirement and preserves entered values", async () => {
		mocks.update.mockRejectedValueOnce({
			response: { status: 409, data: { errorCode: "DATA_MART_RETIRED_IMMUTABLE" } },
		});
		const onDone = await render(fixture);
		await type("中文名称", "保留未保存的名称");
		await save();
		expect(input("中文名称").value).toBe("保留未保存的名称");
		expect(input("中文名称").disabled).toBe(true);
		expect(container.textContent).toContain("已退役的数据集市仅供查看");
		expect(onDone).not.toHaveBeenCalled();
		await save();
		expect(mocks.update).toHaveBeenCalledTimes(1);
	});
});
