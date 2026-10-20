import { useMemo, useState } from "react";

export type ZoomLevel = "day" | "week" | "month" | "quarter";

interface TimeTick {
	pos: number;
	label: string;
	major: boolean;
}

export interface TimeScale {
	start: number;
	end: number;
	pxPerDay: number;
	totalPx: number;
	zoom: ZoomLevel;
	ticks: TimeTick[];
	toPx: (ms: number) => number;
	widthPx: (startMs: number, endMs: number) => number;
}

export const MS_PER_DAY = 86_400_000;
export const LEFT_GRID_WIDTH_HIER = 440;
export const HEADER_HEIGHT = 48;
export const FLAT_ROW_HEIGHT = 52;
export const HIER_ROW_HEIGHT = 64;
export const MIN_BAR_PX = 4;

export const PX_PER_DAY: Record<ZoomLevel, number> = {
	day: 40,
	week: 14,
	month: 5,
	quarter: 2.2,
};

export function pickDefaultZoom(totalDays: number): ZoomLevel {
	if (totalDays <= 60) return "day";
	if (totalDays <= 210) return "week";
	if (totalDays <= 720) return "month";
	return "quarter";
}

export function toDateValue(value?: string) {
	if (!value) return null;
	const time = new Date(value).getTime();
	return Number.isFinite(time) ? time : null;
}

export function minMax(arr: number[]): { min: number; max: number } {
	let min = arr[0];
	let max = arr[0];
	for (let i = 1; i < arr.length; i++) {
		if (arr[i] < min) min = arr[i];
		if (arr[i] > max) max = arr[i];
	}
	return { min, max };
}

export function buildTimeScale(allDates: number[], zoom: ZoomLevel): TimeScale | null {
	if (allDates.length === 0) return null;
	const { min: rawStart, max: rawMax } = minMax(allDates);
	const rawEnd = Math.max(rawMax, Date.now());
	// Snap to day boundaries so ticks align cleanly
	const startDate = new Date(rawStart);
	startDate.setHours(0, 0, 0, 0);
	const endDate = new Date(rawEnd);
	endDate.setHours(23, 59, 59, 999);
	const start = startDate.getTime();
	const end = endDate.getTime();
	const pxPerDay = PX_PER_DAY[zoom];
	const totalDays = Math.max(1, (end - start) / MS_PER_DAY);
	const totalPx = Math.max(320, totalDays * pxPerDay);

	const toPx = (ms: number) => ((ms - start) / MS_PER_DAY) * pxPerDay;
	const widthPx = (s: number, e: number) => Math.max(((e - s) / MS_PER_DAY) * pxPerDay, MIN_BAR_PX);

	const ticks: TimeTick[] = [];
	if (zoom === "day") {
		let d = new Date(start);
		while (d.getTime() <= end) {
			const mm = String(d.getMonth() + 1).padStart(2, "0");
			const dd = String(d.getDate()).padStart(2, "0");
			ticks.push({ pos: toPx(d.getTime()), label: `${mm}-${dd}`, major: d.getDay() === 1 });
			d = new Date(d.getTime() + MS_PER_DAY);
		}
	} else if (zoom === "week") {
		// Snap to Monday of containing week
		let d = new Date(start);
		const dow = d.getDay();
		const offset = (dow + 6) % 7;
		d = new Date(d.getTime() - offset * MS_PER_DAY);
		d.setHours(0, 0, 0, 0);
		while (d.getTime() <= end) {
			const mm = String(d.getMonth() + 1).padStart(2, "0");
			const dd = String(d.getDate()).padStart(2, "0");
			ticks.push({ pos: toPx(d.getTime()), label: `${mm}-${dd}`, major: d.getDate() <= 7 });
			d = new Date(d.getTime() + 7 * MS_PER_DAY);
		}
	} else if (zoom === "month") {
		let d = new Date(start);
		d = new Date(d.getFullYear(), d.getMonth(), 1);
		while (d.getTime() <= end) {
			const yyyy = d.getFullYear();
			const mm = String(d.getMonth() + 1).padStart(2, "0");
			ticks.push({ pos: toPx(d.getTime()), label: `${yyyy}-${mm}`, major: d.getMonth() === 0 });
			d = new Date(d.getFullYear(), d.getMonth() + 1, 1);
		}
	} else {
		let d = new Date(start);
		const q = Math.floor(d.getMonth() / 3);
		d = new Date(d.getFullYear(), q * 3, 1);
		while (d.getTime() <= end) {
			const yyyy = d.getFullYear();
			const qn = Math.floor(d.getMonth() / 3) + 1;
			ticks.push({ pos: toPx(d.getTime()), label: `${yyyy} Q${qn}`, major: qn === 1 });
			d = new Date(d.getFullYear(), d.getMonth() + 3, 1);
		}
	}

	return { start, end, pxPerDay, totalPx, zoom, ticks, toPx, widthPx };
}

