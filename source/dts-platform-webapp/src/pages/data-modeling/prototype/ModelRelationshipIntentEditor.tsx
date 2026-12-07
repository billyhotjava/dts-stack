import { useEffect, useState } from "react";
import { useNavigate } from "react-router";
import {
	isModelSpecReferenceTargetAllowed,
	type ModelSpecView,
} from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button } from "./PrototypePrimitives";
import { modelInputIds, reconcileModelInputIdentity } from "./services/modelInputIdentity";
import type { ModelRelationshipIntent } from "./services/modelRelationshipIntents";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

type Props = {
	draft: ModelSpecDraft;
	models: ModelSpecView[];
	readOnly?: boolean;
	onChange: (draft: ModelSpecDraft) => void;
};

function RelationshipRow({
	intent,
	draft,
	models,
	readOnly,
	onChange,
	replace,
}: Props & {
	intent: ModelRelationshipIntent;
	replace: (intent: ModelRelationshipIntent | null) => void;
}) {
	const navigate = useNavigate();
	const [joinType, setJoinType] = useState<"LEFT" | "INNER">("LEFT");
	const [confirmed, setConfirmed] = useState(false);
	useEffect(() => {
		setConfirmed(false);
	}, [intent, draft.grainStatement, draft.fieldMappings, joinType]);
	const dimension = models.find(
		(model) =>
			model.id === intent.dimensionModelSpecId &&
			model.revision === intent.dimensionRevision &&
			model.checksum === intent.dimensionChecksum,
	);
	const inputIndex = modelInputIds(draft).indexOf(`model:${intent.dimensionModelSpecId}`);
	const declaredInput =
		draft.implementationInputMode === "UPSTREAM_MODEL" &&
		draft.dependsOn.some(
			(ref) => ref.modelSpecId === intent.dimensionModelSpecId && ref.revision === intent.dimensionRevision,
		);
	const pair = intent.keys[0];
	const mapping = pair
		? (draft.fieldMappings.find((row) => row.targetField === pair.factField)?.sourceField ?? "")
		: "";
	const sourceMatch = /^src_(\d+)\.[A-Za-z_][A-Za-z0-9_]*$/.exec(mapping);
	const fact = draft.fields.find((field) => field.name === pair?.factField);
	const target = dimension?.fields.find((field) => field.name === pair?.dimensionField);
	const canJoin =
		!readOnly &&
		dimension &&
		!draft.pipeline &&
		intent.keys.length === 1 &&
		inputIndex > 0 &&
		sourceMatch &&
		Number(sourceMatch[1]) < inputIndex &&
		fact &&
		target &&
		fact.dataType === target.dataType &&
		draft.grainStatement.trim() &&
		confirmed;
	const patch = (value: Partial<ModelRelationshipIntent>) => replace({ ...intent, ...value });
	return (
		<section className="dmx-relationship-intent-card">
			<div className="dmx-relationship-intent-card__head">
				<strong>
					{dimension?.name ?? "历史或当前不可见维度"} · 设计 V{intent.dimensionRevision}
				</strong>
				<Button
					onClick={() =>
						navigate(
							`/data-modeling/dimensions/workbench?${new URLSearchParams({ modelSpecId: intent.dimensionModelSpecId, revision: String(intent.dimensionRevision) })}`,
						)
					}
				>
					查看维度设计
				</Button>
			</div>
			<fieldset disabled={readOnly}>
				<legend>
					{dimension?.name ?? "历史或当前不可见维度"} · 设计 V{intent.dimensionRevision}
				</legend>
				{!dimension ? (
					<p role="status">已保留原维度修订。当前列表缺少该修订，不能用最新字段替代；可查看历史设计或重新选择关系。</p>
				) : null}
				<label>
					关系基数{" "}
					<select
						aria-label="关系基数"
						value={intent.cardinality}
						onChange={(event) => patch({ cardinality: event.target.value as ModelRelationshipIntent["cardinality"] })}
					>
						<option value="MANY_TO_ONE">多对一</option>
						<option value="ONE_TO_ONE">一对一</option>
						<option value="ONE_TO_MANY">一对多</option>
					</select>
				</label>
				{intent.cardinality === "ONE_TO_MANY" ? (
					<p role="alert">一对多关联可能扩大事实行数并重复汇总，请核对输出粒度与指标口径。</p>
				) : null}
				{intent.keys.map((key, index) => (
					<div key={index} className="dmx-relationship-intent-card__key-row">
						<select
							aria-label={`事实关联字段 ${index + 1}`}
							value={key.factField}
							disabled={!dimension || readOnly}
							onChange={(event) =>
								patch({
									referenceCheck: false,
									keys: intent.keys.map((row, position) =>
										position === index ? { ...row, factField: event.target.value } : row,
									),
								})
							}
						>
							<option value="">请选择事实字段</option>
							{draft.fields.map((field) => (
								<option key={field.name} value={field.name}>
									{field.name} · {field.dataType}
								</option>
							))}
						</select>
						<span> → </span>
						<select
							aria-label={`维度关联字段 ${index + 1}`}
							value={key.dimensionField}
							disabled={!dimension || readOnly}
							onChange={(event) =>
								patch({
									referenceCheck: false,
									keys: intent.keys.map((row, position) =>
										position === index ? { ...row, dimensionField: event.target.value } : row,
									),
								})
							}
						>
							<option value="">请选择维度字段</option>
							{dimension?.fields.map((field) => (
								<option key={field.name} value={field.name}>
									{field.name} · {field.dataType}
								</option>
							))}
							{!dimension && key.dimensionField ? (
								<option value={key.dimensionField}>{key.dimensionField}（历史字段）</option>
							) : null}
						</select>
						<Button
							disabled={readOnly || intent.keys.length <= 1}
							onClick={() =>
								patch({ referenceCheck: false, keys: intent.keys.filter((_, position) => position !== index) })
							}
						>
							移除对应
						</Button>
					</div>
				))}
				<div className="dmx-relationship-intent-card__actions">
					<Button
						disabled={readOnly || !dimension || intent.keys.length >= 8}
						onClick={() =>
							patch({ referenceCheck: false, keys: [...intent.keys, { factField: "", dimensionField: "" }] })
						}
					>
						添加字段对应
					</Button>
				</div>
				<label>
					空键处理{" "}
					<select
						aria-label="关系空键处理"
						value={intent.nullPolicy}
						onChange={(event) => patch({ nullPolicy: event.target.value as ModelRelationshipIntent["nullPolicy"] })}
					>
						<option value="IGNORE">忽略空外键</option>
						<option value="FAIL">空外键判为不通过</option>
					</select>
				</label>
				<label>
					<input
						type="checkbox"
						checked={intent.referenceCheck}
						disabled={readOnly || !dimension || intent.keys.length !== 1 || !declaredInput}
						onChange={(event) => patch({ referenceCheck: event.target.checked })}
					/>
					生成引用检测配置
				</label>
				<p>
					引用检测只检查配置的外键是否存在；维度唯一性由维度粒度检测提供，不表示物理外键约束生效。复合键当前仅保存逻辑关系。
				</p>
				{!declaredInput ? (
					<div className="dmx-relationship-intent-card__actions">
						<Button
							disabled={readOnly || !dimension || draft.implementationInputMode !== "UPSTREAM_MODEL"}
							onClick={() =>
								onChange(
									reconcileModelInputIdentity(draft, {
										...draft,
										dependsOn: [
											...draft.dependsOn.filter((ref) => ref.modelSpecId !== intent.dimensionModelSpecId),
											{ modelSpecId: intent.dimensionModelSpecId, revision: intent.dimensionRevision },
										],
									}),
								)
							}
						>
							明确加入加工依赖
						</Button>
					</div>
				) : (
					<p>加工依赖已声明，仍需单独确认SQL关联。</p>
				)}
				<p>只有已声明的实际加工输入可以生成引用检测；逻辑关系和检测意图不会自动创建SQL关联。</p>
				<label>
					连接方式{" "}
					<select
						aria-label="关系连接方式"
						value={joinType}
						onChange={(event) => setJoinType(event.target.value as typeof joinType)}
					>
						<option value="LEFT">左连接</option>
						<option value="INNER">内连接</option>
					</select>
				</label>
				<label>
					<input
						type="checkbox"
						checked={confirmed}
						disabled={readOnly || !dimension}
						onChange={(event) => setConfirmed(event.target.checked)}
					/>
					已核对字段类型、业务粒度、维度重复键及连接基数，确认使用所选连接方式并保留现有输出字段映射
				</label>
				<div className="dmx-relationship-intent-card__actions">
					<Button
						disabled={!canJoin}
						onClick={() => {
							if (!canJoin || !pair) return;
							onChange({
								...draft,
								joins: [
									...draft.joins.filter((join) => join.inputIndex !== inputIndex),
									{
										inputIndex,
										type: joinType,
										leftField: mapping,
										rightField: `src_${inputIndex}.${pair.dimensionField}`,
									},
								],
							});
							setConfirmed(false);
						}}
					>
						按确认内容生成关联配置
					</Button>
					<Button disabled={readOnly} onClick={() => replace(null)}>
						移除本关系意图，保留独立引用
					</Button>
				</div>
				<p>生成关联需要单字段、可信字段类型、已配置的前序事实来源映射和明确粒度；多步骤加工请在画布关联节点中配置。</p>
			</fieldset>
		</section>
	);
}

