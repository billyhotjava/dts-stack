import { Input, Select } from "antd";
import {
	DEFAULT_DETAIL_FIELDS,
	DEVIATION_FIELD,
	type GanttDetailField,
	ganttPresetOf,
	readGanttDetailFields,
} from "../../../project-cockpit/utils/ganttFields";
import { resolveColumnStyleSourceColumns } from "./columnStyleSourceColumns";

/** Move one field up (-1) or down (+1); out of range leaves the list as it is. */
export function moveDetailField(fields: GanttDetailField[], index: number, delta: number): GanttDetailField[] {
	const target = index + delta;
	if (target < 0 || target >= fields.length) return fields;
	const next = [...fields];
	[next[index], next[target]] = [next[target], next[index]];
	return next;
}

/** Append the first column not shown yet; null when every option is already used. */
export function addDetailField(fields: GanttDetailField[], options: string[]): GanttDetailField[] | null {
	const used = new Set(fields.map((field) => field.column));
	const column = options.find((option) => !used.has(option));
	return column ? [...fields, { column }] : null;
}

interface GanttDetailFieldsEditorProps {
	config: Record<string, unknown>;
	onChange: (value: GanttDetailField[] | undefined) => void;
}

/**
 * 明细弹窗 → 显示字段 (sprint108 F3-T04): which query columns the detail popup shows, with names and order.
 * Equipment: the node table columns; project summary: the info rows. "恢复默认" removes the key.
 */
export function GanttDetailFieldsEditor({ config, onChange }: GanttDetailFieldsEditorProps) {
	const preset = ganttPresetOf(config) === "equipment" ? "equipment" : "project";
	const fields = readGanttDetailFields(config);
	const columns = (resolveColumnStyleSourceColumns(config) ?? []).map((column) => column.name);
	const options = [...(preset === "equipment" ? [DEVIATION_FIELD] : []), ...columns];
	const optionLabel = (value: string) => (value === DEVIATION_FIELD ? "偏差（按今日）" : value);
	const update = (next: GanttDetailField[]) => onChange(next.length > 0 ? next : undefined);

	return (
		<div className="flex flex-col gap-2 text-xs" data-testid="gantt-detail-fields">
			{fields.length === 0 ? (
				<div className="text-text-muted">默认显示：{DEFAULT_DETAIL_FIELDS[preset].join("、")}</div>
			) : null}
			{columns.length === 0 ? <div className="text-text-muted">先配置数据源并运行查询，才能选择列</div> : null}
			{fields.map((field, index) => (
				<div key={`${field.column}-${index}`} className="flex items-center gap-1" data-detail-row={field.column}>
					<Select
						size="small"
						className="min-w-0 flex-1"
						value={field.column}
						options={options.map((value) => ({ label: optionLabel(value), value }))}
						onChange={(column: string) => update(fields.map((item, i) => (i === index ? { ...item, column } : item)))}
					/>
					<Input
						size="small"
						className="w-24"
						placeholder={optionLabel(field.column)}
						value={field.label ?? ""}
						onChange={(event) =>
							update(
								fields.map((item, i) =>
									i === index
										? { column: item.column, ...(event.target.value ? { label: event.target.value } : {}) }
										: item,
								),
							)
						}
					/>
					<button type="button" title="上移" onClick={() => update(moveDetailField(fields, index, -1))}>
						↑
					</button>
					<button type="button" title="下移" onClick={() => update(moveDetailField(fields, index, 1))}>
						↓
					</button>
					<button type="button" title="删除" onClick={() => update(fields.filter((_, i) => i !== index))}>
						×
					</button>
				</div>
			))}
			<div className="flex justify-between">
				<button
					type="button"
					className="text-primary disabled:opacity-40"
					disabled={options.length === 0}
					onClick={() => {
						const next = addDetailField(fields, options);
						if (next) update(next);
					}}
				>
					+ 添加字段
				</button>
				<button
					type="button"
					className="text-primary disabled:opacity-40"
					disabled={fields.length === 0}
					onClick={() => onChange(undefined)}
				>
					恢复默认
				</button>
			</div>
		</div>
	);
}
