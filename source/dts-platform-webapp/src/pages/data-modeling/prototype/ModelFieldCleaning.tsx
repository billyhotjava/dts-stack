import type { ModelImplementationCapabilities } from "@/features/modeling/contracts/modelImplementationContract";
import {
	DATE_TEXT_FORMATS,
	DECIMAL_TEXT_FORMATS,
	expressionFromSteps,
	expressionSteps,
	replaceFieldExpression,
	type TextCleaningStep,
	TIMESTAMP_TEXT_FORMATS,
} from "./services/modelFieldExpressions";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";
import { ModelReferenceCodeEditor } from "./ModelReferenceCodeEditor";

export function ModelFieldCleaning({
	draft,
	fieldName,
	capabilities,
	onChange,
}: {
	draft: ModelSpecDraft;
	fieldName: string;
	capabilities?: ModelImplementationCapabilities;
	onChange: (draft: ModelSpecDraft) => void;
}) {
	const binding = draft.fieldExpressions?.fields.find((item) => item.targetField === fieldName);
	const steps = binding ? expressionSteps(binding.expression) : [];
	const declaredFunctions = capabilities?.fieldExpressionFunctions || [];
	const declaredFormats = declaredFunctions.find((fn) => fn.code === "PARSE_DATE")?.formatOptions || [];
	const formats = DATE_TEXT_FORMATS.filter((format) => declaredFormats.includes(format.value));
	const declaredDecimalFormats = declaredFunctions.find((fn) => fn.code === "PARSE_DECIMAL")?.formatOptions || [];
	const decimalFormats = DECIMAL_TEXT_FORMATS.filter((format) => declaredDecimalFormats.includes(format.value));
	const declaredTimestampFormats = declaredFunctions.find((fn) => fn.code === "PARSE_TIMESTAMP")?.formatOptions || [];
	const timestampFormats = TIMESTAMP_TEXT_FORMATS.filter((format) => declaredTimestampFormats.includes(format.value));
	const formatOptions: Record<string, readonly { value: string; label: string }[]> = {
		PARSE_DATE: formats,
		PARSE_DECIMAL: decimalFormats,
		PARSE_TIMESTAMP: timestampFormats,
	};
	const formatLabels: Record<string, string> = {
		PARSE_DATE: "日期",
		PARSE_DECIMAL: "金额",
		PARSE_TIMESTAMP: "日期时间",
	};
	const knownFunctions = new Set(["TRIM", "EMPTY_TO_NULL", "UPPER", "LOWER", "COALESCE", "MAP_REFERENCE_CODE"]);
	const functions = declaredFunctions.filter(
		(fn) => knownFunctions.has(fn.code) || (formatOptions[fn.code]?.length || 0) > 0,
	);
	const available = Boolean(capabilities?.settingKeys.includes("fieldExpressions")) && functions.length > 0;
	const supported = steps?.every(
		(step) =>
			functions.some((fn) => fn.code === step.function) &&
			(!formatOptions[step.function] || formatOptions[step.function].some((format) => format.value === step.value)),
	);
	const editable =
		available &&
		supported &&
		!draft.aggregations.length &&
		(draft.implementationInputMode !== "GENERATED" ||
			draft.generationStrategyType === "PIPELINE_ORCHESTRATION");
	const change = (next: TextCleaningStep[]) =>
		onChange({
			...draft,
			fieldExpressions: replaceFieldExpression(
				draft.fieldExpressions,
				fieldName,
				next.length ? expressionFromSteps(next) : null,
			),
		});
	return (
		<details className="dmx-field-cleaning">
			<summary aria-label={`清洗规则 ${fieldName}`}>
				{binding ? (steps ? `已配置 ${steps.length} 步清洗` : "已配置清洗规则") : "配置清洗"}
			</summary>
			<p>按顺序处理来源字段，再执行类型转换。过滤条件仍使用原始来源值。</p>
			{steps?.some((step) => step.function === "PARSE_DATE") ? (
				<p>
					日期按所选格式解析。无效日期会使本模型本次运行失败；正常空值保留。空文本请先配置“空字符串转空值”，非空要求另行核对。
				</p>
			) : null}
			{steps?.some((step) => step.function === "PARSE_DECIMAL") ? (
				<p>
					金额按所选格式解析。正常空值保留。整数有效位与小数位合计最多38位，小数最多18位，并遵守目标精度；超限或非法值会使本模型本次运行失败，不自动舍入、不换算单位。
				</p>
			) : null}
			{steps?.some((step) => step.function === "PARSE_TIMESTAMP") ? (
				<p>
					本地时间不补时区；带偏移量的时间保留时区语义。支持最多6位小数秒，无效日期、时间或偏移量会使本模型本次运行失败。
				</p>
			) : null}
			{!available ? <p>当前执行目标尚未提供字段清洗能力。</p> : null}
			{available && !supported ? <p>当前规则包含此编辑器未支持的表达式，已保留原配置。</p> : null}
			{draft.aggregations.length ? <p>清洗与聚合请分为独立模型。</p> : null}
			{editable ? (
				<>
					{(steps || []).map((step, index) => (
						<div className="dmx-field-cleaning__step" key={`${index}-${step.function}`}>
							<span>{index + 1}</span>
							<select
								aria-label={`清洗函数 ${fieldName} ${index + 1}`}
								value={step.function}
								onChange={(event) =>
									change(
										(steps || []).map((row, i) =>
											i === index
												? {
														function: event.target.value,
														...(event.target.value === "COALESCE" || event.target.value === "MAP_REFERENCE_CODE"
															? { value: "" }
															: formatOptions[event.target.value]?.length
																? { value: formatOptions[event.target.value][0].value }
																: {}),
													}
												: row,
										),
									)
								}
							>
								{functions.map((f) => (
									<option key={f.code} value={f.code}>
										{f.label}
									</option>
								))}
							</select>
							{step.function === "MAP_REFERENCE_CODE" ? (
								<ModelReferenceCodeEditor
									modelId={draft.base?.id}
									value={step.value}
									onChange={(value) => change((steps || []).map((row, i) => (i === index ? { ...row, value } : row)))}
								/>
							) : null}
							{step.function === "COALESCE" ? (
								<input
									aria-label={`默认文本 ${fieldName} ${index + 1}`}
									value={step.value ?? ""}
									maxLength={1024}
									onChange={(event) =>
										change((steps || []).map((row, i) => (i === index ? { ...row, value: event.target.value } : row)))
									}
								/>
							) : null}
							{formatOptions[step.function] ? (
								<select
									aria-label={`${formatLabels[step.function]}格式 ${fieldName} ${index + 1}`}
									value={step.value ?? formatOptions[step.function][0]?.value ?? ""}
									onChange={(event) =>
										change((steps || []).map((row, i) => (i === index ? { ...row, value: event.target.value } : row)))
									}
								>
									{formatOptions[step.function].map((format) => (
										<option key={format.value} value={format.value}>
											{format.label}
										</option>
									))}
								</select>
							) : null}
							<button
								type="button"
								aria-label={`上移清洗 ${fieldName} ${index + 1}`}
								disabled={index === 0}
								onClick={() => {
									const next = [...(steps || [])];
									[next[index - 1], next[index]] = [next[index], next[index - 1]];
									change(next);
								}}
							>
								上移
							</button>
							<button
								type="button"
								aria-label={`删除清洗 ${fieldName} ${index + 1}`}
								onClick={() => change((steps || []).filter((_, i) => i !== index))}
							>
								删除
							</button>
						</div>
					))}
					<button
						type="button"
						disabled={(steps?.length || 0) >= 8}
						onClick={() => change([...(steps || []), { function: functions[0].code }])}
					>
						添加清洗步骤
					</button>
				</>
			) : null}
			{binding ? (
				<button type="button" onClick={() => change([])}>
					清除该字段清洗
				</button>
			) : null}
		</details>
	);
}
