import { useEffect, useRef, useState } from "react";
import type {
	ModelImplementationAggregation,
	ModelImplementationAggregationFunction,
	ModelImplementationCastType,
	ModelImplementationFilter,
	ModelImplementationFilterOperator,
	ModelImplementationFilterValueType,
	ModelImplementationJoin,
} from "@/features/modeling/contracts/modelImplementationContract";
import { ModelDeduplicationFields } from "./ModelDeduplicationFields";
import { ModelFieldCleaning } from "./ModelFieldCleaning";
import { ModelTransformPipelineEditor } from "./ModelTransformPipelineEditor";
import { Button } from "./PrototypePrimitives";
import {
	activatePipeline,
	baselineDraft,
	baselineNode,
	legacyPipeline,
	orchestrationStarterPipeline,
} from "./services/modelTransformPipeline";
import {
	implementationInputs,
	MODEL_KIND_CONFIG,
	type ModelSpecDraft,
	type ModelWorkbenchContext,
} from "./services/modelWorkbenchService";
import { summaryMeasureFields } from "./services/summaryMeasureFields";
import { defaultNameMappings, uniqueSourceField } from "./services/visualFieldMapping";
import { ModelSourceFieldInput, useModelSourceFields } from "./useModelSourceFields";

type Props = {
	draft: ModelSpecDraft;
	context: ModelWorkbenchContext;
	validationMessage?: string;
	onChange: (draft: ModelSpecDraft) => void;
	nestedBaseline?: boolean;
};

type InputAlias = {
	index: number;
	label: string;
	role: "基础来源" | "上游模型" | "维度引用";
};

const CAST_TYPES: Array<{ value: ModelImplementationCastType; label: string }> = [
	{ value: "string", label: "文本" },
	{ value: "integer", label: "整数" },
	{ value: "bigint", label: "长整数" },
	{ value: "decimal", label: "小数" },
	{ value: "date", label: "日期" },
	{ value: "timestamp", label: "时间戳" },
	{ value: "boolean", label: "布尔" },
];

const FILTER_OPERATORS: Array<{ value: ModelImplementationFilterOperator; label: string }> = [
	{ value: "EQ", label: "等于" },
	{ value: "NE", label: "不等于" },
	{ value: "GT", label: "大于" },
	{ value: "GTE", label: "大于等于" },
	{ value: "LT", label: "小于" },
	{ value: "LTE", label: "小于等于" },
	{ value: "IN", label: "包含任一" },
	{ value: "NOT_IN", label: "不包含" },
	{ value: "IS_NULL", label: "为空" },
	{ value: "IS_NOT_NULL", label: "不为空" },
	{ value: "BETWEEN", label: "介于" },
];

const FILTER_VALUE_TYPES: Array<{ value: ModelImplementationFilterValueType; label: string }> = [
	{ value: "STRING", label: "文本" },
	{ value: "NUMBER", label: "数字" },
	{ value: "BOOLEAN", label: "布尔" },
	{ value: "DATE", label: "日期" },
	{ value: "TIMESTAMP", label: "时间戳" },
];

const AGGREGATION_FUNCTIONS: Array<{ value: ModelImplementationAggregationFunction; label: string }> = [
	{ value: "SUM", label: "求和" },
	{ value: "COUNT", label: "计数" },
	{ value: "COUNT_DISTINCT", label: "去重计数" },
	{ value: "MIN", label: "最小值" },
	{ value: "MAX", label: "最大值" },
	{ value: "AVG", label: "平均值" },
];

const modelLabel = (context: ModelWorkbenchContext, modelSpecId: string): string =>
	context.models.find((model) => model.id === modelSpecId)?.name || modelSpecId;

export const visualTransformationInputAliases = (
	draft: ModelSpecDraft,
	context: ModelWorkbenchContext,
): InputAlias[] => {
	const inputs = implementationInputs(draft, { models: context.models })?.inputs || [];
	return inputs.flatMap<InputAlias>((input, index) => {
		if ("sourceBindingId" in input)
			return [
				{
					index,
					label: context.sources.find((source) => source.bindingId === input.sourceBindingId)?.displayName || "源表",
					role: "基础来源" as const,
				},
			];
		if ("modelSpecId" in input)
			return [{ index, label: modelLabel(context, input.modelSpecId), role: "上游模型" as const }];
		return [];
	});
};

