import { useState } from "react";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";
import "./model-processing-flow.css";

export function ModelProcessingFlow({ draft }: { draft: ModelSpecDraft }) {
	const [selected, setSelected] = useState("INPUT");
	const inputs =
		draft.implementationInputMode === "GENERATED"
			? 1
			: draft.sourceRefs.length + draft.dependsOn.length + (draft.dimensionRefs?.length || 0);
	const isOrchestrationStrategy =
		draft.implementationInputMode === "GENERATED" && draft.generationStrategyType === "PIPELINE_ORCHESTRATION";
	const isPipelineMode = Boolean(draft.pipeline) || isOrchestrationStrategy;
	const isSimpleGenerated = draft.implementationInputMode === "GENERATED" && !isOrchestrationStrategy;

	const generatedStrategySummary =
		draft.generationStrategyType === "DATE_DIMENSION"
			? "标准日期数据"
			: draft.generationStrategyType === "SCHEMA_ONLY"
				? "仅建空表结构"
				: "待选生成策略";

	const nodes: Array<[string, string, string, string, boolean]> = isPipelineMode
		? [
				[
					"INPUT",
					"输入来源",
					isOrchestrationStrategy ? "按模型生成 · 独立编排" : `${inputs} 个输入`,
					"input",
					false,
				],
				[
					"PIPELINE",
					"多步骤加工",
					draft.pipeline ? `${draft.pipeline.nodes.length} 个步骤` : "待初始化",
					"pipeline",
					false,
				],
				["OUTPUT", "模型输出", draft.physicalName || "待配置", "output", false],
			]
		: isSimpleGenerated
			? [
					["INPUT", "生成方式", generatedStrategySummary, "input", false],
					["OUTPUT", "模型输出", draft.physicalName || "待配置", "output", false],
				]
			: [
					["INPUT", "输入来源", `${inputs} 个输入`, "input", false],
					["JOIN", "关联", `${draft.joins.length} 条关系`, "join", inputs < 2],
					["FILTER", "过滤", `${draft.filters.length} 个条件`, "filter", false],
					["MAPPING", "字段映射与转换", `${draft.fieldMappings.length} 个映射`, "mapping", false],
					["AGGREGATE", "分组聚合", `${draft.aggregations.length} 个聚合`, "mapping", false],
					["DEDUPLICATE", "去重", `${draft.deduplicateBy.length} 个键`, "deduplication", false],
					["OUTPUT", "模型输出", draft.physicalName || "待配置", "output", false],
				];

	const footerHint = isPipelineMode
		? "当前已启用多步骤加工，支持独立查询、批量加载、脚本及多目标编排；保存配置不会启动数据计算。"
		: isSimpleGenerated
			? "按模型生成无需配置来源映射、关联或过滤；确认下方「目标与加载」后点击右上角「提交加工配置」，再前往「结构与运行」执行建表或生成数据。"
			: "流程按当前引擎的执行顺序展示；未配置的步骤不执行。需要复杂编排、多目标分流或脚本步骤时，可点击下方「使用多步骤加工」。";

	return (
		<section className="dmx-editor-panel dmx-processing" aria-label="加工流程">
			<h3>加工流程</h3>
			<p>点击步骤配置来源、规则和输出。步骤与下方表单使用同一份模型草稿，保存配置不会启动数据计算。</p>
			<nav className="dmx-processing__flow" aria-label="加工步骤">
				{nodes.map(([kind, label, detail, target, disabled], index) => (
					<button
						key={kind}
						type="button"
						data-processing-step={kind}
						disabled={disabled}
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
			<small>{footerHint}</small>
		</section>
	);
}
