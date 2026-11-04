import {
	previewModelSpecImportReset,
	resetModelSpecImport,
	type ModelSpecImportResetPreview,
} from "@/api/modelSpecImportApi";
import { getReleaseCandidate, cancelReleaseCandidate, type ReleaseCandidate } from "@/api/modelSpecApi";

export type ArchivedImportRecovery = {
	scope: ModelSpecImportResetPreview;
	candidates: ReleaseCandidate[];
	/** Old passed-trial or published batches of these models that the reset marks as expired. */
	retiring: number;
	blockers: string[];
};
const cancellable = new Set(["DRAFT", "LOCKED", "BUILD_FAILED", "BUILT", "QUALITY_FAILED"]);
const busyLabels: Record<string, string> = {
	BUILDING: "还在构建中",
	QUALITY_RUNNING: "正在试算检查",
	QUALITY_PASSED: "已通过试算",
	REVIEW_PENDING: "正在等待审核",
	APPROVED: "已审核待发布",
	PUBLISHING: "正在发布",
	PARTIAL: "部分已发布",
	PUBLISHED: "已发布",
};
type ResetBlocker = ModelSpecImportResetPreview["blockers"][number];
/** Says which batch, schedule or model holds the archived model, so the user knows what to clear first. */
export function resetBlockerText(blocker: ResetBlocker): string {
	const batch = blocker.candidateId ? ` ${blocker.candidateId.slice(0, 8)}` : "";
	switch (blocker.code) {
		case "MODEL_IMPORT_RESET_PUBLISHED":
			return `${blocker.modelName}：发布批次${batch}还包含本次范围以外的模型，请先在模型工作台回滚该发布。`;
		case "MODEL_IMPORT_RESET_EXECUTION_BINDING":
			return `${blocker.modelName}：仍在调度计划中，请先回滚它的发布。`;
		case "MODEL_IMPORT_RESET_EXTERNAL_REFERENCE": {
			const referrer = /Referenced by model (.+?) \(/.exec(blocker.detail ?? "")?.[1];
			return `${blocker.modelName}：被本次范围以外的模型${referrer ? ` ${referrer} ` : ""}引用，请先删除该引用。`;
		}
		default:
			return `${blocker.modelName}：请先在模型工作台处理引用、发布或调度占用。`;
	}
}
export async function prepareArchivedImportRecovery(
	planId: string,
	projectKey: string,
): Promise<ArchivedImportRecovery> {
	const scope = await previewModelSpecImportReset(planId, projectKey);
	if (!scope.items.length || scope.items.some((item) => item.status !== "ARCHIVED")) {
		throw new Error("该批次包含仍在使用的模型，不能作为已删除模型重新导入。");
	}
	const ids = new Set(scope.items.map((item) => item.modelSpecId));
	const candidates: ReleaseCandidate[] = [];
	const blockers = new Set<string>();
	const seen = new Set<string>();
	for (const blocker of scope.blockers) {
		if (blocker.code !== "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE" || !blocker.candidateId) {
			blockers.add(resetBlockerText(blocker));
			continue;
		}
		if (seen.has(blocker.candidateId)) continue;
		seen.add(blocker.candidateId);
		const candidate = await getReleaseCandidate(planId, blocker.candidateId);
		if (
			candidate.planId !== planId ||
			!candidate.entries.length ||
			candidate.entries.some((entry) => !ids.has(entry.modelSpecId))
		) {
			blockers.add(`${blocker.modelName}：旧构建批次还包含其他模型，请先在模型工作台单独处理。`);
		} else if (!cancellable.has(candidate.status)) {
			const state = busyLabels[candidate.status] ?? `处于 ${candidate.status} 状态`;
			blockers.add(`${blocker.modelName}：旧批次${state}，请先在模型工作台处理。`);
		} else candidates.push(candidate);
	}
	const retiring = new Set((scope.retiredCandidates ?? []).map((item) => item.candidateId)).size;
	return { scope, candidates, retiring, blockers: [...blockers] };
}

export async function executeArchivedImportRecovery(
	planId: string,
	projectKey: string,
	scopeChecksum: string,
	operationId: string,
) {
	const prepared = await prepareArchivedImportRecovery(planId, projectKey);
	if (prepared.scope.scopeChecksum !== scopeChecksum) throw new Error("重新导入范围已发生变化，请重新检查并确认。");
	if (prepared.blockers.length) throw new Error(prepared.blockers.join("；"));
	const reason = "重新导入已删除模型，保留历史记录和已有数据表";
	for (const candidate of prepared.candidates) {
		await cancelReleaseCandidate(planId, candidate, `import-recovery:${operationId}:${candidate.id}`, reason);
	}
	const current = await previewModelSpecImportReset(planId, projectKey);
	if (current.scopeChecksum !== scopeChecksum || current.items.some((item) => item.status !== "ARCHIVED")) {
		throw new Error("重新导入范围已发生变化，请重新检查并确认。");
	}
	if (current.blockers.length) throw new Error("仍有构建、发布或引用占用，请重新检查。");
	return resetModelSpecImport({ planId, projectKey, scopeChecksum, reason }, `import-recovery:${operationId}:reset`);
}
