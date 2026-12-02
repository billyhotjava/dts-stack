import { useEffect, useState } from "react";
import { getModelDeliveryStatus } from "@/api/modelDeliveryStatusApi";
import {
	deleteModelSpec,
	type ModelDeletionPreview,
	previewModelDeletion,
	publishReleaseCandidate,
	retryReleaseCandidateRegistration,
} from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";
import {
	type BatchActionKind,
	type BatchEligibilityResult,
	orderModelsForDeletion,
} from "./modelCatalogBatchEligibility";
import { Button, Modal, Status } from "./PrototypePrimitives";
import { type ModelingRequestFailure, normalizeModelingRequestFailure } from "./services/planningProjectionService";

export type BatchExecutionItemResult = {
	model: ModelSpecView;
	status: "SUCCEEDED" | "PARTIAL" | "FAILED" | "SKIPPED";
	detail: string;
	retryable?: boolean;
};

export type ModelWorkbenchBatchModalProps = {
	eligibility: BatchEligibilityResult;
	onClose: () => void;
	onConfirmDeploy: (eligibleModels: ModelSpecView[]) => void;
	onCompleted: (summary: {
		action: BatchActionKind;
		succeededIds: string[];
		failedIds: string[];
	}) => void;
};

const ACTION_TITLES: Record<BatchActionKind, string> = {
	deploy: "批量部署结构确认",
	publish: "批量发布版本确认",
	delete: "批量永久删除确认",
};

const DELETION_HINTS: Record<string, string> = {
	MODEL_SPEC_DELETE_RUNNING: "相关任务正在运行或等待派发，请先停止或等待结束后再删除。",
	MODEL_SPEC_REVISION_CONFLICT: "模型已被其他操作更新，请刷新列表后基于最新版本重试。",
};

function formatDeleteFailure(failure: ModelingRequestFailure, modelName: string): string {
	if (failure.code === "MODEL_SPEC_DELETE_REFERENCED") {
		return `模型「${modelName}」正被其他未勾选模型引用，请先解除依赖后再删除。`;
	}
	return DELETION_HINTS[failure.code || ""] || failure.message;
}

