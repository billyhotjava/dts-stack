import { useEffect, useState } from "react";
import { analyticsApi } from "../../../api/analyticsApi";
import type { CardData } from "../../screens/types";
import { equipmentDateValue } from "../components/equipmentGanttDates.helpers";

export { EquipmentDateContext } from "./equipmentDateContext";

type ClockState = { key: string; now?: number; error?: string };

/**
 * Read the same database day as the overdue table. Never substitute the PC clock. Since sprint108 D20 every gantt
 * with a database source uses it, not only the equipment one (the name stays to avoid a second hook).
 */
export function useEquipmentDay(enabled: boolean, cardData?: CardData | null) {
	const databaseId = cardData?.databaseId;
	const hasRows = !!cardData?.rows?.length;
	const contextKey = JSON.stringify(cardData?.queryContext ?? null);
	const key = `${databaseId}:${contextKey}`;
	const [state, setState] = useState<ClockState>({ key: "" });

	useEffect(() => {
		if (!enabled || !hasRows || !databaseId) return;
		let active = true;
		let busy = false;
		const refresh = async () => {
			if (busy) return;
			busy = true;
			try {
				const result = await analyticsApi.runDatasetQuery({
					database: databaseId,
					type: "native",
					native: { query: "SELECT CURRENT_DATE AS equipment_today" },
					cache: { skip: true },
					query_timeout: 10,
					constraints: { "max-results": 1 },
					...(contextKey !== "null" ? { queryContext: JSON.parse(contextKey) } : {}),
				});
				const index = result.data?.cols?.findIndex((column) => column.name === "equipment_today") ?? -1;
				const row = result.data?.rows?.[0];
				const day = Array.isArray(row) && index >= 0 ? String(row[index] ?? "") : "";
				if (result.error || result.status === "failed" || equipmentDateValue(day) == null) {
					throw new Error("Database date unavailable");
				}
				const [year, month, date] = day.split("-").map(Number);
				if (active) setState({ key, now: new Date(year, month - 1, date, 12).getTime() });
			} catch {
				if (active) setState({ key, error: "无法读取数据源当前日期，请稍后重试。" });
			} finally {
				busy = false;
			}
		};
		void refresh();
		const timer = window.setInterval(refresh, 30000);
		window.addEventListener("focus", refresh);
		return () => {
			active = false;
			window.clearInterval(timer);
			window.removeEventListener("focus", refresh);
		};
	}, [enabled, hasRows, databaseId, contextKey, key]);

	if (enabled && hasRows && !databaseId) {
		return { now: undefined, error: "设备甘特图未能识别数据源，请检查数据绑定。" };
	}
	return state.key === key ? state : { now: undefined, error: undefined };
}