const filterValueText = (filter: ModelImplementationFilter): string => {
	if (filter.operator === "IS_NULL" || filter.operator === "IS_NOT_NULL") return "";
	return Array.isArray(filter.value) ? filter.value.join(", ") : String(filter.value ?? "");
};

const parseScalar = (valueType: ModelImplementationFilterValueType, value: string): string | number | boolean => {
	const normalized = value.trim();
	if (valueType === "NUMBER") {
		return /^[+-]?[0-9]+(?:\.[0-9]+)?$/.test(normalized) ? normalized : value;
	}
	if (valueType === "BOOLEAN") {
		if (normalized.toLowerCase() === "true") return true;
		if (normalized.toLowerCase() === "false") return false;
	}
	return value;
};

const parseFilterValue = (
	valueType: ModelImplementationFilterValueType,
	operator: ModelImplementationFilterOperator,
	value: string,
): ModelImplementationFilter["value"] => {
	if (operator === "IS_NULL" || operator === "IS_NOT_NULL") return "";
	if (["IN", "NOT_IN", "BETWEEN"].includes(operator)) {
		return value.split(",").map((item) => parseScalar(valueType, item));
	}
	return parseScalar(valueType, value);
};

const defaultFilterValue = (valueType: ModelImplementationFilterValueType): ModelImplementationFilter["value"] => {
	if (valueType === "BOOLEAN") return true;
	if (valueType === "NUMBER") return 0;
	return "";
};

