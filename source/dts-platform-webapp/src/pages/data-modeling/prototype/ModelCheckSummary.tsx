import { useState } from "react";
import type { ModelCheckIssue, ModelCheckIssueCategory, ModelCheckResult } from "@/api/modelSpecApi";

export const CHECK_CATEGORY_LABELS: Record<ModelCheckIssueCategory, string> = {
	MODEL_CHANGE: "改模型",
	TARGET: "处理目标表",
	WAIT_DATA: "等数据",
	BEFORE_PUBLISH: "发布前补齐",
};
const ORDER: ModelCheckIssueCategory[] = ["MODEL_CHANGE", "TARGET", "WAIT_DATA", "BEFORE_PUBLISH"];
const MODEL_PREVIEW_LIMIT = 5;
const UPSTREAM_PREFIX = /^上游模型 ([^：]+)：(.+)$/;

type IssueScope = "general" | "upstream" | "model";
type IssueGroup = {
	key: string;
	category: ModelCheckIssueCategory;
	scope: IssueScope;
	mergedMessage: string;
	items: Array<{ model: string; issue: ModelCheckIssue }>;
};

function normalizeIssueMessage(code: string, message: string): string {
	if (
		code === "TARGET_REUSE_CONFIRMATION_REQUIRED" &&
		/^表 .+ 与模型字段匹配，确认后可复用现有表并保留数据$/.test(message)
	) {
		return "目标表与模型字段匹配，确认后可复用现有表并保留数据";
	}
	if (
		code === "TARGET_RECREATE_CONFIRMATION_REQUIRED" &&
		/^表 .+ 的结构与模型不一致或未记录构建，确认后将按新模型重建为空表$/.test(message)
	) {
		return "目标表结构与模型不一致或未记录构建，确认后将按新模型重建为空表";
	}
	if (
		code === "TARGET_NOT_RECORDED" &&
		/^表 .+ 已存在，但未找到对应构建记录。已保留现有表及数据，请先核对目标表归属后再构建$/.test(message)
	) {
		return "目标表已存在但未找到对应构建记录，已保留现有表及数据，请先核对目标表归属后再构建";
	}
	if (code === "TARGET_COLUMNS_CHANGED") {
		const matched = message.match(/^表 .+?：(.+)$/);
		if (matched) return `目标表：${matched[1]}`;
	}
	if (code.startsWith("ODS_")) {
		const matched = message.match(/^ODS 目标表 .+? 需要处理：(.+)$/);
		if (matched) return `ODS 目标表需要处理：${matched[1]}`;
	}
	return message;
}

function groupCheckIssues(check: ModelCheckResult): IssueGroup[] {
	const groups = new Map<string, IssueGroup>();
	const push = (scope: IssueScope, model: string, issue: ModelCheckIssue, mergedMessage: string) => {
		const key = `${scope}:${issue.category}:${issue.code}:${mergedMessage}`;
		const existing = groups.get(key);
		if (existing) {
			if (!model || !existing.items.some((item) => item.model === model && item.issue.message === issue.message)) {
				existing.items.push({ model, issue });
			}
			return;
		}
		groups.set(key, {
			key,
			category: issue.category,
			scope,
			mergedMessage,
			items: [{ model, issue }],
		});
	};

	for (const issue of check.general) {
		const upstream = issue.message.match(UPSTREAM_PREFIX);
		if (upstream) {
			const [, upstreamModel, innerMessage] = upstream;
			push("upstream", upstreamModel, issue, normalizeIssueMessage(issue.code, innerMessage));
		} else {
			push("general", "", issue, issue.message);
		}
	}
	for (const model of check.models) {
		for (const issue of model.issues) {
			push("model", model.modelName, issue, normalizeIssueMessage(issue.code, issue.message));
		}
	}

	return [...groups.values()].sort((left, right) => ORDER.indexOf(left.category) - ORDER.indexOf(right.category));
}

/** Stage 3 result: merges identical issues across models while keeping single-model details verbatim. */
export function ModelCheckSummary({ check }: { check: ModelCheckResult }) {
	const [expandedGroups, setExpandedGroups] = useState<Record<string, boolean>>({});

	const groups = groupCheckIssues(check);
	const counts = ORDER.filter((category) => (check.counts[category] || 0) > 0)
		.map((category) => `${CHECK_CATEGORY_LABELS[category]} ${check.counts[category]}`)
		.join(" · ");
	if (!groups.length) {
		return <p className="dmx-capability-note dmx-model-check__passed">检查通过：{check.models.length} 个模型都可以构建。</p>;
	}
	return (
		<div className={`dmx-model-check ${check.canBuild ? "dmx-model-check--ready" : "dmx-model-check--blocking"}`}>
			<p className="dmx-model-check__summary">
				{check.canBuild ? "可以构建" : "需要先处理"}：{counts}
			</p>
			<ul className="dmx-materialization-plan-blockers dmx-model-check__list">
				{groups.map((group) => {
					const first = group.items[0];
					const modelNames = [...new Set(group.items.map((item) => item.model).filter(Boolean))];
					if (group.scope === "general" || modelNames.length <= 1) {
						return (
							<li key={group.key}>
								<strong>{CHECK_CATEGORY_LABELS[group.category]}</strong>
								{group.scope === "model" && first.model ? ` · ${first.model}` : ""}：{first.issue.message}
							</li>
						);
					}
					const subject = group.scope === "upstream" ? "上游模型" : "模型";
					const expandKey = `${check.checksum}:${group.key}`;
					const expanded = Boolean(expandedGroups[expandKey]);
					const hasMore = modelNames.length > MODEL_PREVIEW_LIMIT;
					const visibleNames = expanded || !hasMore ? modelNames : modelNames.slice(0, MODEL_PREVIEW_LIMIT);
					return (
						<li key={group.key} className="dmx-model-check__group">
							<div>
								<strong>{CHECK_CATEGORY_LABELS[group.category]}</strong> · {modelNames.length} 个{subject}：
								{group.mergedMessage}
							</div>
							<div className="dmx-model-check__models">
								<span>
									涉及{subject}：{visibleNames.join("、")}
									{hasMore && !expanded ? ` 等 ${modelNames.length} 个` : ""}
								</span>
								{hasMore ? (
									<button
										type="button"
										className="dmx-model-check__toggle"
										onClick={() =>
											setExpandedGroups((current) => ({ ...current, [expandKey]: !current[expandKey] }))
										}
									>
										{expanded ? "收起" : "展开全部"}
									</button>
								) : null}
							</div>
						</li>
					);
				})}
			</ul>
		</div>
	);
}
