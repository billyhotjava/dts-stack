import {
	previewModelSpecImportReset,
	resetModelSpecImport,
	type ModelSpecImportResetPreview,
} from "@/api/modelSpecImportApi";

export type ArchivedImportRecovery = { scope: ModelSpecImportResetPreview; blockers: string[] };
export function resetBlockerText(blocker: ModelSpecImportResetPreview["blockers"][number]): string {
	if (blocker.code === "MODEL_IMPORT_RESET_RUNNING") return "相关任务正在运行或等待派发，请先停止或等待结束。";
	if (blocker.code === "MODEL_IMPORT_RESET_EXTERNAL_REFERENCE") return "待删除模型仍被范围外的模型引用，请先解除引用。";
	return blocker.detail || "当前导入范围不可删除，请刷新后重试。";
}
export async function prepareArchivedImportRecovery(
	planId: string,
	projectKey: string,
): Promise<ArchivedImportRecovery> {
	const scope = await previewModelSpecImportReset(planId, projectKey);
	if (!scope.items.length) throw new Error("当前没有需要删除后重新导入的模型。");
	return { scope, blockers: scope.blockers.map(resetBlockerText) };
}
export async function executeArchivedImportRecovery(
	planId: string,
	projectKey: string,
	scopeChecksum: string,
	operationId: string,
) {
	const prepared = await prepareArchivedImportRecovery(planId, projectKey);
	if (prepared.scope.scopeChecksum !== scopeChecksum) throw new Error("删除范围已发生变化，请重新检查并确认。");
	if (prepared.blockers.length) throw new Error(prepared.blockers.join("；"));
	return resetModelSpecImport(
		{ planId, projectKey, scopeChecksum, reason: "删除现有导入模型及关联记录，保留数仓物理表和数据" },
		`import-recovery:${operationId}:reset`,
	);
}