export function useGanttTimeScale(allDates: number[], defaultZoom?: ZoomLevel) {
	const totalDays = useMemo(() => {
		if (allDates.length === 0) return 30;
		const { min, max } = minMax(allDates);
		return Math.max(1, (max - min) / MS_PER_DAY);
	}, [allDates]);
	const [zoom, setZoom] = useState<ZoomLevel>(() => defaultZoom ?? pickDefaultZoom(totalDays));
	const scale = useMemo(() => buildTimeScale(allDates, zoom), [allDates, zoom]);
	return { zoom, setZoom, scale };
}

// ──────────────────────────────────────────────────────────────────────────
// Shared UI bits
// ──────────────────────────────────────────────────────────────────────────

export const TONE_BG: Record<string, string> = {
	normal: "linear-gradient(90deg, #2f8cff, #1c74ff)",
	warn: "linear-gradient(90deg, #ffcb3d, #ff7a21)",
	high: "linear-gradient(90deg, #ff5b2f, #d93f1d)",
};

/** Bar fill for a risk tone; a color configured on the screen replaces the built-in gradient. */
export function resolveToneBackground(tone: string, toneColors?: Partial<Record<string, string>>): string {
	return toneColors?.[tone] || TONE_BG[tone];
}

/** Explicit px sizes scale directly; class-sized text only gets an inline size once a screen scales fonts. */
export function scaledFontSize(scale: number, px: number | undefined, classPx: number): number | undefined {
	if (px != null) return Math.round(px * scale);
	return scale === 1 ? undefined : Math.round(classPx * scale);
}

const ZOOM_LABEL: Record<ZoomLevel, string> = {
	day: "日",
	week: "周",
	month: "月",
	quarter: "季度",
};

export function GanttZoomToolbar({
	zoom,
	setZoom,
	dark,
	meta,
	largeText,
	fontSize: fontSizeOverride,
}: {
	zoom: ZoomLevel;
	setZoom: (z: ZoomLevel) => void;
	dark?: boolean;
	meta?: string;
	largeText?: boolean;
	fontSize?: number;
}) {
	const fontSize = fontSizeOverride ?? (largeText ? 14 : undefined);
	const options: ZoomLevel[] = ["day", "week", "month", "quarter"];
	const activeCls = dark
		? "bg-blue-500/[0.22] border-blue-400/50 text-blue-200"
		: "bg-blue-600/10 border-blue-600/40 text-blue-700";
	const idleCls = dark
		? "bg-slate-700/30 border-slate-500/30 text-white/60 hover:bg-slate-700/50"
		: "bg-white border-border-default text-[#475569] hover:bg-surface-muted";
	return (
		<div
			className="flex items-center justify-between gap-4 px-1 pb-2"
			style={{ gap: 16, padding: "0 4px 8px", flexWrap: "wrap" }}
		>
			<div className="flex items-center gap-2" style={{ gap: 8 }}>
				<span className={`text-xs ${dark ? "text-white/60" : "text-[#475569]"}`} style={{ fontSize }}>
					时间粒度
				</span>
				<div className="inline-flex -space-x-px">
					{options.map((k, idx) => {
						const isActive = zoom === k;
						const round = idx === 0 ? "rounded-l-md" : idx === options.length - 1 ? "rounded-r-md" : "";
						return (
							<button
								key={k}
								type="button"
								onClick={() => setZoom(k)}
								style={{
									padding: "4px 10px",
									fontSize,
									borderWidth: 1,
									borderStyle: "solid",
									borderColor: isActive ? "#60a5fa" : "#64748b",
									background: isActive ? "rgba(59,130,246,0.22)" : "transparent",
									color: dark ? "#dbeafe" : "#334155",
								}}
								className={`px-2.5 py-1 text-xs border transition-colors ${isActive ? activeCls : idleCls} ${round}`}
							>
								{ZOOM_LABEL[k]}
							</button>
						);
					})}
				</div>
			</div>
			{meta ? (
				<span className={`text-[11px] ${dark ? "text-white/45" : "text-[#64748b]"}`} style={{ fontSize }}>
					{meta}
				</span>
			) : null}
		</div>
	);
}

