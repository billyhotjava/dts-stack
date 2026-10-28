import { type ReactNode, useContext } from "react";
import { EquipmentDateContext } from "../../../project-cockpit/utils/equipmentDateContext";
import { buildPlainGanttOption } from "./plainGanttOption";

/** The plain gantt, drawn with the database day from GanttDatabaseDay (sprint108 F3-T06). */
export function PlainGanttChart({
	tasks,
	themeOptions,
	theme,
	render,
}: {
	tasks: Array<Record<string, unknown>>;
	themeOptions: Record<string, unknown>;
	theme: Parameters<typeof buildPlainGanttOption>[2];
	render: (option: Record<string, unknown>) => ReactNode;
}) {
	const today = useContext(EquipmentDateContext);
	return <>{render(buildPlainGanttOption(tasks, themeOptions, theme, today))}</>;
}
