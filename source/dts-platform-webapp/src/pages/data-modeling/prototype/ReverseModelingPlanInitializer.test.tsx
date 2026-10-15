// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	authorization: {} as Record<string, unknown>,
	initialize: vi.fn(),
	selectDepartment: vi.fn(),
}));
vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: () => mocks.authorization }));
vi.mock("@/api/modelSpecApi", () => ({ initializeModelSpecCreationContext: mocks.initialize }));
vi.mock("@/api/modelingAccessApi", () => ({
	selectedModelingDepartment: () => undefined,
	selectModelingDepartment: mocks.selectDepartment,
}));

import { ReverseModelingPlanInitializer } from "./ReverseModelingPlanInitializer";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
window.matchMedia = ((media: string) => ({
	matches: false,
	media,
	addListener() {},
	removeListener() {},
	addEventListener() {},
	removeEventListener() {},
})) as unknown as typeof window.matchMedia;

let container: HTMLDivElement;
let root: Root;

const button = (text: string) =>
	Array.from(container.querySelectorAll("button")).find((item) =>
		item.textContent?.includes(text),
	) as HTMLButtonElement;

beforeEach(() => {
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	mocks.initialize.mockReset();
	mocks.selectDepartment.mockReset();
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("ReverseModelingPlanInitializer", () => {
	it("creates the user's department public layer and hands the plan back to reverse import", async () => {
		mocks.authorization = {
			isPending: false,
			isError: false,
			data: {
				canModel: true,
				canSelectDepartment: false,
				departmentCode: "1104",
				departments: [{ code: "1104", name: "信息部" }],
			},
		};
		mocks.initialize.mockResolvedValue({ planId: "plan-1104", departmentCode: "1104", writable: true });
		const onInitialized = vi.fn();
		const onOpenWorkbench = vi.fn();
		await act(async () =>
			root.render(<ReverseModelingPlanInitializer onInitialized={onInitialized} onOpenWorkbench={onOpenWorkbench} />),
		);

		expect(container.textContent).toContain("「信息部」尚未建立部门公共层");
		expect(container.textContent).not.toContain("尚未初始化模型导入环境");
		await act(async () => button("创建部门公共层").click());

		expect(mocks.initialize).toHaveBeenCalledWith("1104");
		expect(onInitialized).toHaveBeenCalledWith("plan-1104");
		await act(async () => button("前往模型工作台").click());
		expect(onOpenWorkbench).toHaveBeenCalled();
	});

	it("lets an institute modeler choose the department before creating its public layer", async () => {
		mocks.authorization = {
			isPending: false,
			isError: false,
			data: {
				canModel: true,
				canSelectDepartment: true,
				departmentCode: "",
				departments: [
					{ code: "1101", name: "财务部" },
					{ code: "1104", name: "信息部" },
				],
			},
		};
		mocks.initialize.mockResolvedValue({ planId: "plan-1104", departmentCode: "1104", writable: true });
		const onInitialized = vi.fn();
		await act(async () =>
			root.render(<ReverseModelingPlanInitializer onInitialized={onInitialized} onOpenWorkbench={vi.fn()} />),
		);

		expect(button("创建部门公共层").disabled).toBe(true);
		const select = container.querySelector('select[aria-label="逆向导入所属部门"]') as HTMLSelectElement;
		await act(async () => {
			select.value = "1104";
			select.dispatchEvent(new Event("change", { bubbles: true }));
		});
		await act(async () => button("创建部门公共层").click());

		expect(mocks.initialize).toHaveBeenCalledWith("1104");
		expect(mocks.selectDepartment).toHaveBeenCalledWith("1104");
		expect(onInitialized).toHaveBeenCalledWith("plan-1104");
	});

	it("explains a read-only department public layer instead of selecting it", async () => {
		mocks.authorization = {
			isPending: false,
			isError: false,
			data: { canModel: true, canSelectDepartment: false, departmentCode: "1104", departments: [] },
		};
		mocks.initialize.mockResolvedValue({ planId: "plan-1104", departmentCode: "1104", writable: false });
		const onInitialized = vi.fn();
		await act(async () =>
			root.render(<ReverseModelingPlanInitializer onInitialized={onInitialized} onOpenWorkbench={vi.fn()} />),
		);
		await act(async () => button("创建部门公共层").click());

		expect(onInitialized).not.toHaveBeenCalled();
		expect(container.querySelector('[role="alert"]')?.textContent).toContain("不可写");
	});

	it("tells users without a modeling role why nothing can be created", async () => {
		mocks.authorization = { isPending: false, isError: false, data: { canModel: false, departments: [] } };
		await act(async () =>
			root.render(<ReverseModelingPlanInitializer onInitialized={vi.fn()} onOpenWorkbench={vi.fn()} />),
		);
		expect(container.textContent).toContain("没有建模权限");
		expect(container.querySelector("button")).toBeNull();
	});
});
