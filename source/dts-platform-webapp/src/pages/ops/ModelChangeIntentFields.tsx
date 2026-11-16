import { Alert, Checkbox, Input, Select, Space } from "antd";
import type { ModelChangeIntent, ModelRunDateRange, ModelRunMode } from "@/api/modelRunPlanApi";

export type ModelChangeDraft = {
	kind: "RANGE_REBUILD" | Exclude<ModelChangeIntent["kind"], "KEY_STABLE_UPSERTS">;
	beforeFrom: string;
	beforeTo: string;
	afterFrom: string;
	afterTo: string;
	confirmed: boolean;
};
export const emptyModelChangeDraft: ModelChangeDraft = {
	kind: "RANGE_REBUILD",
	beforeFrom: "",
	beforeTo: "",
	afterFrom: "",
	afterTo: "",
	confirmed: false,
};
export function modelChangeIntent(
	draft: ModelChangeDraft,
	mode: ModelRunMode,
	range: ModelRunDateRange | null,
): ModelChangeIntent | null {
	if (mode === "INCREMENTAL")
		return { kind: "KEY_STABLE_UPSERTS", affectedRanges: [], affectedScopeConfirmed: draft.confirmed };
	if (mode !== "BACKFILL" || draft.kind === "RANGE_REBUILD") return null;
	const affectedRanges =
		draft.kind === "KEY_OR_DATE_CHANGE"
			? range && draft.beforeFrom && draft.beforeTo && draft.afterFrom && draft.afterTo
				? [
						{ field: range.field, fromInclusive: draft.beforeFrom, toExclusive: draft.beforeTo },
						{ field: range.field, fromInclusive: draft.afterFrom, toExclusive: draft.afterTo },
					]
				: []
			: range
				? [range]
				: [];
	return { kind: draft.kind, affectedRanges, affectedScopeConfirmed: draft.confirmed };
}

export function ModelChangeIntentFields({
	mode,
	value,
	disabled,
	onChange,
}: {
	mode: ModelRunMode;
	value: ModelChangeDraft;
	disabled: boolean;
	onChange: (value: ModelChangeDraft, confirmationOnly: boolean) => void;
}) {
	if (mode !== "BACKFILL" && mode !== "INCREMENTAL") return null;
	const update = (patch: Partial<ModelChangeDraft>) => onChange({ ...value, ...patch, confirmed: false }, false);
	return (
		<Space direction="vertical" style={{ width: "100%" }}>
			{mode === "BACKFILL" ? (
				<Select
					aria-label="本次数据变更类型"
					value={value.kind}
					disabled={disabled}
					style={{ width: 280 }}
					onChange={(kind) => update({ kind })}
					options={[
						{ value: "RANGE_REBUILD", label: "按明确范围重建" },
						{ value: "VALUE_CORRECTION", label: "历史值更正" },
						{ value: "DELETE", label: "删除后重算" },
						{ value: "KEY_OR_DATE_CHANGE", label: "业务键或日期变化" },
						{ value: "DIMENSION_CHANGE", label: "关联维度变更" },
					]}
				/>
			) : null}
			{mode === "BACKFILL" && value.kind !== "RANGE_REBUILD" ? (
				<Alert
					type="info"
					showIcon
					message="按所选范围读取完整有效明细并重新生成结果；接入批次尚不提供自动、完整的历史影响判断。"
					description={
						value.kind === "DIMENSION_CHANGE"
							? "请根据维度引用确定所有受影响明细和汇总，分别为相关任务选择范围；本次操作只运行所选任务。"
							: value.kind === "DELETE"
								? "删除依据为已确认的完整范围替换；不支持凭批次缺失或未声明的删除标记自动删除。"
								: undefined
					}
				/>
			) : null}
			{mode === "BACKFILL" && value.kind === "KEY_OR_DATE_CHANGE" ? (
				<Space direction="vertical">
					{(["before", "after"] as const).map((side) => (
						<Space wrap key={side}>
							<span>{side === "before" ? "变更前" : "变更后"}影响范围</span>
							<Input
								type="date"
								aria-label={`${side === "before" ? "变更前" : "变更后"}开始日期`}
								value={value[`${side}From`]}
								disabled={disabled}
								onChange={(event) => update({ [`${side}From`]: event.target.value })}
							/>
							<span>至</span>
							<Input
								type="date"
								aria-label={`${side === "before" ? "变更前" : "变更后"}结束日期（不含）`}
								value={value[`${side}To`]}
								disabled={disabled}
								onChange={(event) => update({ [`${side}To`]: event.target.value })}
							/>
						</Space>
					))}
					<span>两段影响范围均须包含在上方明确选择的补数范围内。</span>
				</Space>
			) : null}
			{mode === "INCREMENTAL" || value.kind !== "RANGE_REBUILD" ? (
				<Checkbox
					checked={value.confirmed}
					disabled={disabled}
					onChange={(event) => onChange({ ...value, confirmed: event.target.checked }, true)}
				>
					{mode === "INCREMENTAL"
						? "确认仅新增或更新、业务键保持稳定且不含删除；不用于汇总变化行累加"
						: "已核对全部变更影响范围；涉及日期或业务键变化时已同时包含变更前后范围"}
				</Checkbox>
			) : null}
		</Space>
	);
}
