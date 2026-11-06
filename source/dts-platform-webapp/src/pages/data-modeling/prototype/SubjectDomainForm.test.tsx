// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";

const mocks = vi.hoisted(() => ({
	create: vi.fn(),
	update: vi.fn(),
	marts: vi.fn(),
}));
vi.mock("@/api/apiClient", () => ({ default: {} }));
vi.mock("@/api/dataMartApi", () => ({
	listDataMarts: mocks.marts,
	createDataMart: vi.fn(),
	updateDataMart: vi.fn(),
	confirmDataMart: vi.fn(),
	retireDataMart: vi.fn(),
}));
vi.mock("@/api/subjectDomainApi", () => ({
	createSubjectDomain: mocks.create,
	updateSubjectDomain: mocks.update,
	confirmSubjectDomain: vi.fn(),
	retireSubjectDomain: vi.fn(),
}));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (_error: unknown, fallback: string) => ({ message: fallback }),
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({ children, disabled, onClick }: any) => (
		<button disabled={disabled} onClick={onClick}>
			{children}
		</button>
	),
}));
import { SubjectDomainForm } from "./PlanningEditors";

let container: HTMLDivElement;
let root: Root;
const fixture: SubjectDomainView = {
	id: "subject-1",
	code: "RISK_DOMAIN",
	name: "风险域",
	purpose: "风险分析",
	martId: "mart-1",
	status: "DRAFT",
	revision: 1,
	checksum: "a".repeat(64),
	createdAt: "2026-10-10T00:00:00Z",
	updatedAt: "2026-10-10T00:00:00Z",
};
async function render(initial: SubjectDomainView | null = null, canMaintain = true) {
	const onDone = vi.fn().mockResolvedValue(undefined);
	await act(async () => root.render(<SubjectDomainForm initial={initial} canMaintain={canMaintain} onDone={onDone} />));
	return onDone;
}
function input(label: string): HTMLInputElement | HTMLTextAreaElement {
	const parent = [...container.querySelectorAll("label")].find(
		(el) => el.querySelector("span")?.textContent === label,
	)!;
	return parent.querySelector("input,textarea")!;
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
		/保存主题域|新建主题域/.test(el.textContent || ""),
	)!;
	await act(async () => button.click());
}
async function fill(code: string) {
	await type("主题域编码", code);
	await type("主题域名称", "风险域");
	await type("用途说明", "风险分析");
}
beforeEach(() => {
	(globalThis as any).IS_REACT_ACT_ENVIRONMENT = true;
	vi.clearAllMocks();
	mocks.marts.mockResolvedValue([{ id: "mart-1", code: "RISK_MART", name: "风险集市", status: "CURRENT" }]);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

describe("subject domain code validation (S10DC-126)", () => {
	it.each([
		["risk_domain", "RISK_DOMAIN"],
		["Project_domain_v_1", "PROJECT_DOMAIN_V_1"],
		[" risk_domain_v1_0 ", "RISK_DOMAIN_V1_0"],
	])("normalizes %s before creating", async (code, expected) => {
		const onDone = await render();
		await fill(code);
		await save();
		expect(mocks.create).toHaveBeenCalledWith(
			expect.objectContaining({ code: expected, name: "风险域", purpose: "风险分析", martId: "mart-1" }),
		);
		expect(onDone).toHaveBeenCalledWith("主题域已创建");
		expect(container.textContent).toContain("小写字母保存时转为大写");
	});
	it.each(["RISK_DOMAIN_V1.0", "风险域", "1RISK", "RISK DOMAIN", "A", "A".repeat(65)])(
		"rejects invalid code %s before sending a request",
		async (code) => {
			await render();
			await fill(code);
			await save();
			expect(mocks.create).not.toHaveBeenCalled();
			expect(container.querySelector('[role="alert"]')?.textContent).toContain("2-64");
			expect(document.activeElement).toBe(input("主题域编码"));
			expect(input("主题域编码").value).toBe(code);
		},
	);
	it.each(["AB", "A".repeat(64)])("accepts valid boundary %s", async (code) => {
		await render();
		await fill(code);
		await save();
		expect(mocks.create).toHaveBeenCalledWith(expect.objectContaining({ code }));
	});
	it("keeps the existing immutable code out of update requests", async () => {
		const onDone = await render(fixture);
		expect(input("主题域编码").disabled).toBe(true);
		await type("主题域名称", "风险分析域");
		await save();
		expect(mocks.update).toHaveBeenCalledWith(fixture, {
			name: "风险分析域",
			purpose: fixture.purpose,
			martId: fixture.martId,
		});
		expect(mocks.create).not.toHaveBeenCalled();
		expect(onDone).toHaveBeenCalledWith("主题域已更新");
	});
	it("keeps permission-denied forms read-only", async () => {
		await render(null, false);
		expect(input("主题域编码").disabled).toBe(true);
		await save();
		expect(mocks.create).not.toHaveBeenCalled();
	});
	it("creates a subject domain without an optional purpose", async () => {
		const onDone = await render();
		await type("主题域编码", "risk_domain");
		await type("主题域名称", "风险域");
		await save();
		expect(mocks.create).toHaveBeenCalledWith(expect.objectContaining({
			code: "RISK_DOMAIN", name: "风险域", purpose: undefined, martId: "mart-1",
		}));
		expect(container.querySelector('[role="alert"]')).toBeNull();
		expect(onDone).toHaveBeenCalledWith("主题域已创建");
	});
	it("allows an existing purpose to be cleared", async () => {
		const onDone = await render(fixture);
		await type("用途说明", "   ");
		await save();
		expect(mocks.update).toHaveBeenCalledWith(fixture, {
			name: fixture.name, purpose: undefined, martId: fixture.martId,
		});
		expect(onDone).toHaveBeenCalledWith("主题域已更新");
	});
});
