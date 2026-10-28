import type { ReactNode } from "react";
import type { CardData } from "../../screens/types";
import { EquipmentDateContext, useEquipmentDay } from "../utils/useEquipmentDay";

/**
 * The database day for the `board` and plain gantts (sprint108 D20). A database source waits for it and shows the
 * same messages as the equipment gantt; any other source gets no "today" at all, never the PC clock.
 */
export function GanttDatabaseDay({
	cardData,
	editor,
	children,
}: {
	cardData?: CardData | null;
	/** Shows why there is no today line; preview and public links stay clean. */
	editor?: boolean;
	children: ReactNode;
}) {
	const databaseBacked = !!cardData?.databaseId;
	const day = useEquipmentDay(databaseBacked, cardData);
	if (databaseBacked && cardData?.rows?.length && day.now == null) {
		return (
			<div role={day.error ? "alert" : "status"} style={{ padding: 16 }}>
				{day.error ?? "正在读取数据源当前日期…"}
			</div>
		);
	}
	return (
		<EquipmentDateContext.Provider value={day.now}>
			<div style={{ position: "relative", width: "100%", height: "100%" }}>
				{!databaseBacked && editor ? (
					<div
						data-testid="gantt-no-database-day"
						style={{ position: "absolute", top: 4, right: 8, zIndex: 3, fontSize: 11, color: "#94a3b8" }}
					>
						数据源不是数据库，不显示今日线
					</div>
				) : null}
				{children}
			</div>
		</EquipmentDateContext.Provider>
	);
}