export function ModelVisualTransformationFields({
	draft,
	context,
	validationMessage,
	onChange,
	nestedBaseline,
}: Props) {
	const [pipelineMessage, setPipelineMessage] = useState("");
	const guideRef = useRef<HTMLDivElement>(null);
	const aliases = visualTransformationInputAliases(draft, context);
	const directory = useModelSourceFields(draft, context);
	const sourceLabels = aliases.map((input) => input.label);
	const namedFields = draft.fields.filter((field) => field.name.trim());
	const patch = (next: Partial<ModelSpecDraft>) =>
		onChange({
			...draft,
			...next,
			...(next.deduplicateBy && !next.deduplicateBy.length ? { deduplication: null } : {}),
		});
	const sourceFreeOrchestration =
		draft.implementationInputMode === "GENERATED" && draft.generationStrategyType === "PIPELINE_ORCHESTRATION";
	const canEdit =
		Boolean(draft.implementationInputMode) &&
		(draft.implementationInputMode !== "GENERATED" || sourceFreeOrchestration);
	const supportsPipeline = Boolean(context.implementationCapabilities?.settingKeys?.includes("pipeline"));
	const supportsGeneratedMode = (
		context.implementationCapabilities?.inputModesByModelType?.[MODEL_KIND_CONFIG[draft.createKind].modelType] || []
	).includes("GENERATED");
	const directoryResolved =
		!directory.loading &&
		directory.sources.length > 0 &&
		directory.sources.every((source) => source.schemaState === "RESOLVED");

	// Once the pinned field directory is known, unmapped target fields default to their same-name source field.
	const autoMappedKey = useRef("");
	useEffect(() => {
		if (!canEdit || sourceFreeOrchestration || !directoryResolved || draft.pipeline) return;
		const next = defaultNameMappings(
			draft.fields.map((field) => field.name.trim()).filter(Boolean),
			directory.sources,
			draft.fieldMappings,
		);
		if (!next) return;
		const key = JSON.stringify(next);
		if (autoMappedKey.current === key) return;
		autoMappedKey.current = key;
		onChange({ ...draft, fieldMappings: next });
	}, [canEdit, sourceFreeOrchestration, directoryResolved, directory.sources, draft, onChange]);

	const setMapping = (targetField: string, sourceField: string) => {
		const next = draft.fieldMappings.filter((mapping) => mapping.targetField !== targetField);
		if (sourceField.trim()) next.push({ sourceField, targetField });
		patch({ fieldMappings: next });
	};

	const setCast = (targetField: string, cast: ModelImplementationCastType | "") => {
		const next = { ...draft.casts };
		if (cast) next[targetField] = cast;
		else delete next[targetField];
		patch({ casts: next });
	};

	const setAggregation = (targetField: string, functionName: ModelImplementationAggregationFunction | "") => {
		const next = draft.aggregations.filter((aggregation) => aggregation.targetField !== targetField);
		if (functionName) {
			next.push({
				targetField,
				function: functionName,
				sourceField:
					draft.fieldMappings.find((mapping) => mapping.targetField === targetField)?.sourceField ||
					`${aliases[0] ? `src_${aliases[0].index}.` : ""}${targetField}`,
				distinct: false,
			});
		}
		patch({
			aggregations: next,
			fields: summaryMeasureFields({ ...draft, aggregations: next }),
			groupBy: functionName ? draft.groupBy.filter((field) => field !== targetField) : draft.groupBy,
		});
	};

	const updateAggregation = (targetField: string, next: Partial<ModelImplementationAggregation>) =>
		patch({
			aggregations: draft.aggregations.map((aggregation) =>
				aggregation.targetField === targetField ? { ...aggregation, ...next } : aggregation,
			),
		});

	const updateFilter = (index: number, next: Partial<ModelImplementationFilter>) =>
		patch({
			filters: draft.filters.map((filter, itemIndex) => (itemIndex === index ? { ...filter, ...next } : filter)),
		});

	const updateJoin = (inputIndex: number, next: Partial<ModelImplementationJoin>) => {
		const current = draft.joins.find((join) => join.inputIndex === inputIndex) || {
			inputIndex,
			type: "LEFT" as const,
			leftField: "",
			rightField: "",
		};
		patch({
			joins: [...draft.joins.filter((join) => join.inputIndex !== inputIndex), { ...current, ...next }].sort(
				(left, right) => left.inputIndex - right.inputIndex,
			),
		});
	};

	if (draft.pipeline && canEdit && !nestedBaseline) {
		return (
			<ModelTransformPipelineEditor
				draft={draft}
				context={context}
				sources={directory.sources}
				inputCount={aliases.length}
				sourceLoading={directory.loading}
				sourceError={directory.error}
				onRefreshSources={directory.refresh}
				onChange={onChange}
				onRestore={() => {
					const baseline = draft.pipeline?.nodes.find((node) => node.kind === "BASELINE");
					if (baseline && !sourceFreeOrchestration) {
						onChange({ ...baselineDraft(draft, baseline), fields: draft.fields });
						return;
					}
					if (sourceFreeOrchestration) {
						onChange({
							...draft,
							generationStrategyType: "SCHEMA_ONLY",
							pipeline: null,
							materialization: "table",
							loadStrategy: "FULL",
							partitionFields: "",
						});
						return;
					}
					onChange({ ...draft, pipeline: null });
				}}
				renderBaseline={(node, update) => (
					<ModelVisualTransformationFields
						draft={baselineDraft(draft, node)}
						context={context}
						onChange={(next) => update(baselineNode(node, next))}
						nestedBaseline
					/>
				)}
			/>
		);
	}
	const startOrchestrationPipeline = () => {
		setPipelineMessage("");
		let pipeline: ReturnType<typeof orchestrationStarterPipeline>;
		try {
			pipeline = orchestrationStarterPipeline(draft);
		} catch (error) {
			setPipelineMessage(error instanceof Error ? error.message : "当前配置无法初始化多步骤编排，请先补充模型字段");
			return;
		}
		onChange(
			activatePipeline(
				{
					...draft,
					implementationInputMode: "GENERATED",
					generationStrategyType: "PIPELINE_ORCHESTRATION",
					generationConfig: undefined,
					sourceRefs: [],
				},
				pipeline,
			),
		);
	};
	const startPipeline = () => {
		setPipelineMessage("");
		if (!aliases.length && supportsGeneratedMode) {
			startOrchestrationPipeline();
			return;
		}
		let pipeline: ReturnType<typeof legacyPipeline>;
		try {
			pipeline = legacyPipeline(draft);
		} catch (error) {
			setPipelineMessage(error instanceof Error ? error.message : "当前配置无法转换，原配置已保留");
			return;
		}
		onChange(activatePipeline(draft, pipeline));
	};

	const scrollToOutputSection = () => {
		const root =
			guideRef.current?.closest("form") ||
			guideRef.current?.closest(".dmx-workbench-editor") ||
			document;
		const target = root?.querySelector('[data-processing-section="output"]');
		target?.scrollIntoView({ block: "start", behavior: "smooth" });
	};

	if (sourceFreeOrchestration && !draft.pipeline && !nestedBaseline) {
		return (
			<div className="dmx-generated-guide dmx-workbench-editor__wide-field" data-processing-section="pipeline">
				<div className="dmx-generated-guide__head">
					<strong>多步骤独立编排尚未初始化</strong>
					<span className="dmx-generated-guide__badge">按模型生成 · 独立编排</span>
				</div>
				<p className="dmx-generated-guide__desc">
					当前策略允许在不预绑定输入源表的情况下，直接以独立查询（QUERY）、批量加载（BULK_LOAD）或脚本节点（SCRIPT）构建多步骤加工流程。
					{!namedFields.length ? "请先前往「业务字段」添加至少一个字段，再初始化编排画布。" : ""}
				</p>
				{pipelineMessage ? (
					<small className="dmx-workbench-editor__validation" role="alert">
						{pipelineMessage}
					</small>
				) : null}
				<div className="dmx-generated-guide__actions">
					<Button primary disabled={!namedFields.length} onClick={startOrchestrationPipeline}>
						初始化多步骤编排画布
					</Button>
				</div>
				{validationMessage ? (
					<small className="dmx-workbench-editor__validation" role="alert">
						{validationMessage}
					</small>
				) : null}
			</div>
		);
	}

	if (!canEdit) {
		if (draft.implementationInputMode === "GENERATED") {
			const isSchemaOnly = draft.generationStrategyType === "SCHEMA_ONLY";
			const isDateDim = draft.generationStrategyType === "DATE_DIMENSION";
			const hasNullableKeyConflict = isSchemaOnly && draft.fields.some((field) => field.role === "KEY" && field.nullable);
			const hasSchemaOnlyConflict =
				isSchemaOnly &&
				(hasNullableKeyConflict ||
					draft.materialization !== "table" ||
					draft.loadStrategy !== "FULL" ||
					Boolean(draft.partitionFields.trim()) ||
					draft.fieldMappings.length > 0 ||
					Object.keys(draft.casts).length > 0 ||
					draft.filters.length > 0 ||
					draft.deduplicateBy.length > 0 ||
					Boolean(draft.deduplication) ||
					Boolean(draft.fieldExpressions?.fields?.length) ||
					Boolean(draft.pipeline) ||
					draft.joins.length > 0 ||
					draft.groupBy.length > 0 ||
					draft.aggregations.length > 0);
			return (
				<div ref={guideRef} className="dmx-generated-guide dmx-workbench-editor__wide-field">
					<div className="dmx-generated-guide__head">
						<strong>按模型生成 · 下一步指引</strong>
						<span className="dmx-generated-guide__badge">
							{isSchemaOnly ? "仅建空表结构" : isDateDim ? "标准日期维度" : "待选择生成策略"}
						</span>
					</div>
					<p className="dmx-generated-guide__desc">
						{isSchemaOnly
							? "当前策略将直接依据「业务字段」与主键定义在目标库中创建空表，无需配置来源表映射、过滤、关联或聚合。"
							: isDateDim
								? "当前策略将按所选日期范围自动生成标准日期维度数据，无需配置来源表映射、过滤、关联或聚合。"
								: "请先在上方「生成策略」中选择具体生成方式（空表结构、标准日期维度或多步骤独立编排）。"}
					</p>
					{hasSchemaOnlyConflict ? (
						<div className="dmx-generated-guide__conflict" role="alert">
							<span>
								{hasNullableKeyConflict
									? "检测到主键字段允许为空或存在历史不兼容配置，与「仅创建表结构」冲突，一键修复后即可保存或切换代码模式。"
									: "检测到历史遗留的存储方式、分区或转换配置与「仅创建表结构」冲突，清理后即可保存或切换代码模式。"}
							</span>
							<Button
								onClick={() =>
									onChange({
										...draft,
										fields: hasNullableKeyConflict
											? draft.fields.map((field) => (field.role === "KEY" ? { ...field, nullable: false } : field))
											: draft.fields,
										materialization: "table",
										loadStrategy: "FULL",
										partitionFields: "",
										pipeline: null,
										fieldMappings: [],
										casts: {},
										fieldExpressions: null,
										filters: [],
										deduplicateBy: [],
										deduplication: null,
										joins: [],
										groupBy: [],
										aggregations: [],
									})
								}
							>
								一键清理不兼容配置
							</Button>
						</div>
					) : null}
					<ol className="dmx-generated-guide__steps">
						<li>
							<b>1. 核对字段与生成策略</b>
							<span>
								当前已定义 {namedFields.length} 个业务字段
								{namedFields.length === 0 ? "（请先前往「业务字段」补充字段）" : ""}。
							</span>
						</li>
						<li>
							<b>2. 确认目标与加载</b>
							<span>在下方「目标与加载」中确认产出表英文名（{draft.physicalName || "待填写"}）及存储方式。</span>
						</li>
						<li>
							<b>3. 提交配置并执行</b>
							<span>点击右上角「提交加工配置」保存，随后切换到「结构与运行」页签执行建表或生成数据。</span>
						</li>
					</ol>
					{pipelineMessage ? (
						<small className="dmx-workbench-editor__validation" role="alert">
							{pipelineMessage}
						</small>
					) : null}
					<div className="dmx-generated-guide__actions">
						<Button onClick={scrollToOutputSection}>定位到目标与加载</Button>
						{supportsPipeline ? (
							<Button primary onClick={startOrchestrationPipeline}>
								改用多步骤独立编排
							</Button>
						) : null}
					</div>
					{validationMessage ? (
						<small className="dmx-workbench-editor__validation" role="alert">
							{validationMessage}
						</small>
					) : null}
				</div>
			);
		}
		return (
			<div className="dmx-visual-transform dmx-workbench-editor__wide-field">
				<strong>可视化转换</strong>
				<small>当前模型保留原始代码；如需结构化调整，请先选择数据来源方式，或切换到代码模式。</small>
			</div>
		);
	}

	return (
		<div className="dmx-visual-transform dmx-workbench-editor__wide-field">
			<div className="dmx-visual-transform__heading">
				<div>
					<strong>可视化转换</strong>
				</div>
				<div className="dmx-visual-transform__heading-actions">
					{!nestedBaseline && supportsPipeline ? (
						<Button
							disabled={!namedFields.length || (!aliases.length && !supportsGeneratedMode)}
							title={
								!namedFields.length
									? "请先在「业务字段」中添加字段"
									: !aliases.length && supportsGeneratedMode
										? "未选择输入源表时将进入无绑定源的多步骤独立编排模式"
										: undefined
							}
							onClick={startPipeline}
						>
							使用多步骤加工
						</Button>
					) : null}
					<Button
						disabled={!aliases.length || !namedFields.length}
						onClick={() =>
							patch({
								fieldMappings: namedFields.map((field) => ({
									targetField: field.name,
									sourceField:
										uniqueSourceField(field.name, directory.sources) ||
										draft.fieldMappings.find((mapping) => mapping.targetField === field.name)?.sourceField ||
										field.name,
								})),
							})
						}
					>
						按名称一一映射
					</Button>
				</div>
			</div>

			{pipelineMessage ? <p role="alert">{pipelineMessage}</p> : null}
			<div className="dmx-visual-transform__aliases">
				{aliases.map((input) => (
					<span key={`${input.role}:${input.index}`}>
						<code>src_{input.index}</code> · {input.role} · {input.label}
					</span>
				))}
				{!aliases.length ? <small>请先选择基础来源或上游模型。</small> : null}
			</div>

			{directory.loading && <output>正在读取固定版本的来源字段…</output>}
			{directory.error && (
				<div role="alert" className="dmx-pipeline__error">
					<span>{directory.error}</span>
					<Button onClick={directory.refresh}>重试读取字段</Button>
				</div>
			)}
			{aliases.length > 1 ? (
				// S10DC-109: joins decide which inputs the field mappings can use, so they come first.
				<div className="dmx-visual-transform__block" data-processing-section="join">
					<strong>关联关系</strong>
					<small>每个附加输入必须连接到一个更早的输入；仅开放 INNER 和 LEFT。</small>
					{aliases.slice(1).map((input) => {
						const join = draft.joins.find((item) => item.inputIndex === input.index);
						return (
							<div className="dmx-visual-transform__join-row" key={input.index}>
								<code>src_{input.index}</code>
								<select
									aria-label={`关联类型 src_${input.index}`}
									onChange={(event) => updateJoin(input.index, { type: event.target.value as "INNER" | "LEFT" })}
									value={join?.type || "LEFT"}
								>
									<option value="LEFT">LEFT</option>
									<option value="INNER">INNER</option>
								</select>
								<ModelSourceFieldInput
									label={`左关联字段 src_${input.index}`}
									value={join?.leftField || ""}
									onChange={(value) => updateJoin(input.index, { leftField: value })}
									sources={directory.sources}
									labels={sourceLabels}
								/>
								<span>=</span>
								<ModelSourceFieldInput
									label={`右关联字段 src_${input.index}`}
									value={join?.rightField || ""}
									onChange={(value) => updateJoin(input.index, { rightField: value })}
									sources={directory.sources}
									labels={sourceLabels}
								/>
							</div>
						);
					})}
				</div>
			) : null}

			<div className="dmx-visual-transform__table-wrap" data-processing-section="mapping">
				<table className="dmx-visual-transform__table">
					<thead>
						<tr>
							<th>目标字段</th>
							<th>来源字段</th>
							<th>类型转换</th>
							<th>字段清洗</th>
							<th>去重键</th>
							<th>分组字段</th>
							<th>聚合</th>
							<th>聚合来源</th>
						</tr>
					</thead>
					<tbody>
						{namedFields.map((field) => {
							const mapping = draft.fieldMappings.find((item) => item.targetField === field.name);
							const aggregation = draft.aggregations.find((item) => item.targetField === field.name);
							return (
								<tr key={field.name}>
									<td>
										<strong>{field.name}</strong>
										<small>{field.dataType}</small>
									</td>
									<td>
										<ModelSourceFieldInput
											label={`来源字段 ${field.name}`}
											value={mapping?.sourceField || ""}
											onChange={(value) => setMapping(field.name, value)}
											sources={directory.sources}
											labels={sourceLabels}
											selectWhenResolved
										/>
									</td>
									<td>
										<select
											aria-label={`类型转换 ${field.name}`}
											onChange={(event) => setCast(field.name, event.target.value as ModelImplementationCastType | "")}
											value={draft.casts[field.name] || ""}
										>
											<option value="">不转换</option>
											{CAST_TYPES.map((type) => (
												<option key={type.value} value={type.value}>
													{type.label}
												</option>
											))}
										</select>
									</td>
									<td>
										<ModelFieldCleaning
											draft={draft}
											fieldName={field.name}
											capabilities={context.implementationCapabilities}
											onChange={onChange}
										/>
									</td>
									<td>
										<input
											aria-label={`去重键 ${field.name}`}
											checked={draft.deduplicateBy.includes(field.name)}
											disabled={Boolean(draft.aggregations.length)}
											onChange={(event) =>
												patch({
													deduplicateBy: event.target.checked
														? [...draft.deduplicateBy, field.name]
														: draft.deduplicateBy.filter((item) => item !== field.name),
												})
											}
											type="checkbox"
										/>
									</td>
									<td>
										<input
											aria-label={`分组字段 ${field.name}`}
											checked={draft.groupBy.includes(field.name)}
											onChange={(event) =>
												patch({
													groupBy: event.target.checked
														? [...draft.groupBy, field.name]
														: draft.groupBy.filter((item) => item !== field.name),
													aggregations: event.target.checked
														? draft.aggregations.filter((item) => item.targetField !== field.name)
														: draft.aggregations,
												})
											}
											type="checkbox"
										/>
									</td>
									<td>
										<select
											aria-label={`聚合函数 ${field.name}`}
											onChange={(event) =>
												setAggregation(field.name, event.target.value as ModelImplementationAggregationFunction | "")
											}
											value={aggregation?.function || ""}
										>
											<option value="">不聚合</option>
											{AGGREGATION_FUNCTIONS.map((item) => (
												<option key={item.value} value={item.value}>
													{item.label}
												</option>
											))}
										</select>
										{aggregation?.function === "COUNT" ? (
											<label className="dmx-visual-transform__distinct">
												<input
													aria-label={`聚合去重 ${field.name}`}
													checked={aggregation.distinct}
													onChange={(event) => updateAggregation(field.name, { distinct: event.target.checked })}
													type="checkbox"
												/>
												去重
											</label>
										) : null}
									</td>
									<td>
										<ModelSourceFieldInput
											label={`聚合来源 ${field.name}`}
											value={aggregation?.sourceField || ""}
											onChange={(value) => updateAggregation(field.name, { sourceField: value })}
											sources={directory.sources}
											labels={sourceLabels}
											disabled={!aggregation}
										/>
									</td>
								</tr>
							);
						})}
					</tbody>
				</table>
			</div>

			<div className="dmx-visual-transform__block" data-processing-section="filter">
				<div className="dmx-visual-transform__heading">
					<div>
						<strong>过滤条件</strong>
					</div>
					<Button
						disabled={!draft.fields.length}
						onClick={() =>
							patch({
								filters: [
									...draft.filters,
									{ field: draft.fields[0]?.name || "", operator: "EQ", valueType: "STRING", value: "" },
								],
							})
						}
					>
						添加条件
					</Button>
				</div>
				{draft.filters.map((filter, index) => {
					const valueDisabled = filter.operator === "IS_NULL" || filter.operator === "IS_NOT_NULL";
					return (
						<div className="dmx-visual-transform__filter-row" key={`${index}:${filter.field}`}>
							<input
								aria-label={`过滤字段 ${index + 1}`}
								onChange={(event) => updateFilter(index, { field: event.target.value })}
								placeholder="目标字段或 src_0.source_field"
								value={filter.field}
							/>
							<select
								aria-label={`过滤操作符 ${index + 1}`}
								onChange={(event) => {
									const operator = event.target.value as ModelImplementationFilterOperator;
									updateFilter(index, {
										operator,
										value: parseFilterValue(filter.valueType, operator, filterValueText(filter)),
									});
								}}
								value={filter.operator}
							>
								{FILTER_OPERATORS.map((operator) => (
									<option key={operator.value} value={operator.value}>
										{operator.label}
									</option>
								))}
							</select>
							<select
								aria-label={`过滤值类型 ${index + 1}`}
								onChange={(event) => {
									const valueType = event.target.value as ModelImplementationFilterValueType;
									updateFilter(index, { valueType, value: defaultFilterValue(valueType) });
								}}
								value={filter.valueType}
							>
								{FILTER_VALUE_TYPES.map((valueType) => (
									<option key={valueType.value} value={valueType.value}>
										{valueType.label}
									</option>
								))}
							</select>
							<input
								aria-label={`过滤值 ${index + 1}`}
								disabled={valueDisabled}
								onChange={(event) =>
									updateFilter(index, {
										value: parseFilterValue(filter.valueType, filter.operator, event.target.value),
									})
								}
								placeholder={["IN", "NOT_IN", "BETWEEN"].includes(filter.operator) ? "以逗号分隔" : "过滤值"}
								value={filterValueText(filter)}
							/>
							<Button
								danger
								onClick={() => patch({ filters: draft.filters.filter((_, itemIndex) => itemIndex !== index) })}
							>
								删除
							</Button>
						</div>
					);
				})}
				{!draft.filters.length ? <small>未配置过滤条件。</small> : null}
			</div>

			<ModelDeduplicationFields
				draft={draft}
				supported={context.implementationCapabilities.settingKeys.includes("deduplication")}
				onChange={onChange}
			/>
			{validationMessage ? (
				<small className="dmx-workbench-editor__validation" role="alert">
					{validationMessage}
				</small>
			) : null}
		</div>
	);
}
