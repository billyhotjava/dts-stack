import { useMemo, useState } from "react";
import { collectCurrentWarehousePlanSources } from "@/api/services/modelingImportContextService";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import type { Dispatch, SetStateAction } from "react";
import type { ModelWorkbenchContext } from "./services/modelWorkbenchService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

// 只是来源列表没读到：模型本身已完整打开，不能因此退回简化的编辑内容。
export const SOURCE_CONTEXT_FAILURE = "该模型所属规划的来源列表读取失败，来源下拉暂时为空，刷新后可重试。";
export const sourceContextFailure = (error: unknown) => {
	const failure = normalizeModelingRequestFailure(error, SOURCE_CONTEXT_FAILURE);
	return failure.kind === "permission" ? failure : { ...failure, message: SOURCE_CONTEXT_FAILURE };
};

type ModelSourceContext = Pick<ModelWorkbenchContext, "planId" | "sources">;

export const loadModelSourceContext = async (planId: string | null, context: ModelWorkbenchContext | null) =>
	planId && planId !== context?.planId
		? { planId, sources: await collectCurrentWarehousePlanSources(planId) }
		: null;

export function useModelSourceContext(
	context: ModelWorkbenchContext | null,
	draftPlanId: string,
	setContext: Dispatch<SetStateAction<ModelWorkbenchContext | null>>,
) {
	const [modelSourceContext, setModelSourceContext] = useState<ModelSourceContext | null>(null);
	const editorContext = useMemo(
		() =>
			context && draftPlanId && draftPlanId !== context.planId
				? {
						...context,
						planId: draftPlanId,
						sources: modelSourceContext?.planId === draftPlanId ? modelSourceContext.sources : [],
					}
				: context,
		[context, draftPlanId, modelSourceContext],
	);
	const setEditorSources = (sources: WarehousePlanSourceBindingView[], planId: string) => {
		const sourcePlanId = planId || draftPlanId || context?.planId || "";
		if (context && (sourcePlanId === context.planId || (!context.planId && !draftPlanId))) {
			setContext((current) => current ? { ...current, planId: sourcePlanId, sources } : current);
		} else setModelSourceContext({ planId: sourcePlanId, sources });
	};
	return { editorContext, setEditorSources, setModelSourceContext };
}