export function ModelWorkbenchBatchModal({
	eligibility,
	onClose,
	onConfirmDeploy,
	onCompleted,
}: ModelWorkbenchBatchModalProps) {
	const [preview, setPreview] = useState<ModelDeletionPreview | null>(null);
	const [previewLoading, setPreviewLoading] = useState(false);
	const [previewWarning, setPreviewWarning] = useState("");
	const [previewReloadNonce, setPreviewReloadNonce] = useState(0);
	const [executing, setExecuting] = useState(false);
	const [results, setResults] = useState<BatchExecutionItemResult[] | null>(null);

	useEffect(() => {
		if (eligibility.action !== "delete" || eligibility.eligible.length === 0) {
			setPreview(null);
			setPreviewLoading(false);
			setPreviewWarning("");
			return;
		}
		let active = true;
		setPreview(null);
		setPreviewWarning("");
		setPreviewLoading(true);
		void previewModelDeletion(eligibility.eligible.map((model) => model.id))
			.then((data) => {
				if (active) setPreview(data);
			})
			.catch((error: unknown) => {
				if (!active) return;
				const failure = normalizeModelingRequestFailure(error, "删除影响预检失败，已禁用永久删除确认，请重试预检后再操作。");
				setPreviewWarning(formatDeleteFailure(failure, eligibility.eligible.length === 1 ? eligibility.eligible[0].name : ""));
			})
			.finally(() => {
				if (active) setPreviewLoading(false);
			});
		return () => {
			active = false;
		};
	}, [eligibility, previewReloadNonce]);

	const deletePreviewReady =
		eligibility.action !== "delete" || (!previewLoading && !previewWarning && preview !== null);

	const executeBatchDelete = async () => {
		if (executing || eligibility.eligible.length === 0 || !deletePreviewReady) return;
		setExecuting(true);
		const ordered = orderModelsForDeletion(eligibility.eligible);
		const itemResults: BatchExecutionItemResult[] = [];
		const succeededIds: string[] = [];
		const failedIds: string[] = [];
		try {
			for (const model of ordered) {
				try {
					await deleteModelSpec({ id: model.id, revision: model.revision, checksum: model.checksum });
					succeededIds.push(model.id);
					itemResults.push({
						model,
						status: "SUCCEEDED",
						detail: "已永久删除（数仓物理表与数据保留）",
					});
				} catch (error) {
					const failure = normalizeModelingRequestFailure(error, "模型删除失败。");
					failedIds.push(model.id);
					itemResults.push({
						model,
						status: "FAILED",
						detail: formatDeleteFailure(failure, model.name),
					});
				}
			}
			for (const skipped of eligibility.skipped) {
				itemResults.push({
					model: skipped.model,
					status: "SKIPPED",
					detail: skipped.reason,
				});
			}
			setResults(itemResults);
			onCompleted({ action: "delete", succeededIds, failedIds });
		} finally {
			setExecuting(false);
		}
	};

	const publishSingleModel = async (model: ModelSpecView): Promise<BatchExecutionItemResult> => {
		if (!model.planId) {
			return {
				model,
				status: "FAILED",
				detail: "尚未归属建模规划，无法发布版本。",
				retryable: false,
			};
		}
		try {
			const delivery = await getModelDeliveryStatus(model.id);
			const candidate = delivery?.candidate;
			if (!candidate || !candidate.matchesCurrentModel) {
				return {
					model,
					status: "FAILED",
					detail: `当前设计 V${model.revision} 尚未生成匹配的构建发布单，请先执行“批量部署结构”。`,
					retryable: false,
				};
			}
			if (candidate.status === "PUBLISHED") {
				return {
					model,
					status: "SUCCEEDED",
					detail: `版本 V${model.revision} 已处于发布状态（无需重复发布）`,
				};
			}
			const enabledActions = (delivery.actions || []).filter((action) => action.enabled);
			const retryAction = enabledActions.find((action) => action.code === "RETRY_PUBLICATION");
			const publishAction = enabledActions.find((action) => action.code === "PUBLISH");
			const shouldUseRetryEndpoint = candidate.status === "PARTIAL" || Boolean(retryAction);

			if (shouldUseRetryEndpoint && !retryAction) {
				return {
					model,
					status: "PARTIAL",
					detail: "构建发布单处于「部分成功（待重试）」状态，当前暂无可用重试操作，请在模型详情页核查。",
					retryable: false,
				};
			}
			if (!shouldUseRetryEndpoint && !publishAction) {
				return {
					model,
					status: "FAILED",
					detail: `构建发布单当前状态为「${statusLabel(candidate.status)}」，尚不满足直接发布条件，请在模型详情页完成检查或审核。`,
					retryable: false,
				};
			}
			const idempotencyKey =
				typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
					? crypto.randomUUID()
					: `batch-publish-${model.id}-${Date.now()}`;
			const casToken = {
				id: candidate.id,
				version: (shouldUseRetryEndpoint ? retryAction?.expectedVersion : publishAction?.expectedVersion) ?? candidate.version,
			};
			const commandResult = shouldUseRetryEndpoint
				? await retryReleaseCandidateRegistration(model.planId, casToken, idempotencyKey, "工作台批量重试发布")
				: await publishReleaseCandidate(model.planId, casToken, idempotencyKey, "工作台批量发布版本");

			const finalStatus = commandResult?.candidate?.status;
			if (finalStatus === "PUBLISHED") {
				return {
					model,
					status: "SUCCEEDED",
					detail: shouldUseRetryEndpoint
						? `版本 V${model.revision} 已重试并发布`
						: `版本 V${model.revision} 已发布`,
				};
			}
			if (finalStatus === "PARTIAL") {
				return {
					model,
					status: "PARTIAL",
					detail: `版本 V${model.revision} 部分成功（待重试），发布或资产注册未全部完成，已保留勾选以便重试。`,
					retryable: true,
				};
			}
			return {
				model,
				status: "FAILED",
				detail: finalStatus
					? `版本 V${model.revision} 发布未完成（当前状态：${statusLabel(finalStatus)}），已保留勾选请核查后重试。`
					: `版本 V${model.revision} 发布结果未确认，已保留勾选请核查后重试。`,
				retryable: true,
			};
		} catch (error) {
			const failure = normalizeModelingRequestFailure(error, "版本发布失败。");
			return {
				model,
				status: "FAILED",
				detail: failure.message,
				retryable: true,
			};
		}
	};

	const executeBatchPublish = async (
		targetModels?: ModelSpecView[],
		previousResults?: BatchExecutionItemResult[],
	) => {
		const queue = targetModels ?? eligibility.eligible;
		if (executing || queue.length === 0) return;
		setExecuting(true);
		try {
			const updatedById = new Map<string, BatchExecutionItemResult>();
			for (const model of queue) {
				const itemResult = await publishSingleModel(model);
				updatedById.set(model.id, itemResult);
			}
			let mergedResults: BatchExecutionItemResult[];
			if (previousResults) {
				mergedResults = previousResults.map((existing) => updatedById.get(existing.model.id) ?? existing);
			} else {
				mergedResults = [
					...queue.map((model) => updatedById.get(model.id)!),
					...eligibility.skipped.map((skipped) => ({
						model: skipped.model,
						status: "SKIPPED" as const,
						detail: skipped.reason,
					})),
				];
			}
			const succeededIds = mergedResults
				.filter((item) => item.status === "SUCCEEDED")
				.map((item) => item.model.id);
			const failedIds = mergedResults
				.filter((item) => item.status === "PARTIAL" || item.status === "FAILED")
				.map((item) => item.model.id);
			setResults(mergedResults);
			onCompleted({ action: "publish", succeededIds, failedIds });
		} finally {
			setExecuting(false);
		}
	};

	const handleConfirm = () => {
		if (eligibility.action === "deploy") {
			onConfirmDeploy(eligibility.eligible);
			return;
		}
		if (eligibility.action === "delete") {
			void executeBatchDelete();
			return;
		}
		void executeBatchPublish();
	};

	const succeededCount = results ? results.filter((item) => item.status === "SUCCEEDED").length : 0;
	const partialCount = results ? results.filter((item) => item.status === "PARTIAL").length : 0;
	const failedCount = results ? results.filter((item) => item.status === "FAILED").length : 0;
	const unfinishedCount = partialCount + failedCount;
	const skippedCount = results ? results.filter((item) => item.status === "SKIPPED").length : eligibility.skipped.length;
	const retryableModels =
		results && eligibility.action === "publish"
			? results
					.filter((item) => item.status === "PARTIAL" || (item.status === "FAILED" && item.retryable))
					.map((item) => item.model)
			: [];

	const confirmLabel =
		eligibility.action === "deploy"
			? `确认进入结构部署（${eligibility.eligible.length}）`
			: eligibility.action === "publish"
				? executing
					? "发布中…"
					: `确认批量发布（${eligibility.eligible.length}）`
				: executing
					? "删除中…"
					: previewLoading
						? "预检中…"
						: `确认永久删除（${eligibility.eligible.length}）`;

	const modalTitle = results
		? `${ACTION_TITLES[eligibility.action].replace("确认", "")}结果`
		: ACTION_TITLES[eligibility.action];

	return (
		<Modal
			title={modalTitle}
			wide
			onClose={executing ? () => undefined : onClose}
			footer={
				results ? (
					<>
						{retryableModels.length > 0 ? (
							<Button
								disabled={executing}
								onClick={() => void executeBatchPublish(retryableModels, results)}
							>
								{executing ? "重试中…" : `重试未完成项（${retryableModels.length}）`}
							</Button>
						) : null}
						<Button primary disabled={executing} onClick={onClose}>
							完成
						</Button>
					</>
				) : (
					<>
						<Button disabled={executing} onClick={onClose}>
							取消
						</Button>
						<Button
							danger={eligibility.action === "delete"}
							primary={eligibility.action !== "delete"}
							disabled={executing || eligibility.eligible.length === 0 || !deletePreviewReady}
							onClick={handleConfirm}
						>
							{confirmLabel}
						</Button>
					</>
				)
			}
		>
			{results ? (
				<div className="dmx-batch-modal" aria-label="批量操作执行结果">
					<p className="dmx-batch-modal__summary" role="status">
						执行完成：成功 <strong>{succeededCount}</strong> 个，
						{partialCount > 0 ? (
							<>
								部分成功（待重试） <strong>{partialCount}</strong> 个，
							</>
						) : null}
						失败 <strong>{failedCount}</strong> 个，跳过 <strong>{skippedCount}</strong> 个。
						{unfinishedCount > 0 ? "部分失败或失败项已保留勾选，已成功项不会回滚，系统不会自动重试。" : ""}
					</p>
					<div className="dmx-batch-modal__list">
						{results.map((item) => (
							<div key={item.model.id} className="dmx-batch-modal__row">
								<div className="dmx-batch-modal__row-head">
									<strong>{item.model.name}</strong>
									<Status
										tone={
											item.status === "SUCCEEDED"
												? "success"
												: item.status === "PARTIAL"
													? "warning"
													: item.status === "FAILED"
														? "danger"
														: "neutral"
										}
									>
										{item.status === "SUCCEEDED"
											? "成功"
											: item.status === "PARTIAL"
												? "部分成功（待重试）"
												: item.status === "FAILED"
													? eligibility.action === "publish"
														? "发布失败"
														: "失败"
													: "已跳过"}
									</Status>
								</div>
								<span className="dmx-batch-modal__row-detail">{item.detail}</span>
							</div>
						))}
					</div>
				</div>
			) : (
				<div className="dmx-batch-modal" aria-label="批量操作预检确认">
					<p className="dmx-batch-modal__summary">
						已选 <strong>{eligibility.totalSelected}</strong> 个模型，可执行{" "}
						<strong>{eligibility.eligible.length}</strong> 个，跳过 <strong>{eligibility.skipped.length}</strong> 个。
					</p>

					{eligibility.action === "delete" ? (
						<div className="dmx-batch-modal__notice dmx-batch-modal__notice--danger">
							{previewLoading ? (
								<span>正在预检关联加工任务与运行记录，预检完成前暂不可确认永久删除…</span>
							) : preview ? (
								<span>
									将一并删除包含所选模型的 <strong>{preview.taskCount}</strong> 个加工任务和{" "}
									<strong>{preview.runCount}</strong> 条加工运行记录，以及发布、实现和导入关联记录。
									<strong>数仓物理表和数据保留。此操作不可恢复。</strong>
								</span>
							) : (
								<span>
									尚未获取有效的删除影响预检结果，请先完成影响预检确认关联任务与运行记录范围后再执行永久删除。
								</span>
							)}
							{previewWarning ? (
								<div className="dmx-batch-modal__warning" role="alert">
									<span>预检失败：{previewWarning}</span>{" "}
									<Button
										disabled={previewLoading}
										onClick={() => setPreviewReloadNonce((nonce) => nonce + 1)}
									>
										重新预检
									</Button>
								</div>
							) : null}
						</div>
					) : eligibility.action === "publish" ? (
						<div className="dmx-batch-modal__notice">
							将按各模型当前已校验的构建发布单逐项执行发布（携带并发版本令牌与幂等键）；部分失败不回滚已成功项，也不自动重试。
						</div>
					) : (
						<div className="dmx-batch-modal__notice">
							将把下方可执行模型送入结构构建发布流程；进入后可逐表检查、确认复用或跳过。
						</div>
					)}

					{eligibility.eligible.length > 0 ? (
						<section className="dmx-batch-modal__section" aria-label="可执行模型">
							<h4>可执行（{eligibility.eligible.length}）</h4>
							<ul className="dmx-batch-modal__items">
								{eligibility.eligible.map((model) => (
									<li key={model.id}>
										<strong>{model.name}</strong>
										<span>
											{model.implementationPolicy?.physicalName || "—"} · V{model.revision}
										</span>
									</li>
								))}
							</ul>
						</section>
					) : null}

					{eligibility.skipped.length > 0 ? (
						<section className="dmx-batch-modal__section" aria-label="将跳过的模型">
							<h4>将跳过（{eligibility.skipped.length}）</h4>
							<ul className="dmx-batch-modal__items dmx-batch-modal__items--skipped">
								{eligibility.skipped.map((item) => (
									<li key={item.model.id}>
										<strong>{item.model.name}</strong>
										<span>{item.reason}</span>
									</li>
								))}
							</ul>
						</section>
					) : null}
				</div>
			)}
		</Modal>
	);
}
