import { useEffect, useState } from "react";
import type { ModelImplementationDeduplication } from "@/features/modeling/contracts/modelImplementationContract";
import { Button } from "./PrototypePrimitives";
import { deduplicationIssue } from "./services/modelTransformationSettings";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

type Props = { draft: ModelSpecDraft; supported: boolean; onChange: (draft: ModelSpecDraft) => void };
export function ModelDeduplicationFields({ draft, supported, onChange }: Props) {
	const rule = draft.deduplication;
	const serializedTies = rule?.tieBreakers.join(",") || "";
	const [tieText, setTieText] = useState(serializedTies);
	useEffect(() => setTieText(serializedTies), [serializedTies]);
	const fields = draft.fields.filter((field) => field.name.trim());
	const patch = (next: ModelImplementationDeduplication | null) => onChange({ ...draft, deduplication: next });
	const issue = deduplicationIssue(draft);
	return (
		<section className="dmx-processing-order" data-processing-section="deduplication" aria-label="去重保留规则">
			<h4>去重保留规则</h4>
			<p>按业务键分组，先比较业务排序字段，再按稳定字段升序选择。稳定字段应能区分同优先级记录，不代表业务时间。</p>
			{rule ? <p>同一业务键的排序字段和稳定字段组合仍有重复时，本次运行失败，请补充能区分记录的字段。</p> : null}
			{draft.deduplicateBy.length > 0 && !rule ? (
				<p>当前为未指定保留顺序的旧配置；请补齐排序、发布并重新部署后，再发起受控数据运行。</p>
			) : null}
			{!supported ? (
				<output>当前执行目标未提供指定排序能力；已有配置保持只读，可移除排序配置后保存，或先升级执行服务。</output>
			) : null}
			{!draft.deduplicateBy.length ? <small>请先在字段表中选择去重键；聚合模型不能同时启用去重。</small> : null}
			{!supported && rule ? <Button onClick={() => patch(null)}>移除不支持的排序配置</Button> : null}
			<fieldset disabled={!supported}>
				<label className="dmx-processing-order__enabled">
					<input
						type="checkbox"
						aria-label="指定去重保留顺序"
						disabled={!rule && (!draft.deduplicateBy.length || draft.aggregations.length > 0)}
						checked={Boolean(rule)}
						onChange={(event) =>
							patch(
								event.target.checked
									? { orderBy: [{ field: "", direction: "DESC", nulls: "LAST" }], tieBreakers: [] }
									: null,
							)
						}
					/>
					指定去重保留顺序
				</label>
				{rule ? (
					<>
						{rule.orderBy.map((row, index) => (
							// biome-ignore lint/suspicious/noArrayIndexKey: Ordered controlled rows have no identity until a field is selected; no per-row local state is retained.
							<div className="dmx-processing-order__row" key={index}>
								<label>
									业务排序字段
									<select
										aria-label={`去重排序字段 ${index + 1}`}
										value={row.field}
										onChange={(event) =>
											patch({
												...rule,
												orderBy: rule.orderBy.map((r, i) => (i === index ? { ...r, field: event.target.value } : r)),
											})
										}
									>
										<option value="">请选择</option>
										{fields.map((field) => (
											<option key={field.name} value={field.name}>
												{field.name}
											</option>
										))}
									</select>
								</label>
								<label>
									方向
									<select
										aria-label={`去重排序方向 ${index + 1}`}
										value={row.direction}
										onChange={(event) =>
											patch({
												...rule,
												orderBy: rule.orderBy.map((r, i) =>
													i === index ? { ...r, direction: event.target.value as "ASC" | "DESC" } : r,
												),
											})
										}
									>
										<option value="DESC">降序</option>
										<option value="ASC">升序</option>
									</select>
								</label>
								<label>
									空值位置
									<select
										aria-label={`去重空值位置 ${index + 1}`}
										value={row.nulls}
										onChange={(event) =>
											patch({
												...rule,
												orderBy: rule.orderBy.map((r, i) =>
													i === index ? { ...r, nulls: event.target.value as "FIRST" | "LAST" } : r,
												),
											})
										}
									>
										<option value="LAST">空值最后</option>
										<option value="FIRST">空值最先</option>
									</select>
								</label>
								<Button onClick={() => patch({ ...rule, orderBy: rule.orderBy.filter((_, i) => i !== index) })}>
									移除
								</Button>
							</div>
						))}
						<Button
							disabled={rule.orderBy.length >= 8}
							onClick={() =>
								patch({ ...rule, orderBy: [...rule.orderBy, { field: "", direction: "DESC", nulls: "LAST" }] })
							}
						>
							添加排序字段
						</Button>
						<label>
							稳定排序字段（按填写顺序，逗号分隔）
							<input
								aria-label="去重稳定排序字段"
								value={tieText}
								onChange={(event) => {
									setTieText(event.target.value);
									patch({
										...rule,
										tieBreakers: event.target.value
											.split(/[,，]/)
											.map((field) => field.trim())
											.filter(Boolean),
									});
								}}
							/>
						</label>
						{issue ? <small role="alert">{issue}</small> : null}
					</>
				) : (
					<small>尚未指定业务保留顺序。旧实现沿用历史行为，不能据此认定保留最新记录。</small>
				)}
			</fieldset>
		</section>
	);
}
