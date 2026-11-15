import { useState } from "react";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";
import "./model-processing-flow.css";

export function ModelProcessingFlow({ draft }: { draft: ModelSpecDraft }) {
	const [selected, setSelected] = useState("INPUT");
	const inputs =
		draft.implementationInputMode === "GENERATED"
			? 1
			: draft.sourceRefs.length + draft.dependsOn.length + (draft.dimensionRefs?.length || 0);
	const nodes = [
		["INPUT", "输入来源", `${inputs} 个输入`, "input"],
		["JOIN", "关联", `${draft.joins.length} 条关系`, "join"],
		["FILTER", "过滤", `${draft.filters.length} 个条件`, "filter"],
		["MAPPING", "字段映射与转换", `${draft.fieldMappings.length} 个映射`, "mapping"],
		["AGGREGATE", "分组聚合", `${draft.aggregations.length} 个聚合`, "mapping"],
		["DEDUPLICATE", "去重", `${draft.deduplicateBy.length} 个键`, "deduplication"],
		["OUTPUT", "模型输出", draft.physicalName || "待配置", "output"],
	];
	return (
		<section className="dmx-editor-panel dmx-processing" aria-label="加工流程">
			<h3>加工流程</h3>
			<p>点击步骤配置来源、规则和输出。步骤与下方表单使用同一份模型草稿，保存配置不会启动数据计算。</p>
			<nav className="dmx-processing__flow" aria-label="加工步骤">
				{nodes.map(([kind, label, detail, target], index) => (
					<button
						key={kind}
						type="button"
						data-processing-step={kind}
						disabled={kind === "JOIN" && inputs < 2}
						aria-pressed={selected === kind}
						onClick={(event) => {
							setSelected(kind);
							const root =
								event.currentTarget.closest("form") ||
								event.currentTarget.closest(".dmx-workbench-editor") ||
								event.currentTarget.parentElement?.parentElement?.parentElement;
							const element = root?.querySelector(`[data-processing-section="${target}"]`);
							element?.scrollIntoView({ block: "start", behavior: "smooth" });
						}}
					>
						<span>{index + 1}</span>
						<strong>{label}</strong>
						<small>{detail}</small>
					</button>
				))}
			</nav>
			<small>
				流程按当前引擎的执行顺序展示；未配置的步骤不执行。本阶段不开放任意重排、合并或多目标分流，聚合与去重不能同时启用。
			</small>
		</section>
	);
}