export function GanttTimelineHeader({
	scale,
	dark,
	largeText,
	fontSize: fontSizeOverride,
}: {
	scale: TimeScale;
	dark?: boolean;
	largeText?: boolean;
	fontSize?: number;
}) {
	const fontSize = fontSizeOverride ?? (largeText ? 14 : undefined);
	const majorColor = dark ? "rgba(255,255,255,0.9)" : "rgba(15,23,42,0.85)";
	const minorColor = dark ? "rgba(255,255,255,0.5)" : "rgba(71,85,105,0.6)";
	const lineColor = dark ? "rgba(148,163,184,0.18)" : "rgba(148,163,184,0.22)";
	return (
		<div
			className="relative flex-shrink-0"
			style={{
				width: scale.totalPx,
				height: HEADER_HEIGHT,
			}}
		>
			{scale.ticks.map((tick, i) => (
				<div
					key={i}
					className="absolute top-0 bottom-0 flex items-center"
					style={{
						left: tick.pos,
						borderLeft: `1px ${tick.major ? "solid" : "dashed"} ${lineColor}`,
						paddingLeft: 4,
					}}
				>
					<span
						className="text-[11px] whitespace-nowrap select-none"
						style={{
							color: tick.major ? majorColor : minorColor,
							fontSize,
							fontWeight: tick.major ? 600 : 400,
						}}
					>
						{tick.label}
					</span>
				</div>
			))}
		</div>
	);
}

/**
 * Background track rendered behind task bars. Draws vertical tick guides
 * at every timeline tick so rows visually align with the header.
 */
export function GanttTrackGrid({ scale, dark }: { scale: TimeScale; dark?: boolean }) {
	const lineColor = dark ? "rgba(148,163,184,0.10)" : "rgba(148,163,184,0.14)";
	const majorLine = dark ? "rgba(148,163,184,0.18)" : "rgba(148,163,184,0.22)";
	return (
		<>
			{scale.ticks.map((tick, i) => (
				<div
					key={i}
					className="absolute top-0 bottom-0 pointer-events-none"
					style={{
						left: tick.pos,
						width: 1,
						background: tick.major ? majorLine : lineColor,
					}}
				/>
			))}
		</>
	);
}

export function formatDateShort(ms: number | null | undefined): string {
	if (ms == null || !Number.isFinite(ms)) return "";
	const d = new Date(ms);
	const yyyy = d.getFullYear();
	const mm = String(d.getMonth() + 1).padStart(2, "0");
	const dd = String(d.getDate()).padStart(2, "0");
	return `${yyyy}-${mm}-${dd}`;
}

export function EmptyShell({ dark, message }: { dark?: boolean; message: string }) {
	return (
		<div
			className={`flex items-center justify-center min-h-[220px] border border-dashed rounded-2xl ${dark ? "border-slate-400/20 bg-slate-900/60 text-white/50" : "border-border-default bg-[#f8fafc] text-[#475569]"}`}
		>
			{message}
		</div>
	);
}
