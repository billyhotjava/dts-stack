import { useEffect, useState } from "react";
import { getModelDeliveryStatus } from "@/api/modelDeliveryStatusApi";
import {
	deleteModelSpec,
	type ModelDeletionPreview,
	previewModelDeletion,
	publishReleaseCandidate,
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
	status: "SUCCEEDED" | "FAILED" | "SKIPPED";
	detail: string;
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
				const failure = normalizeModelingRequestFailure(error, "删除预检未能完成，可继续逐项执行以查看各模型结果。");
				setPreviewWarning(formatDeleteFailure(failure, eligibility.eligible.length === 1 ? eligibility.eligible[0].name : ""));
			})
			.finally(() => {
				if (active) setPreviewLoading(false);
			});
		return () => {
			active = false;
		};
	}, [eligibility]);

	const executeBatchDelete = async () => {
		if (executing || eligibility.eligible.length === 0) return;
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

	const executeBatchPublish = async () => {
		if (executing || eligibility.eligible.length === 0) return;
		setExecuting(true);
		const itemResults: BatchExecutionItemResult[] = [];
		const succeededIds: string[] = [];
		const failedIds: string[] = [];
		try {
			for (const model of eligibility.eligible) {
				if (!model.planId) {
					failedIds.push(model.id);
					itemResults.push({
						model,
						status: "FAILED",
						detail: "尚未归属建模规划，无法发布版本。",
					});
					continue;
				}
				try {
					const delivery = await getModelDeliveryStatus(model.id);
					const candidate = delivery?.candidate;
					if (!candidate || !candidate.matchesCurrentModel) {
						failedIds.push(model.id);
						itemResults.push({
							model,
							status: "FAILED",
							detail: `当前设计 V${model.revision} 尚未生成匹配的构建发布单，请先执行“批量部署结构”。`,
						});
						continue;
					}
					if (candidate.status === "PUBLISHED") {
						succeededIds.push(model.id);
						itemResults.push({
							model,
							status: "SUCCEEDED",
							detail: `版本 V${model.revision} 已处于发布状态（无需重复发布）`,
						});
						continue;
					}
					const publishAction = (delivery.actions || []).find(
						(action) => (action.code === "PUBLISH" || action.code === "RETRY_PUBLICATION") && action.enabled,
					);
					if (!publishAction) {
						failedIds.push(model.id);
						itemResults.push({
							model,
							status: "FAILED",
							detail: `构建发布单当前状态为「${statusLabel(candidate.status)}」，尚不满足直接发布条件，请在模型详情页完成检查或审核。`,
						});
						continue;
					}
					const idempotencyKey =
						typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
							? crypto.randomUUID()
							: `batch-publish-${model.id}-${Date.now()}`;
					await publishReleaseCandidate(
						model.planId,
						{ id: candidate.id, version: candidate.version },
						idempotencyKey,
						"工作台批量发布版本",
					);
					succeededIds.push(model.id);
					itemResults.push({
						model,
						status: "SUCCEEDED",
						detail: `版本 V${model.revision} 已发布`,
					});
				} catch (error) {
					const failure = normalizeModelingRequestFailure(error, "版本发布失败。");
					failedIds.push(model.id);
					itemResults.push({
						model,
						status: "FAILED",
						detail: failure.message,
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
	const failedCount = results ? results.filter((item) => item.status === "FAILED").length : 0;
	const skippedCount = results ? results.filter((item) => item.status === "SKIPPED").length : eligibility.skipped.length;

	const confirmLabel =
		eligibility.action === "deploy"
			? `确认进入结构部署（${eligibility.eligible.length}）`
			: eligibility.action === "publish"
				? executing
					? "发布中…"
					: `确认批量发布（${eligibility.eligible.length}）`
				: executing
					? "删除中…"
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
					<Button primary onClick={onClose}>
						完成
					</Button>
				) : (
					<>
						<Button disabled={executing} onClick={onClose}>
							取消
						</Button>
						<Button
							danger={eligibility.action === "delete"}
							primary={eligibility.action !== "delete"}
							disabled={executing || eligibility.eligible.length === 0}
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
						执行完成：成功 <strong>{succeededCount}</strong> 个，失败 <strong>{failedCount}</strong> 个，跳过{" "}
						<strong>{skippedCount}</strong> 个。
						{failedCount > 0 ? "失败项已保留勾选，已成功项不会回滚，系统不会自动重试。" : ""}
					</p>
					<div className="dmx-batch-modal__list">
						{results.map((item) => (
							<div key={item.model.id} className="dmx-batch-modal__row">
								<div className="dmx-batch-modal__row-head">
									<strong>{item.model.name}</strong>
									<Status
										tone={item.status === "SUCCEEDED" ? "success" : item.status === "FAILED" ? "danger" : "neutral"}
									>
										{item.status === "SUCCEEDED" ? "成功" : item.status === "FAILED" ? "失败" : "已跳过"}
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
								<span>正在预检关联加工任务与运行记录…</span>
							) : preview ? (
								<span>
									将一并删除包含所选模型的 <strong>{preview.taskCount}</strong> 个加工任务和{" "}
									<strong>{preview.runCount}</strong> 条加工运行记录，以及发布、实现和导入关联记录。
									<strong>数仓物理表和数据保留。此操作不可恢复。</strong>
								</span>
							) : (
								<span>
									<strong>数仓物理表和数据保留。</strong>逐项执行永久删除，部分失败不回滚已成功项。
								</span>
							)}
							{previewWarning ? (
								<p className="dmx-batch-modal__warning" role="alert">
									预检提示：{previewWarning}
								</p>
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
