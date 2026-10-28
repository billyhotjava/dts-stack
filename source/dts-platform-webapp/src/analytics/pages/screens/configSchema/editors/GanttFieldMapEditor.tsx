import { Select } from "antd";
import {
	GANTT_FIELD_DEFAULTS,
	GANTT_FIELD_LABELS,
	type GanttFieldKey,
	ganttPresetOf,
	readGanttFieldOverrides,
	resolveGanttColumns,
} from "../../../project-cockpit/utils/ganttFields";
import { resolveColumnStyleSourceColumns } from "./columnStyleSourceColumns";

/** The mapping after one choice: "" (自动) removes the field, and no field left means no `ganttFields` at all. */
export function withGanttField(
	overrides: Partial<Record<GanttFieldKey, string>>,
	field: GanttFieldKey,
	column: string,
): Record<string, string> | undefined {
	const next: Record<string, string> = { ...overrides } as Record<string, string>;
	if (column) next[field] = column;
	else delete next[field];
	return Object.keys(next).length > 0 ? next : undefined;
}

interface GanttFieldMapEditorProps {
	config: Record<string, unknown>;
	onChange: (value: Record<string, string> | undefined) => void;
}

/**
 * 甘特图 → 字段对应 (sprint108 F3-T02): which query column feeds each field of the current gantt mode. "自动" removes
 * the key, and an empty mapping removes `ganttFields` itself so older screens save without a new empty key.
 */
export function GanttFieldMapEditor({ config, onChange }: GanttFieldMapEditorProps) {
	const preset = ganttPresetOf(config);
	const overrides = readGanttFieldOverrides(config);
	const columns = (resolveColumnStyleSourceColumns(config) ?? []).map((column) => column.name);
	if (columns.length === 0) {
		return <div className="text-xs text-text-muted">先配置数据源并运行查询</div>;
	}
	const resolved = resolveGanttColumns(columns, preset, overrides);
	const fields = Object.keys(GANTT_FIELD_DEFAULTS[preset]) as GanttFieldKey[];

	const choose = (field: GanttFieldKey, column: string) => onChange(withGanttField(overrides, field, column));

	return (
		<div className="flex flex-col gap-2 text-xs" data-testid="gantt-field-map">
			{fields.map((field) => {
				const configured = overrides[field];
				const used = resolved.name[field];
				const missing = !!configured && configured !== used;
				return (
					<div key={field} data-gantt-field={field}>
						<div className="flex items-center gap-2">
							<span className="w-20 shrink-0">{GANTT_FIELD_LABELS[field]}</span>
							<Select
								size="small"
								className="min-w-0 flex-1"
								value={configured ?? ""}
								options={[{ label: "自动", value: "" }, ...columns.map((column) => ({ label: column, value: column }))]}
								onChange={(value: string) => choose(field, value)}
							/>
						</div>
						<div className={`ml-[88px] ${missing ? "text-amber-600" : "text-text-muted"}`}>
							{missing
								? `查询结果没有 ${configured}，${used ? `已按默认列 ${used} 取数` : "这一项取不到"}`
								: used
									? `当前取到：${used}`
									: "未找到"}
						</div>
					</div>
				);
			})}
			<button
				type="button"
				className="self-end text-xs text-primary disabled:opacity-40"
				disabled={Object.keys(overrides).length === 0}
				onClick={() => onChange(undefined)}
			>
				全部恢复自动
			</button>
		</div>
	);
}
