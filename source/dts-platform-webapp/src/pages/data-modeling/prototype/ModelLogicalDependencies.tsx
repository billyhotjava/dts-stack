import { type MouseEvent, useMemo, useState } from "react";
import {
	isModelSpecReferenceTargetAllowed,
	type ModelSpecType,
	type ModelSpecView,
} from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelRelationshipIntentEditor } from "./ModelRelationshipIntentEditor";
import { useWorkbenchTabScope } from "./ModelWorkbenchTabScope";
import { reconcileModelInputIdentity } from "./services/modelInputIdentity";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

type Props = {
	draft: ModelSpecDraft;
	modelType: ModelSpecType;
	models: ModelSpecView[];
	readOnly?: boolean;
	embedded?: boolean;
	onChange: (draft: ModelSpecDraft) => void;
};

const MODEL_TYPE_LABELS: Record<ModelSpecType, string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度表",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
};

export const UPSTREAM_SCOPE_HINTS: Partial<Record<ModelSpecType, { required: boolean; hint: string }>> = {
	FACT: {
		required: false,
		hint: "可选关联 ODS 贴源表或 DWD 明细表设计版本，用于逻辑血缘与字段引用；直接读取外部物理源表时可不配置。",
	},
	SUMMARY: {
		required: true,
		hint: "汇总表不直接绑定外部物理源表，需至少选择 1 个 DWD / DWS 上游模型以建立分层血缘、导入来源字段并确定构建顺序。",
	},
	APPLICATION: {
		required: true,
		hint: "应用表需至少选择 1 个 DWD / DWS / ADS 上游模型并锁定设计版本，用于分层血缘、密级下限传导及构建依赖校验。",
	},
};

