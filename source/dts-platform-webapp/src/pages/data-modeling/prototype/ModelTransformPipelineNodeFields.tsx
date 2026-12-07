import { type ReactNode, useState } from "react";
import type { ModelInputFieldSource } from "@/api/modelInputInspectionApi";
import { ModelFieldCleaning } from "./ModelFieldCleaning";
import { Button } from "./PrototypePrimitives";
import type { expressionFromSteps } from "./services/modelFieldExpressions";
import {
	type PipelineNode,
	type PipelineRow,
	pipelineFields,
	pipelineRows,
	pipelineStrings,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
import type { ModelSpecDraft, ModelWorkbenchContext } from "./services/modelWorkbenchService";

// UI identity stays outside the implementation JSON and its semantic checksum.
const rowKeys = new WeakMap<PipelineRow, string>();
let rowSequence = 0;
function rowKey(row: PipelineRow): string {
	let key = rowKeys.get(row);
	if (!key) {
		key = `pipeline-row-${++rowSequence}`;
		rowKeys.set(row, key);
	}
	return key;
}
function withRowKey(previous: PipelineRow, next: PipelineRow): PipelineRow {
	rowKeys.set(next, rowKey(previous));
	return next;
}

type Column = { key: string; label: string; options?: string[] | ((row: PipelineRow) => string[]); numeric?: boolean };
const string = (value: unknown) =>
	typeof value === "string" || typeof value === "number" || typeof value === "boolean" ? String(value) : "";
const parsedFilter = (row: PipelineRow, value: string): unknown => {
	const scalar = (text: string) =>
		row.valueType === "NUMBER"
			? text.trim()
			: row.valueType === "BOOLEAN" && ["true", "false"].includes(text.trim().toLowerCase())
				? text.trim().toLowerCase() === "true"
				: text;
	return ["IN", "NOT_IN", "BETWEEN"].includes(string(row.operator))
		? value.split(",").map((v) => scalar(v.trim()))
		: scalar(value);
};
function Rows({
	label,
	value,
	columns,
	add,
	onChange,
}: {
	label: string;
	value: PipelineRow[];
	columns: Column[];
	add: () => PipelineRow;
	onChange: (rows: PipelineRow[]) => void;
}) {
	return (
		<div className="dmx-pipeline__rows">
			<div className="dmx-pipeline__rows-header">
				<strong>{label}</strong>
				<Button onClick={() => onChange([...value, add()])} disabled={value.length >= 200}>
					添加{label}
				</Button>
			</div>
			<div className="dmx-visual-transform__table-wrap">
				<table className="dmx-visual-transform__table">
					<thead>
						<tr>
							{columns.map((c) => (
								<th key={c.key}>{c.label}</th>
							))}
							<th>操作</th>
						</tr>
					</thead>
					<tbody>
						{value.map((row, index) => (
							<tr key={rowKey(row)}>
								{columns.map((c) => {
									const options = typeof c.options === "function" ? c.options(row) : c.options;
									const current =
										c.key === "value" && Array.isArray(row.value) ? row.value.join(",") : string(row[c.key]);
									const change = (next: string) => {
										const updated = withRowKey(row, {
											...row,
											[c.key]:
												c.key === "value" ? parsedFilter(row, next) : c.numeric && next !== "" ? Number(next) : next,
										});
										onChange(value.map((v, i) => (i === index ? updated : v)));
									};
									return (
										<td key={c.key}>
											{options ? (
												<select
													aria-label={`${label} ${index + 1} ${c.label}`}
													value={current}
													onChange={(e) => change(e.target.value)}
												>
													<option value="">请选择</option>
													{current && !options.includes(current) ? (
														<option value={current}>{current}（待核对）</option>
													) : null}
													{options.map((v) => (
														<option key={v} value={v}>
															{v}
														</option>
													))}
												</select>
											) : (
												<input
													aria-label={`${label} ${index + 1} ${c.label}`}
													value={current}
													type={c.numeric ? "number" : "text"}
													onChange={(e) => change(e.target.value)}
												/>
											)}
										</td>
									);
								})}
								<td>
									<Button danger onClick={() => onChange(value.filter((_, i) => i !== index))}>
										删除行
									</Button>
								</td>
							</tr>
						))}
					</tbody>
				</table>
			</div>
		</div>
	);
}
function Names({
	label,
	value,
	options,
	onChange,
}: {
	label: string;
	value: string[];
	options: string[];
	onChange: (value: string[]) => void;
}) {
	const choices = [...new Set([...options, ...value])];
	return (
		<fieldset className="dmx-pipeline__choices">
			<legend>{label}</legend>
			{choices.length ? (
				<div className="dmx-pipeline__choices-list">
					{choices.map((name) => (
						<label className="dmx-pipeline__choice" key={name}>
							<input
								type="checkbox"
								checked={value.includes(name)}
								onChange={(e) => onChange(e.target.checked ? [...value, name] : value.filter((v) => v !== name))}
							/>
							<span>
								{name}
								{options.includes(name) ? "" : "（输入中未找到）"}
							</span>
						</label>
					))}
				</div>
			) : (
				<small>当前输入尚未声明字段。</small>
			)}
		</fieldset>
	);
}
type Props = {
	node: PipelineNode;
	pipeline: TransformPipeline;
	draft: ModelSpecDraft;
	context: ModelWorkbenchContext;
	sources: ModelInputFieldSource[];
	onChange: (node: PipelineNode) => void;
	renderBaseline: (node: PipelineNode, onChange: (node: PipelineNode) => void) => ReactNode;
};
export function ModelTransformPipelineNodeFields({
	node,
	pipeline,
	draft,
	context,
	sources,
	onChange,
	renderBaseline,
}: Props) {
	const [editingBaseline, setEditingBaseline] = useState(false);

	const config = node.config;
	const patch = (next: Record<string, unknown>) => onChange({ ...node, config: { ...config, ...next } });
	const fields = (index = 0) => pipelineFields(pipeline, node.inputs[index] || "");
	const names = (index = 0) => fields(index).map((f) => f.name);
	const rows = (key: string) => pipelineRows(node, key);
	const update = (key: string) => (value: PipelineRow[]) => patch({ [key]: value });
	const order = (
		<Rows
			label="排序字段"
			value={rows("orderBy")}
			columns={[
				{ key: "field", label: "字段", options: names() },
				{ key: "direction", label: "方向", options: ["ASC", "DESC"] },
				{ key: "nulls", label: "空值位置", options: ["FIRST", "LAST"] },
			]}
			add={() => ({ field: "", direction: "DESC", nulls: "LAST" })}
			onChange={update("orderBy")}
		/>
	);
	if (node.kind === "BASELINE")
		return (
			<div className="dmx-pipeline__section">
				<p className="dmx-pipeline__intro">保留原加工配置的映射、清洗、过滤、关联、聚合和去重顺序，后续步骤读取它的完整输出。</p>
				<div className="dmx-pipeline__rows-footer">
					<Button onClick={() => setEditingBaseline((v) => !v)}>
						{editingBaseline ? "收起原加工配置" : "编辑原加工配置"}
					</Button>
				</div>
				{editingBaseline ? renderBaseline(node, onChange) : null}
			</div>
		);
	if (node.kind === "SOURCE") {
		const selected = sources.find((source) => source.index === Number(config.inputIndex));
		return (
			<div className="dmx-pipeline__section">
				<label className="dmx-pipeline__field">
					<span>已选来源序号</span>
					<div className="dmx-pipeline__field-row">
						<select value={string(config.inputIndex)} onChange={(e) => patch({ inputIndex: Number(e.target.value) })}>
							{sources.map((source) => (
								<option key={source.index} value={source.index}>
									{source.alias}
								</option>
							))}
						</select>
						<Button
							disabled={!selected || selected.schemaState !== "RESOLVED"}
							onClick={() =>
								patch({
									fields: selected?.fields.map((f) => ({ name: f.name, sourceField: f.name, dataType: f.dataType })) || [],
								})
							}
						>
							使用来源字段
						</Button>
					</div>
				</label>
				<Rows
					label="来源字段"
					value={rows("fields")}
					columns={[
						{ key: "name", label: "步骤字段名" },
						{ key: "sourceField", label: "来源字段", options: selected?.fields.map((f) => f.name) || [] },
						{ key: "dataType", label: "声明类型" },
					]}
					add={() => ({ name: "", sourceField: "", dataType: "STRING" })}
					onChange={update("fields")}
				/>
				<small>字段来自固定来源的元数据，声明类型不等于已验证业务数据。</small>
			</div>
		);
	}
	if (node.kind === "MAP") {
		return (
			<div className="dmx-pipeline__section">
				<Rows
					label="映射字段"
					value={rows("fields")}
					columns={[
						{ key: "name", label: "输出字段" },
						{ key: "sourceField", label: "输入字段", options: names() },
						{ key: "dataType", label: "输出类型" },
					]}
					add={() => ({ name: "", sourceField: "", dataType: "STRING", expression: { kind: "INPUT" } })}
					onChange={update("fields")}
				/>
				{rows("fields").map((row, index) => {
					if (!row.name) return null;
					const name = String(row.name);
					const virtual = {
						...draft,
						pipeline: null,
						aggregations: [],
						casts: {},
						fields: [
							{
								...(draft.fields.find((f) => f.name === name) || { nullable: true, role: "ATTRIBUTE" as const }),
								name,
								dataType: String(row.dataType || "STRING"),
							},
						],
						fieldMappings: [{ targetField: name, sourceField: String(row.sourceField || "") }],
						fieldExpressions: {
							version: 1 as const,
							fields: [{ targetField: name, expression: row.expression as ReturnType<typeof expressionFromSteps> }],
						},
					};
					return (
						<ModelFieldCleaning
							key={rowKey(row)}
							draft={virtual}
							fieldName={name}
							capabilities={context.implementationCapabilities}
							onChange={(next) => {
								const expression = next.fieldExpressions?.fields.find((f) => f.targetField === name)?.expression || {
									kind: "INPUT",
								};
								update("fields")(
									rows("fields").map((value, i) => (i === index ? withRowKey(value, { ...value, expression }) : value)),
								);
							}}
						/>
					);
				})}
				<small>先执行各字段的清洗表达式，再显式转换为本步骤的输出类型；无清洗时也保留明确类型转换。</small>
			</div>
		);
	}
	if (node.kind === "FILTER")
		return (
			<Rows
				label="过滤条件"
				value={rows("filters")}
				columns={[
					{ key: "field", label: "字段", options: names() },
					{
						key: "operator",
						label: "条件",
						options: ["EQ", "NE", "GT", "GTE", "LT", "LTE", "IN", "NOT_IN", "IS_NULL", "IS_NOT_NULL", "BETWEEN"],
					},
					{ key: "valueType", label: "值类型", options: ["STRING", "NUMBER", "BOOLEAN", "DATE", "TIMESTAMP"] },
					{ key: "value", label: "值（列表用逗号分隔）" },
				]}
				add={() => ({ field: "", operator: "EQ", valueType: "STRING", value: "" })}
				onChange={update("filters")}
			/>
		);
	if (node.kind === "DEDUP")
		return (
			<div className="dmx-pipeline__section">
				<Names
					label="分组去重键"
					value={pipelineStrings(node, "partitionBy")}
					options={names()}
					onChange={(partitionBy) => patch({ partitionBy })}
				/>
				{order}
				<Names
					label="稳定排序字段"
					value={pipelineStrings(node, "tieBreakers")}
					options={names()}
					onChange={(tieBreakers) => patch({ tieBreakers })}
				/>
				<small>保留排序第一行。稳定排序字段应能唯一标识输入行；相同优先级的内容冲突仍需单独核对。</small>
			</div>
		);
	if (node.kind === "JOIN")
		return (
			<div className="dmx-pipeline__section">
				<label className="dmx-pipeline__field">
					<span>关联方式</span>
					<select value={string(config.type)} onChange={(e) => patch({ type: e.target.value })}>
						<option value="INNER">内关联</option>
						<option value="LEFT">左关联</option>
					</select>
				</label>
				<Rows
					label="关联键"
					value={rows("conditions")}
					columns={[
						{ key: "leftField", label: "左侧字段", options: names(0) },
						{ key: "rightField", label: "右侧字段", options: names(1) },
					]}
					add={() => ({ leftField: "", rightField: "" })}
					onChange={update("conditions")}
				/>
				<Rows
					label="关联输出"
					value={rows("fields")}
					columns={[
						{ key: "name", label: "输出字段" },
						{ key: "side", label: "来源侧", options: ["LEFT", "RIGHT"] },
						{ key: "field", label: "来源字段", options: (row) => names(row.side === "RIGHT" ? 1 : 0) },
					]}
					add={() => ({ name: "", side: "LEFT", field: "" })}
					onChange={update("fields")}
				/>
				<small>重复关联键可能放大行数；关联关系不自动证明维度唯一或事实粒度正确。</small>
			</div>
		);
	if (node.kind === "AGGREGATE")
		return (
			<div className="dmx-pipeline__section">
				<Names
					label="分组字段"
					value={pipelineStrings(node, "groupBy")}
					options={names()}
					onChange={(groupBy) => patch({ groupBy })}
				/>
				<Rows
					label="聚合字段"
					value={rows("aggregations")}
					columns={[
						{ key: "name", label: "输出字段" },
						{ key: "function", label: "函数", options: ["SUM", "COUNT", "COUNT_DISTINCT", "MIN", "MAX", "AVG"] },
						{
							key: "sourceField",
							label: "输入字段",
							options: (row) => (row.function === "COUNT" ? ["*", ...names()] : names()),
						},
					]}
					add={() => ({ name: "", function: "COUNT", sourceField: "*" })}
					onChange={update("aggregations")}
				/>
			</div>
		);
	if (node.kind === "UNION")
		return (
			<div className="dmx-pipeline__section">
				<label className="dmx-pipeline__field">
					<span>重复行</span>
					<select value={String(config.all)} onChange={(e) => patch({ all: e.target.value === "true" })}>
						<option value="true">全部保留（UNION ALL）</option>
						<option value="false">按完整输出行去重（UNION）</option>
					</select>
				</label>
				<label className="dmx-pipeline__field">
					<span>缺少同名字段</span>
					<select value={string(config.missingFields)} onChange={(e) => patch({ missingFields: e.target.value })}>
						<option value="REJECT">拒绝合并</option>
						<option value="NULL">以对应类型的空值补齐</option>
					</select>
				</label>
				<small>按字段名对齐，类型不兼容时拒绝；最终结果的读取顺序需另行指定。</small>
			</div>
		);
	if (node.kind === "WINDOW")
		return (
			<div className="dmx-pipeline__section">
				<Names
					label="窗口分组"
					value={pipelineStrings(node, "partitionBy")}
					options={names()}
					onChange={(partitionBy) => patch({ partitionBy })}
				/>
				{order}
				<Names
					label="稳定排序字段"
					value={pipelineStrings(node, "tieBreakers")}
					options={names()}
					onChange={(tieBreakers) => patch({ tieBreakers })}
				/>
				<label className="dmx-pipeline__field">
					<span>计算范围</span>
					<select value={string(config.frame)} onChange={(e) => patch({ frame: e.target.value })}>
						<option value="RUNNING_ROWS">从分组开始到当前行</option>
						<option value="WHOLE_PARTITION">整个分组</option>
					</select>
				</label>
				<Rows
					label="窗口字段"
					value={rows("columns")}
					columns={[
						{ key: "name", label: "输出字段" },
						{ key: "function", label: "函数", options: ["ROW_NUMBER", "RANK", "DENSE_RANK", "SUM", "AVG"] },
						{
							key: "sourceField",
							label: "输入字段（排名留空）",
							options: (row) => (["SUM", "AVG"].includes(String(row.function)) ? names() : []),
						},
					]}
					add={() => ({ name: "", function: "ROW_NUMBER", sourceField: "" })}
					onChange={update("columns")}
				/>
				<small>行号需要稳定排序字段；排名保留业务排序的并列含义，不额外用稳定字段拆开并列。</small>
			</div>
		);
	if (node.kind === "SORT") {
		const limitVal = typeof config.limit === "number" ? String(config.limit) : "";
		return (
			<div className="dmx-pipeline__section">
				{order}
				<label className="dmx-pipeline__field">
					<span>结果行数上限（LIMIT，留空表示不限制）</span>
					<input
						type="number"
						min={1}
						max={1000000}
						placeholder="留空不限制"
						value={limitVal}
						onChange={(e) => {
							const raw = e.target.value.trim();
							if (!raw) {
								const nextConfig = { ...config };
								delete nextConfig.limit;
								onChange({ ...node, config: nextConfig });
								return;
							}
							const parsed = Number(raw);
							if (Number.isFinite(parsed) && parsed >= 1) {
								patch({ limit: Math.min(1000000, Math.trunc(parsed)) });
							}
						}}
					/>
				</label>
				<small>按指定字段和空值顺序排序，可选限制输出前 N 行。</small>
			</div>
		);
	}
	if (node.kind === "SPLIT") {
		const mode = string(config.mode) === "BRANCH_SPLIT" ? "BRANCH_SPLIT" : "COLUMN_SPLIT";
		const inputNames = names();
		const switchMode = (nextMode: string) => {
			if (nextMode === "BRANCH_SPLIT") {
				onChange({
					...node,
					config: {
						mode: "BRANCH_SPLIT",
						branches: [
							{
								key: "branch_1",
								filters: [{ field: inputNames[0] || "", operator: "EQ", valueType: "STRING", value: "" }],
							},
						],
						selectedBranch: "branch_1",
					},
				});
			} else {
				onChange({
					...node,
					config: {
						mode: "COLUMN_SPLIT",
						sourceField: inputNames[0] || "",
						delimiter: ",",
						targets: ["part_1", "part_2"],
						keepSource: true,
					},
				});
			}
		};

		if (mode === "BRANCH_SPLIT") {
			const branches = rows("branches");
			const branchKeys = branches.map((b) => string(b.key)).filter(Boolean);
			const selectedBranch = string(config.selectedBranch) || branchKeys[0] || "";
			const updateBranches = (nextBranches: PipelineRow[]) => {
				const nextKeys = nextBranches.map((b) => string(b.key)).filter(Boolean);
				const nextSelected =
					selectedBranch === "ELSE" || nextKeys.includes(selectedBranch) ? selectedBranch : nextKeys[0] || "";
				patch({ branches: nextBranches, selectedBranch: nextSelected });
			};
			return (
				<div className="dmx-pipeline__section">
					<label className="dmx-pipeline__field">
						<span>拆分模式</span>
						<select value={mode} onChange={(e) => switchMode(e.target.value)}>
							<option value="COLUMN_SPLIT">列拆分（按分隔符拆为多列）</option>
							<option value="BRANCH_SPLIT">条件分支拆分（按条件分流）</option>
						</select>
					</label>
					<label className="dmx-pipeline__field">
						<span>当前输出分支</span>
						<select value={selectedBranch} onChange={(e) => patch({ selectedBranch: e.target.value })}>
							{branchKeys.map((bk) => (
								<option key={bk} value={bk}>
									{bk}
								</option>
							))}
							<option value="ELSE">ELSE（其余未命中行）</option>
						</select>
					</label>
					{branches.map((branch, branchIdx) => {
						const branchFilters = Array.isArray(branch.filters) ? (branch.filters as PipelineRow[]) : [];
						return (
							<div key={rowKey(branch)} className="dmx-pipeline__section-card">
								<label className="dmx-pipeline__field">
									<span>分支标识</span>
									<div className="dmx-pipeline__field-row">
										<input
											aria-label={`分支 ${branchIdx + 1} 标识`}
											value={string(branch.key)}
											onChange={(e) => {
												const nextKey = e.target.value;
												const updated = withRowKey(branch, { ...branch, key: nextKey });
												updateBranches(branches.map((b, i) => (i === branchIdx ? updated : b)));
											}}
										/>
										{branches.length > 1 ? (
											<Button danger onClick={() => updateBranches(branches.filter((_, i) => i !== branchIdx))}>
												删除分支
											</Button>
										) : null}
									</div>
								</label>
								<Rows
									label="分支过滤条件"
									value={branchFilters}
									columns={[
										{ key: "field", label: "字段", options: inputNames },
										{
											key: "operator",
											label: "条件",
											options: [
												"EQ",
												"NE",
												"GT",
												"GTE",
												"LT",
												"LTE",
												"IN",
												"NOT_IN",
												"IS_NULL",
												"IS_NOT_NULL",
												"BETWEEN",
											],
										},
										{
											key: "valueType",
											label: "值类型",
											options: ["STRING", "NUMBER", "BOOLEAN", "DATE", "TIMESTAMP"],
										},
										{ key: "value", label: "值（列表用逗号分隔）" },
									]}
									add={() => ({ field: inputNames[0] || "", operator: "EQ", valueType: "STRING", value: "" })}
									onChange={(nextFilters) => {
										const updated = withRowKey(branch, { ...branch, filters: nextFilters });
										updateBranches(branches.map((b, i) => (i === branchIdx ? updated : b)));
									}}
								/>
							</div>
						);
					})}
					<div className="dmx-pipeline__rows-footer">
						<Button
							disabled={branches.length >= 8}
							onClick={() => {
								const nextKey = `branch_${branches.length + 1}`;
								updateBranches([
									...branches,
									{
										key: nextKey,
										filters: [{ field: inputNames[0] || "", operator: "EQ", valueType: "STRING", value: "" }],
									},
								]);
							}}
						>
							添加分支
						</Button>
					</div>
					<small>按分支过滤条件分流输出，选择 ELSE 可输出所有分支均未命中的剩余行。</small>
				</div>
			);
		}

		const targets = pipelineStrings(node, "targets");
		const keepSource = config.keepSource !== false;
		return (
			<div className="dmx-pipeline__section">
				<label className="dmx-pipeline__field">
					<span>拆分模式</span>
					<select value={mode} onChange={(e) => switchMode(e.target.value)}>
						<option value="COLUMN_SPLIT">列拆分（按分隔符拆为多列）</option>
						<option value="BRANCH_SPLIT">条件分支拆分（按条件分流）</option>
					</select>
				</label>
				<label className="dmx-pipeline__field">
					<span>源拆分字段</span>
					<select value={string(config.sourceField)} onChange={(e) => patch({ sourceField: e.target.value })}>
						<option value="">请选择</option>
						{string(config.sourceField) && !inputNames.includes(string(config.sourceField)) ? (
							<option value={string(config.sourceField)}>{string(config.sourceField)}（待核对）</option>
						) : null}
						{inputNames.map((n) => (
							<option key={n} value={n}>
								{n}
							</option>
						))}
					</select>
				</label>
				<label className="dmx-pipeline__field">
					<span>分隔符</span>
					<input
						maxLength={16}
						value={string(config.delimiter)}
						placeholder="例如 , 或 |"
						onChange={(e) => patch({ delimiter: e.target.value })}
					/>
				</label>
				<label className="dmx-pipeline__checkbox">
					<input
						type="checkbox"
						checked={keepSource}
						onChange={(e) => patch({ keepSource: e.target.checked })}
					/>
					<span>保留原拆分字段</span>
				</label>
				<div className="dmx-pipeline__section-card">
					<div className="dmx-pipeline__rows-header">
						<strong>拆分输出列（最多 16 列）</strong>
						<Button
							disabled={targets.length >= 16}
							onClick={() => patch({ targets: [...targets, `part_${targets.length + 1}`] })}
						>
							添加输出列
						</Button>
					</div>
					<div className="dmx-pipeline__section">
						{targets.map((targetName, idx) => (
							// biome-ignore lint/suspicious/noArrayIndexKey: positional split_part index determines output segment order.
							<div key={idx} className="dmx-pipeline__field-row">
								<span style={{ whiteSpace: "nowrap", fontSize: 12.5, color: "#475569" }}>第 {idx + 1} 段</span>
								<input
									aria-label={`拆分输出列 ${idx + 1}`}
									value={targetName}
									placeholder={`part_${idx + 1}`}
									onChange={(e) =>
										patch({ targets: targets.map((v, i) => (i === idx ? e.target.value : v)) })
									}
								/>
								{targets.length > 1 ? (
									<Button danger onClick={() => patch({ targets: targets.filter((_, i) => i !== idx) })}>
										删除列
									</Button>
								) : null}
							</div>
						))}
					</div>
				</div>
				<small>按分隔符将源字段拆分为多个文本列（PostgreSQL split_part），空片段转为 NULL。</small>
			</div>
		);
	}
	if (node.kind === "TARGET")
		return (
			<div className="dmx-pipeline__section">
				<Names
					label="输出字段"
					value={pipelineStrings(node, "fields")}
					options={names()}
					onChange={(fields) => patch({ fields })}
				/>
				<small>输出字段与模型设计一致；产出表、存储方式和加载策略沿用上方配置。保存步骤不会部署结构或计算数据。</small>
			</div>
		);
	return <p className="dmx-pipeline__inline-note">当前客户端尚不支持编辑此步骤，原配置已保留。</p>;
}
