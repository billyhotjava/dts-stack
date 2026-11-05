import { useEffect, useState } from "react";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import { listWarehousePlans } from "@/api/warehousePlanApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

/** 模型所属规划对应的部门。各部门的公共层同名（“部门公共层”），列表里只能靠部门区分。 */
export type ModelPlanDepartment = {
	planId: string;
	planName: string;
	departmentCode: string;
	departmentName: string;
};

const DEPARTMENT_PUBLIC_LAYER = "部门公共层";

/** 筛选项文字：部门公共层只显示部门名；其他规划带上规划名。 */
export const planDepartmentOptionLabel = (entry: ModelPlanDepartment) =>
	!entry.planName || entry.planName === DEPARTMENT_PUBLIC_LAYER
		? entry.departmentName
		: `${entry.departmentName} · ${entry.planName}`;

/**
 * 读取当前账号可见的数仓规划及其部门名称。读取失败时返回空表，列表照常显示，只是不出“所属部门”。
 * 后端已按部门过滤规划：所级账号拿到全部部门，部门账号只拿到本部门。
 */
export function useModelPlanDepartments(models: readonly ModelSpecView[]): Map<string, ModelPlanDepartment> {
	const [departments, setDepartments] = useState<Map<string, ModelPlanDepartment>>(() => new Map());
	// biome-ignore lint/correctness/useExhaustiveDependencies: a catalog refresh replaces models and reloads departments.
	useEffect(() => {
		let active = true;
		void Promise.all([listWarehousePlans(), getModelingAuthorization().catch(() => null)])
			.then(([plans, authorization]) => {
				if (!active) return;
				const names = new Map((authorization?.departments || []).map((item) => [item.code, item.name]));
				setDepartments(
					new Map(
						(Array.isArray(plans) ? plans : []).map((plan) => {
							const code = plan.ownerDepartmentId || "";
							return [
								plan.id,
								{
									planId: plan.id,
									planName: plan.name,
									departmentCode: code,
									departmentName: names.get(code) || (code ? `部门 ${code}` : "未知部门"),
								},
							];
						}),
					),
				);
			})
			.catch(() => {
				// 只影响“所属部门”的显示，不影响模型列表本身。
			});
		return () => {
			active = false;
		};
	}, [models]);
	return departments;
}
