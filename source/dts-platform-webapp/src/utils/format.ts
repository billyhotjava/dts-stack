const normalizeDateInput = (value: unknown): Date | null => {
	if (value instanceof Date) {
		return Number.isNaN(value.getTime()) ? null : value;
	}

	if (typeof value === "number") {
		const date = new Date(value);
		return Number.isNaN(date.getTime()) ? null : date;
	}

	if (typeof value === "string") {
		const trimmed = value.trim();
		if (!trimmed) return null;
		const date = new Date(trimmed);
		return Number.isNaN(date.getTime()) ? null : date;
	}

	return null;
};

const formatDateTimeInZone = (value: unknown, timeZone?: string): string => {
	const date = normalizeDateInput(value);
	if (!date) return "";

	try {
		return new Intl.DateTimeFormat("zh-CN", {
			year: "numeric",
			month: "2-digit",
			day: "2-digit",
			hour: "2-digit",
			minute: "2-digit",
			second: "2-digit",
			...(timeZone ? { timeZone, hourCycle: "h23" } : { hour12: false }),
		}).format(date);
	} catch {
		return date.toISOString().replace("T", " ").slice(0, 19);
	}
};

export const formatDateTime = (value: unknown): string => formatDateTimeInZone(value);

// Alias for backward compatibility
export const formatTimestamp = formatDateTime;

export const formatShanghaiTimestamp = (value: unknown): string => formatDateTimeInZone(value, "Asia/Shanghai");

export const formatNumber = (value: unknown): string => {
	if (value === null || value === undefined) return "";
	const num = typeof value === "number" ? value : Number(value);
	if (Number.isNaN(num)) return String(value);
	return new Intl.NumberFormat("zh-CN").format(num);
};