export function ModelRelationshipIntentEditor({ draft, models, readOnly, onChange }: Props) {
	if (draft.createKind !== "fact") return null;
	const rows = draft.relationshipIntents ?? [];
	const candidates = models.filter(
		(model) =>
			model.modelType === "DIMENSION" &&
			isModelSpecReferenceTargetAllowed({ modelType: "FACT", planId: draft.planId }, model, "DIMENSION") &&
			!rows.some((row) => row.dimensionModelSpecId === model.id),
	);
	const locked = readOnly || draft.codeAuthoritative || draft.implementationMode === "DBT_MANAGED";
	return (
		<section className="dmx-relationship-intent" aria-label="事实与维度关系意图">
			<h4>事实与维度关系</h4>
			<p>关系保存到当前草稿；既有部署、历史运行和检测记录保留各自版本。</p>
			<select
				className="dmx-relationship-intent__picker"
				aria-label="新增维度关系"
				value=""
				disabled={locked || rows.length >= 32}
				onChange={(event) => {
					const dimension = candidates.find((model) => model.id === event.target.value);
					if (!dimension) return;
					onChange({
						...draft,
						dimensionRefs: [
							...draft.dimensionRefs.filter((ref) => ref.modelSpecId !== dimension.id),
							{ modelSpecId: dimension.id, revision: dimension.revision },
						],
						relationshipIntents: [
							...rows,
							{
								dimensionModelSpecId: dimension.id,
								dimensionRevision: dimension.revision,
								dimensionChecksum: dimension.checksum,
								cardinality: "MANY_TO_ONE",
								keys: [{ factField: "", dimensionField: "" }],
								referenceCheck: false,
								nullPolicy: "IGNORE",
							},
						],
					});
				}}
			>
				<option value="">选择维度并声明逻辑关系</option>
				{candidates.map((model) => (
					<option key={model.id} value={model.id}>
						{model.name}
					</option>
				))}
			</select>
			{rows.map((intent) => (
				<RelationshipRow
					key={intent.dimensionModelSpecId}
					intent={intent}
					draft={draft}
					models={models}
					readOnly={locked}
					onChange={onChange}
					replace={(next) =>
						onChange({
							...draft,
							relationshipIntents: rows.flatMap((row) =>
								row.dimensionModelSpecId === intent.dimensionModelSpecId ? (next ? [next] : []) : [row],
							),
						})
					}
				/>
			))}
		</section>
	);
}
