/** Canvas-based tooltips keep data labels as text and show the explicit percentage unit. */
export function formatRadarPercentage(indicators: Array<{ name: string }>, values: unknown): string {
	const numbers = Array.isArray(values) ? values : [];
	return indicators
		.map((indicator, index) => {
			const value = Number(numbers[index]);
			return `${indicator.name}: ${Number.isFinite(value) ? value.toFixed(2) : "0.00"}%`;
		})
		.join("\n");
}
