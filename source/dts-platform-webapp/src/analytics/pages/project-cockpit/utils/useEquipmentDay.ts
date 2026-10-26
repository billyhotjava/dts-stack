import { useEffect, useState } from "react";

const calendarDay = () => new Date().toLocaleDateString("en-CA");
/** Refresh date-derived figures across midnight even when a screen keeps the same query result. */
export function useEquipmentDay(enabled: boolean) {
	const [day, setDay] = useState(calendarDay);
	useEffect(() => {
		if (!enabled) return;
		const refresh = () => setDay(calendarDay());
		const timer = window.setInterval(refresh, 30000);
		window.addEventListener("focus", refresh);
		return () => {
			window.clearInterval(timer);
			window.removeEventListener("focus", refresh);
		};
	}, [enabled]);
	return day;
}
