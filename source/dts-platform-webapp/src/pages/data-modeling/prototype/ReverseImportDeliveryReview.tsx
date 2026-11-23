import { useState } from "react";
import type { ImportDeliveryCandidate } from "@/api/modelImportDeliveryApi";
import { classificationLabel, statusLabel } from "@/utils/customerDisplayLabels";
import { Button } from "./PrototypePrimitives";
import { RELEASE_ACTION_LABELS } from "./releaseActions";

const labels: Record<string, string> = {
	...RELEASE_ACTION_LABELS,
	RETRY_BUILD: "重试失败构建",
};
export function ReverseImportDeliveryReview({
	candidate,
	busy,
	onCommand,
}: {
	candidate: ImportDeliveryCandidate;
	busy: boolean;
	onCommand: (action: string, reason: string, excluded: string[]) => Promise<void>;
}) {
	const [excluded, setExcluded] = useState<string[]>(candidate.excludedModelIds);
	const [reason, setReason] = useState("");
	const [reviewOpen, setReviewOpen] = useState(false);
	const [page, setPage] = useState(0);
	const canReview = candidate.reviewRequired && candidate.allowedActions.includes("APPROVE");
	const changed = candidate.review.filter((row) => row.changed).map((row) => row.modelSpecId);
	const removed = Array.from(new Set([...excluded, ...changed]));
	const classification = candidate.review.reduce<Record<string, number>>((result, row) => {
		const label = row.classification ? classificationLabel(row.classification, row.classification) : "未确认";
		result[label] = (result[label] || 0) + 1;
		return result;
	}, {});
	return (
		<section className="dmx-panel">
			<div className="dmx-toolbar">
				<strong>
					{candidate.reviewRequired === false && candidate.status === "REVIEW_PENDING"
						? "待发布"
						: statusLabel(candidate.status)}{" "}
					· {candidate.modelCount} 个模型 · v{candidate.version}
				</strong>
				<Button onClick={() => setReviewOpen((value) => !value)}>
					{reviewOpen ? "收起模型明细" : candidate.reviewRequired ? "审核范围与质量概况" : "模型范围与质量概况"}
				</Button>
			</div>
			<p>
				{candidate.reviewRequired ? (
					<>
						提交人：{candidate.submittedBy || "尚未提交"}；审核人：{candidate.approvedBy || "尚未审核"}；
					</>
				) : null}
				治理质量：{candidate.qualityState ? statusLabel(candidate.qualityState) : "待核验"}
			</p>
			<p>
				密级分布：
				{Object.entries(classification)
					.map(([label, count]) => `${label} ${count}`)
					.join("，")}
			</p>
			{reviewOpen ? (
				<>
					{candidate.reviewRequired && changed.length ? (
						<p aria-live="polite">
							提交后有 {changed.length} 个模型发生修改，将从本次审核中剔除。若下游仍依赖这些模型，请一并剔除下游。
						</p>
					) : null}
					<div className="dmx-table-scroll">
						<table className="dmx-table">
							<thead>
								<tr>
									<th>本次保留</th>
									<th>模型</th>
									<th>分层</th>
									<th>密级</th>
									<th>提交版本 / 当前版本</th>
								</tr>
							</thead>
							<tbody>
								{candidate.review.slice(page * 30, (page + 1) * 30).map((row) => (
									<tr key={row.modelSpecId}>
										<td>
											<input
												type="checkbox"
												aria-label={`保留 ${row.name}`}
												checked={!(canReview ? removed : candidate.excludedModelIds).includes(row.modelSpecId)}
												disabled={!canReview || busy || row.changed}
												onChange={(event) =>
													setExcluded((current) =>
														event.target.checked
															? current.filter((id) => id !== row.modelSpecId)
															: [...current, row.modelSpecId],
													)
												}
											/>
										</td>
										<td>{row.name}</td>
										<td>{row.layer || "—"}</td>
										<td>{row.classification ? classificationLabel(row.classification, row.classification) : "未确认"}</td>
										<td>
											V{row.submittedRevision} / {row.currentRevision ? `V${row.currentRevision}` : "已不可用"}
											{row.changed ? "（已修改）" : ""}
										</td>
									</tr>
								))}
							</tbody>
						</table>
					</div>
					<div className="dmx-toolbar">
						<Button disabled={page === 0} onClick={() => setPage((value) => value - 1)}>
							上一页
						</Button>
						<span>
							{page + 1} / {Math.max(1, Math.ceil(candidate.review.length / 30))}
						</span>
						<Button disabled={(page + 1) * 30 >= candidate.review.length} onClick={() => setPage((value) => value + 1)}>
							下一页
						</Button>
					</div>
				</>
			) : null}
			<label>
				<span>操作说明</span>
				<input
					maxLength={1000}
					value={reason}
					placeholder={candidate.reviewRequired ? "填写审核或发布说明" : "填写发布说明"}
					onChange={(event) => setReason(event.target.value)}
				/>
			</label>
			<div className="dmx-toolbar">
				{candidate.allowedActions
					.filter((action) => labels[action])
					.map((action) => (
						<Button
							key={action}
							disabled={busy || !reason.trim() || (action === "APPROVE" && removed.length >= candidate.modelCount)}
							onClick={() => void onCommand(action, reason.trim(), action === "APPROVE" ? removed : [])}
						>
							{labels[action]}
						</Button>
					))}
			</div>
			{(canReview ? removed : candidate.excludedModelIds).length ? (
				<p>
					本次不发布 {(canReview ? removed : candidate.excludedModelIds).length}{" "}
					个模型；这些模型保留为草稿，可再次提交。
				</p>
			) : null}
		</section>
	);
}
