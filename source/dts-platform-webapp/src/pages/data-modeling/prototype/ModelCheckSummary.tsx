import type { ModelCheckIssueCategory, ModelCheckResult } from "@/api/modelSpecApi";

export const CHECK_CATEGORY_LABELS: Record<ModelCheckIssueCategory, string> = {
	MODEL_CHANGE: "改模型",
	TARGET: "处理目标表",
	WAIT_DATA: "等数据",
	BEFORE_PUBLISH: "发布前补齐",
};
const ORDER: ModelCheckIssueCategory[] = ["MODEL_CHANGE", "TARGET", "WAIT_DATA", "BEFORE_PUBLISH"];

/** Stage 3 result: one line per problem, saying which model and what has to happen next. */
export function ModelCheckSummary({ check }: { check: ModelCheckResult }) {
	const rows = [
		...check.general.map((issue) => ({ model: "", issue })),
		...check.models.flatMap((model) => model.issues.map((issue) => ({ model: model.modelName, issue }))),
	].sort((left, right) => ORDER.indexOf(left.issue.category) - ORDER.indexOf(right.issue.category));
	const counts = ORDER.filter((category) => (check.counts[category] || 0) > 0)
		.map((category) => `${CHECK_CATEGORY_LABELS[category]} ${check.counts[category]}`)
		.join(" · ");
	if (!rows.length) {
		return <p className="dmx-capability-note dmx-model-check__passed">检查通过：{check.models.length} 个模型都可以构建。</p>;
	}
	return (
		<div className={`dmx-model-check ${check.canBuild ? "dmx-model-check--ready" : "dmx-model-check--blocking"}`}>
			<p className="dmx-model-check__summary">
				{check.canBuild ? "可以构建" : "需要先处理"}：{counts}
			</p>
			<ul className="dmx-materialization-plan-blockers dmx-model-check__list">
				{rows.map(({ model, issue }) => (
					<li key={`${model}:${issue.code}:${issue.message}`}>
						<strong>{CHECK_CATEGORY_LABELS[issue.category]}</strong>
						{model ? ` · ${model}` : ""}：{issue.message}
					</li>
				))}
			</ul>
		</div>
	);
}
