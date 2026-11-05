// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import { listWarehousePlans, type WarehousePlanHeader } from "@/api/warehousePlanApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { useModelPlanDepartments } from "./useModelPlanDepartments";

vi.mock("@/api/modelingAccessApi", () => ({ getModelingAuthorization: vi.fn() }));
vi.mock("@/api/warehousePlanApi", () => ({ listWarehousePlans: vi.fn() }));

let root: Root;
let container: HTMLDivElement;

function Probe({ models }: { models: readonly ModelSpecView[] }) {
	const departments = useModelPlanDepartments(models);
	return <output>{Array.from(departments.values()).map((entry) => entry.departmentName).join(",")}</output>;
}

beforeEach(() => {
	vi.resetAllMocks();
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});

afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

it("refreshes visible plans and department names when the catalog refreshes", async () => {
	const firstModels = [{ id: "model-a" }] as ModelSpecView[];
	const firstPlan = { id: "plan-a", name: "部门公共层", ownerDepartmentId: "dept-a" } as WarehousePlanHeader;
	const nextPlan = { id: "plan-b", name: "部门公共层", ownerDepartmentId: "dept-b" } as WarehousePlanHeader;
	vi.mocked(listWarehousePlans).mockResolvedValueOnce([firstPlan]).mockResolvedValueOnce([firstPlan, nextPlan]);
	vi.mocked(getModelingAuthorization)
		.mockResolvedValueOnce({
			canModel: true,
			canSelectDepartment: true,
			departmentCode: "",
			departments: [{ code: "dept-a", name: "规划部" }],
		})
		.mockResolvedValueOnce({
			canModel: true,
			canSelectDepartment: true,
			departmentCode: "",
			departments: [{ code: "dept-a", name: "规划部（新名称）" }, { code: "dept-b", name: "信息部" }],
		});

	await act(async () => root.render(<Probe models={firstModels} />));
	expect(container.textContent).toBe("规划部");
	await act(async () => root.render(<Probe models={firstModels} />));
	expect(listWarehousePlans).toHaveBeenCalledTimes(1);
	expect(getModelingAuthorization).toHaveBeenCalledTimes(1);

	await act(async () => root.render(<Probe models={[...firstModels, { ...firstModels[0], id: "model-b" }]} />));
	expect(container.textContent).toBe("规划部（新名称）,信息部");
	expect(listWarehousePlans).toHaveBeenCalledTimes(2);
	expect(getModelingAuthorization).toHaveBeenCalledTimes(2);
});
