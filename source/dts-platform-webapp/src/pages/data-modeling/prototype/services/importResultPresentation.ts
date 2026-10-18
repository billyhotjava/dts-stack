import type { ModelSpecImportApplyResult } from "@/api/modelSpecImportApi";

export const canUndoImportItem = (status: string) => status === "CREATED" || status === "UPDATED";
export function importResultPresentation(result: ModelSpecImportApplyResult) {
	const summary = result.overallRun?.summary || result.summary;
	const items = result.overallRun?.items || result.items;
	const unchanged = result.status === "SUCCESS" && summary.selected > 0 && summary.skipped === summary.selected;
	const title =
		result.status === "RUNNING"
			? `导入正在执行（已处理 ${Math.max(0, summary.selected - summary.pending)} / ${summary.selected}）`
			: unchanged
				? "导入完成：模型内容一致，无需重复导入"
				: result.status === "SUCCESS"
					? "模型导入完成"
					: "模型导入未完成，请处理失败或阻断项";
	return {
		title,
		description: unchanged ? "本次保留已有模型，不会重新构建或写入数据。若模型已删除，请检查下方重新导入条件。" : "",
		canOpenWorkbench: items.some((item) => item.modelSpecId && ["CREATED", "UPDATED", "SKIPPED"].includes(item.status)),
	};
}
