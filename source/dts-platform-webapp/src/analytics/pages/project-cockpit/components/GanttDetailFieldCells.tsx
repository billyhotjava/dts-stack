import { useScreenRuntime } from "../../screens/ScreenRuntimeContext";
import { type CSSProperties, useContext } from "react";
import { EquipmentDateContext } from "../utils/equipmentDateContext";
import { formatGanttUnit, formatDetailValue, type ResolvedDetailField } from "../utils/ganttFields";
import { resolveEquipmentTaskDates } from "./equipmentGanttDates.helpers";
import type { ProjectGanttTask } from "./ProjectGanttBoard";

/**
 * The equipment node table with `ganttDetailFields` (sprint108 F3-T04): configured columns replace the built-in
 * date columns. Time fields use the database day from EquipmentDateContext, like the built-in columns.
 */
export function detailFieldsGrid(count: number, compact: boolean): { width: number; template: string } {
	return {
		width: 168 + (compact ? 0 : 76) + count * 108,
		template: `minmax(0, 1fr)${compact ? "" : " 64px"}${" 96px".repeat(count)}`,
	};
}

export function DetailFieldHeaders({ fields }: { fields: ResolvedDetailField[] }) {
	return (
		<>
			{fields.map((field) => (
				<span key={field.column} className="truncate" title={field.label}>
					{field.label}
				</span>
			))}
		</>
	);
}

export function DetailFieldCells({ task, fields }: { task: ProjectGanttTask; fields: ResolvedDetailField[] }) {
	const { orgShortNameMap } = useScreenRuntime();
	const dates = resolveEquipmentTaskDates(task, useContext(EquipmentDateContext));
	const cell: CSSProperties = { fontSize: 14, whiteSpace: "nowrap", color: "#334155" };
	const shownValue = (field: ResolvedDetailField) => {
		switch (field.kind) {
			case "unit":
				return formatGanttUnit(formatDetailValue(task.raw?.[field.column]), orgShortNameMap);
			case "deviation":
				return dates.deviationLabel;
			case "delayDays":
				return dates.deviation == null ? "--" : String(Math.max(0, dates.deviation));
			case "overdueOpen":
				return dates.overdue ? "是" : "否";
			case "overdueCompleted":
				return dates.actual != null && (dates.deviation ?? 0) > 0 ? "是" : "否";
			default:
				return formatDetailValue(task.raw?.[field.column]);
		}
	};
	return (
		<>
			{fields.map((field) => {
				const value = shownValue(field);
				return (
					<span
						key={field.column}
						className="truncate"
						style={{ ...cell, color: field.kind === "deviation" ? dates.color : cell.color }}
						title={value}
						data-detail-field={field.column}
					>
						{value}
					</span>
				);
			})}
		</>
	);
}
