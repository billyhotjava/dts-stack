import { compileModelLifecycle, getModelLifecycle, getModelSpec } from "@/api/modelSpecApi";
import type { CanonicalModelSpecView, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { normalizeModelingRequestFailure } from "./planningProjectionService";

const COMPILE_CONCURRENCY = 5;

const canonical = (model: ModelSpecView): model is CanonicalModelSpecView =>
	model.compatibilityMode === "CANONICAL" && model.contractVersion === 2;

/** Compile selected models plus planner-required upstream models before candidate creation. */
export async function compileSelectedModels(
	models: CanonicalModelSpecView[],
	modelSpecIds = models.map((model) => model.id),
) {
	const known = new Map(models.map((model) => [model.id, model]));
	const plannedIds = Array.from(new Set(modelSpecIds));
	for (let offset = 0; offset < plannedIds.length; offset += COMPILE_CONCURRENCY) {
		const results = await Promise.allSettled(
			plannedIds.slice(offset, offset + COMPILE_CONCURRENCY).map(async (modelSpecId) => {
				let model: ModelSpecView | undefined = known.get(modelSpecId);
				try {
					model = model || (await getModelSpec(modelSpecId));
					if (!canonical(model)) throw new Error("构建计划包含不可编译的历史模型，请刷新计划后重试。");
					const lifecycle = await getModelLifecycle(model.id);
					if (!lifecycle.implementation) throw new Error("尚未保存可编译的加工配置，请先保存加工配置后重试。");
					await compileModelLifecycle(model, lifecycle.implementation, crypto.randomUUID());
				} catch (error) {
					const response = (error as { response?: { status?: number } } | null)?.response;
					const conflict = response?.status === 409 ? "模型配置或构建状态发生并发冲突，请刷新后重试。" : "";
					const failure = normalizeModelingRequestFailure(error, conflict || "编译请求失败，请稍后重试。");
					throw new Error(`模型“${model?.name || modelSpecId}”编译失败：${failure.message}`);
				}
			}),
		);
		const failures = results.flatMap((result) => (result.status === "rejected" ? [String(result.reason.message)] : []));
		if (failures.length) throw new Error(failures.join("；"));
	}
}