/** Logical design references never select physical inputs or start an implementation. */
export function ModelLogicalDependencies({ draft, modelType, models, readOnly, onChange, embedded = false }: Props) {
	const [keyword, setKeyword] = useState("");
	const [scopeFilter, setScopeFilter] = useState("ALL");
	const tabScope = useWorkbenchTabScope();

	const openUpstreamTab = (event: MouseEvent<HTMLAnchorElement>, modelId: string) => {
		if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) return;
		if (tabScope) {
			event.preventDefault();
			tabScope.openModel(modelId);
		}
	};

	const candidates = useMemo(
		() =>
			models.filter(
				(model) =>
					model.id !== draft.base?.id &&
					isModelSpecReferenceTargetAllowed({ modelType, planId: draft.planId }, model, "DEPENDENCY"),
			),
		[draft.base?.id, draft.planId, modelType, models],
	);

	const layers = useMemo(() => Array.from(new Set(candidates.map((item) => item.layer).filter(Boolean))), [candidates]);

	const showFilterBar = candidates.length >= 4;
	const normalizedKeyword = keyword.trim().toLowerCase();
	const visibleCandidates = useMemo(() => {
		if (!showFilterBar) return candidates;
		return candidates.filter((model) => {
			const isSelected = draft.dependsOn.some((ref) => ref.modelSpecId === model.id);
			if (scopeFilter === "SELECTED" && !isSelected) return false;
			if (scopeFilter.startsWith("LAYER:") && model.layer !== scopeFilter.slice(6)) return false;
			if (!normalizedKeyword) return true;
			const haystack = [
				model.name,
				model.layer,
				MODEL_TYPE_LABELS[model.modelType] || model.modelType,
				model.description || "",
			]
				.join(" ")
				.toLowerCase();
			return haystack.includes(normalizedKeyword);
		});
	}, [candidates, draft.dependsOn, normalizedKeyword, scopeFilter, showFilterBar]);

	if (modelType === "SOURCE" || modelType === "DIMENSION") return null;

	const replace = (id: string, revision: number | null) =>
		onChange(
			reconcileModelInputIdentity(draft, {
				...draft,
				dependsOn: [
					...draft.dependsOn.filter((reference) => reference.modelSpecId !== id),
					...(revision === null ? [] : [{ modelSpecId: id, revision }]),
				],
			}),
		);

	const missing = draft.dependsOn.filter(
		(reference) => !candidates.some((model) => model.id === reference.modelSpecId),
	);
	const scopeMeta = UPSTREAM_SCOPE_HINTS[modelType];
	const selectedCount = draft.dependsOn.length;

	return (
		<section
			className={embedded ? "dmx-logical-dependencies" : "dmx-editor-panel dmx-logical-dependencies-panel"}
			aria-label={embedded ? undefined : "上游模型设计"}
		>
			{!embedded ? <h3>上游模型设计</h3> : null}

			<div className="dmx-logical-deps__header">
				<div className="dmx-logical-deps__summary-line">
					{!embedded ? <strong>上游模型依赖</strong> : null}
					<span
						className={`dmx-logical-deps__badge ${
							scopeMeta?.required && selectedCount === 0
								? "dmx-logical-deps__badge--warn"
								: "dmx-logical-deps__badge--count"
						}`}
					>
						已选 {selectedCount} / {candidates.length}
					</span>
					{scopeMeta ? (
						<span className="dmx-logical-deps__rule-tag">{scopeMeta.required ? "派生模型必选" : "可选配置"}</span>
					) : null}
				</div>

				{showFilterBar ? (
					<div className="dmx-logical-deps__toolbar">
						<input
							type="search"
							aria-label="筛选候选上游模型"
							className="dmx-logical-deps__search"
							placeholder="搜索模型名称、分层或说明…"
							disabled={false}
							value={keyword}
							onChange={(event) => setKeyword(event.target.value)}
						/>
						<select
							aria-label="按范围筛选上游模型"
							className="dmx-logical-deps__filter"
							disabled={false}
							value={scopeFilter}
							onChange={(event) => setScopeFilter(event.target.value)}
						>
							<option value="ALL">全部候选（{candidates.length}）</option>
							<option value="SELECTED">仅看已选（{selectedCount}）</option>
							{layers.map((layer) => (
								<option key={layer} value={`LAYER:${layer}`}>
									{layer} 层
								</option>
							))}
						</select>
					</div>
				) : null}
			</div>

			{visibleCandidates.length > 0 ? (
				<div className="dmx-logical-deps__table-wrap">
					<table className="dmx-logical-deps__table" aria-label="候选上游模型列表">
						<thead>
							<tr>
								<th className="is-center" style={{ width: 48 }}>
									选择
								</th>
								<th style={{ minWidth: 190 }}>模型名称</th>
								<th style={{ width: 72 }}>分层</th>
								<th style={{ width: 80 }}>类型</th>
								<th style={{ width: 78 }}>状态</th>
								<th style={{ width: 152 }}>锁定版本</th>
								<th style={{ width: 86 }}>字段数</th>
								<th>说明</th>
								<th style={{ width: 92 }}>操作</th>
							</tr>
						</thead>
						<tbody>
							{visibleCandidates.map((model) => {
								const pinned = draft.dependsOn.find((reference) => reference.modelSpecId === model.id);
								const isSelected = Boolean(pinned);
								const hasNewerRevision = Boolean(pinned && pinned.revision !== model.revision);
								const fieldCount = Array.isArray(model.fields) ? model.fields.length : null;
								const typeLabel = MODEL_TYPE_LABELS[model.modelType] || model.modelType;
								const modelHref = `/data-modeling/dimensions/workbench?${new URLSearchParams({ modelSpecId: model.id }).toString()}`;
								return (
									<tr
										key={model.id}
										className={`dmx-logical-deps__item${isSelected ? " is-selected" : ""}${
											hasNewerRevision ? " has-drift" : ""
										}`}
									>
										<td className="is-center">
											<input
												type="checkbox"
												aria-label={`选择上游模型 ${model.name}`}
												disabled={readOnly}
												checked={isSelected}
												onChange={(event) => replace(model.id, event.target.checked ? model.revision : null)}
											/>
										</td>
										<td>
											<a
												className="dmx-logical-deps__name-link"
												href={modelHref}
												title={`在新页签查看模型 ${model.name}`}
												onClick={(event) => openUpstreamTab(event, model.id)}
											>
												<span>{model.name}</span>
												<svg
													className="dmx-logical-deps__link-icon"
													viewBox="0 0 14 14"
													width="13"
													height="13"
													fill="none"
													aria-hidden="true"
												>
													<path
														d="M5.2 3.2h5.6v5.6M10.5 3.5L3.6 10.4"
														stroke="currentColor"
														strokeWidth="1.45"
														strokeLinecap="round"
														strokeLinejoin="round"
													/>
												</svg>
											</a>
										</td>
										<td>
											<span className="dmx-logical-deps__badge dmx-logical-deps__badge--layer" data-layer={model.layer}>
												{model.layer}
											</span>
										</td>
										<td>
											{typeLabel ? (
												<span className="dmx-logical-deps__badge dmx-logical-deps__badge--type">{typeLabel}</span>
											) : (
												"—"
											)}
										</td>
										<td>
											{model.status ? (
												<span
													className={`dmx-logical-deps__badge ${
														model.status === "PUBLISHED"
															? "dmx-logical-deps__badge--published"
															: "dmx-logical-deps__badge--draft"
													}`}
												>
													{model.status === "PUBLISHED" ? "已发布" : "草稿"}
												</span>
											) : (
												"—"
											)}
										</td>
										<td>
											<div className="dmx-logical-deps__version-cell">
												{pinned && pinned.revision !== model.revision ? (
													<>
														<span className="dmx-logical-deps__rev-text">设计版本 V{pinned.revision}</span>
														<button
															type="button"
															className="dmx-logical-deps__upgrade-btn"
															disabled={readOnly}
															onClick={() => replace(model.id, model.revision)}
														>
															更新至 V{model.revision}
														</button>
													</>
												) : isSelected ? (
													<span className="dmx-logical-deps__pinned-pill">已锁定 V{pinned?.revision}</span>
												) : (
													<span className="dmx-logical-deps__rev-text">设计版本 V{model.revision}</span>
												)}
											</div>
										</td>
										<td className="dmx-logical-deps__count-cell">
											{fieldCount !== null ? `${fieldCount} 个字段` : "—"}
										</td>
										<td className="dmx-logical-deps__desc-cell" title={model.description?.trim() || undefined}>
											<span>{model.description?.trim() || "—"}</span>
										</td>
										<td>
											<a
												className="dmx-logical-deps__open-btn"
												href={modelHref}
												onClick={(event) => openUpstreamTab(event, model.id)}
											>
												查看模型
											</a>
										</td>
									</tr>
								);
							})}
						</tbody>
					</table>
				</div>
			) : candidates.length > 0 ? (
				<div className="dmx-logical-deps__empty">未找到符合当前筛选条件的候选上游模型</div>
			) : null}

			{missing.length > 0 ? (
				<div className="dmx-logical-deps__missing-list">
					{missing.map((reference) => (
						<div key={reference.modelSpecId} className="dmx-logical-deps__missing-item" role="alert">
							<span>
								上游模型不可用（{reference.modelSpecId}），已保留设计版本 V{reference.revision}
							</span>
							<button
								type="button"
								className="dmx-logical-deps__remove-btn"
								disabled={readOnly}
								onClick={() => replace(reference.modelSpecId, null)}
							>
								移除引用
							</button>
						</div>
					))}
				</div>
			) : null}

			{!candidates.length && !missing.length ? (
				<p className="dmx-logical-deps__empty">暂无可引用的上游模型设计</p>
			) : null}
			<ModelRelationshipIntentEditor draft={draft} models={models} readOnly={readOnly} onChange={onChange} />
		</section>
	);
}
