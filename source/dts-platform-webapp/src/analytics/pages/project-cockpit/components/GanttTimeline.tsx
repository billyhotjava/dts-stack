import { type ReactNode, useContext, useMemo, useState } from "react";
import { EquipmentDateContext } from "../utils/equipmentDateContext";

export type ZoomLevel = "day" | "week" | "month" | "quarter";
/** "fit" spreads the whole range over the visible track width instead of a fixed px/day. */
export type GanttZoom = ZoomLevel | "fit";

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

/** Space kept after the last day of a fitted scale so end markers are not clipped. */
const FIT_EDGE_PX = 12;

/** Finest tick granularity whose labels stay at least ~56px apart at the given density. */
function tickZoomFor(pxPerDay: number): ZoomLevel {
	if (pxPerDay >= PX_PER_DAY.day) return "day";
	if (pxPerDay * 7 >= 56) return "week";
	if (pxPerDay * 30 >= 56) return "month";
	return "quarter";
}

/**
 * `fitPx` squeezes or stretches the whole range into that track width (the "适应" zoom); the
 * ticks then follow the resulting density instead of `zoom`.
 */
export function buildTimeScale(allDates: number[], zoom: ZoomLevel, fitPx?: number, now?: number): TimeScale | null {
	if (allDates.length === 0) return null;
	const { min: rawStart, max: rawMax } = minMax(allDates);
	// Without a database day the axis covers the tasks only; it never reaches out to the PC clock (D20).
	const rawEnd = now == null ? rawMax : Math.max(rawMax, now);
	// Snap to day boundaries so ticks align cleanly
	const startDate = new Date(rawStart);
	startDate.setHours(0, 0, 0, 0);
	const endDate = new Date(rawEnd);
	endDate.setHours(23, 59, 59, 999);
	const start = startDate.getTime();
	const end = endDate.getTime();
	const totalDays = Math.max(1, (end - start) / MS_PER_DAY);
	const fitWidth = fitPx != null && fitPx > 0 ? Math.max(320, fitPx) : null;
	const pxPerDay = fitWidth != null ? (fitWidth - FIT_EDGE_PX) / totalDays : PX_PER_DAY[zoom];
	const tickZoom = fitWidth != null ? tickZoomFor(pxPerDay) : zoom;
	const totalPx = fitWidth ?? Math.max(320, totalDays * pxPerDay);

	const toPx = (ms: number) => ((ms - start) / MS_PER_DAY) * pxPerDay;
	const widthPx = (s: number, e: number) => Math.max(((e - s) / MS_PER_DAY) * pxPerDay, MIN_BAR_PX);

	const ticks: TimeTick[] = [];
	if (tickZoom === "day") {
		let d = new Date(start);
		while (d.getTime() <= end) {
			const mm = String(d.getMonth() + 1).padStart(2, "0");
			const dd = String(d.getDate()).padStart(2, "0");
			ticks.push({ pos: toPx(d.getTime()), label: `${mm}-${dd}`, major: d.getDay() === 1 });
			d = new Date(d.getTime() + MS_PER_DAY);
		}
	} else if (tickZoom === "week") {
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
	} else if (tickZoom === "month") {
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

	return { start, end, pxPerDay, totalPx, zoom: tickZoom, ticks, toPx, widthPx };
}

/** `fitPx` is the measured track width; until it is known a "fit" zoom falls back to the automatic level. */
export function useGanttTimeScale(allDates: number[], defaultZoom?: GanttZoom, fitPx?: number) {
	const now = useContext(EquipmentDateContext);
	const totalDays = useMemo(() => {
		if (allDates.length === 0) return 30;
		const { min, max } = minMax(allDates);
		return Math.max(1, (max - min) / MS_PER_DAY);
	}, [allDates]);
	const [zoom, setZoom] = useState<GanttZoom>(() => defaultZoom ?? pickDefaultZoom(totalDays));
	const fitted = zoom === "fit" && fitPx != null && fitPx > 0;
	const scale = useMemo(
		() => buildTimeScale(allDates, zoom === "fit" ? pickDefaultZoom(totalDays) : zoom, fitted ? fitPx : undefined, now),
		[allDates, zoom, totalDays, fitted, fitPx, now],
	);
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

const ZOOM_LABEL: Record<GanttZoom, string> = {
	fit: "适应",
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
	fitOption,
	actions,
	extra,
	hideZoom,
	zoomLabel,
	textColor,
}: {
	zoom: GanttZoom;
	setZoom: (z: GanttZoom) => void;
	dark?: boolean;
	meta?: string;
	largeText?: boolean;
	fontSize?: number;
	/** Offer the "适应" zoom that fits the whole range into the visible track. */
	fitOption?: boolean;
	/** Extra controls shown after the zoom buttons. */
	actions?: ReactNode;
	/** Right-aligned content before meta, kept on the same row (the equipment gantt's colour legend). */
	extra?: ReactNode;
	/** Leaves out the zoom label and buttons (gantt-chart config ganttHideZoom); actions, extra and meta stay. */
	hideZoom?: boolean;
	/** Replaces the "时间粒度" label. */
	zoomLabel?: string;
	/** One color for every toolbar text (gantt-chart config ganttToolbarTextColor). */
	textColor?: string;
}) {
	const fontSize = fontSizeOverride ?? (largeText ? 14 : undefined);
	const options: GanttZoom[] = fitOption
		? ["fit", "day", "week", "month", "quarter"]
		: ["day", "week", "month", "quarter"];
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
				{hideZoom ? null : (
					<>
						<span
							className={`text-xs ${dark ? "text-white/60" : "text-[#475569]"}`}
							style={{ fontSize, color: textColor }}
						>
							{zoomLabel ?? "时间粒度"}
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
										title={k === "fit" ? "整段时间铺满可视宽度" : undefined}
										aria-pressed={isActive}
										style={{
											padding: "4px 10px",
											fontSize,
											borderWidth: 1,
											borderStyle: "solid",
											borderColor: isActive ? "#60a5fa" : "#64748b",
											background: isActive ? "rgba(59,130,246,0.22)" : "transparent",
											color: textColor ?? (dark ? "#dbeafe" : "#334155"),
										}}
										className={`px-2.5 py-1 text-xs border transition-colors ${isActive ? activeCls : idleCls} ${round}`}
									>
										{ZOOM_LABEL[k]}
									</button>
								);
							})}
						</div>
					</>
				)}
				{actions}
			</div>
			{extra ? <div style={{ marginLeft: "auto", minWidth: 0 }}>{extra}</div> : null}
			{meta ? (
				<span
					className={`text-[11px] ${dark ? "text-white/45" : "text-[#64748b]"}`}
					style={{ fontSize, color: textColor }}
				>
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
	textColor,
	lineColor: lineColorOverride,
}: {
	scale: TimeScale;
	dark?: boolean;
	largeText?: boolean;
	fontSize?: number;
	/** Screen-configured tick label and guide colors; unset keeps the theme colors. */
	textColor?: string;
	lineColor?: string;
}) {
	const fontSize = fontSizeOverride ?? (largeText ? 14 : undefined);
	const majorColor = textColor ?? (dark ? "rgba(255,255,255,0.9)" : "rgba(15,23,42,0.85)");
	const minorColor = textColor ?? (dark ? "rgba(255,255,255,0.5)" : "rgba(71,85,105,0.6)");
	const lineColor = lineColorOverride ?? (dark ? "rgba(148,163,184,0.18)" : "rgba(148,163,184,0.22)");
	const visibleTicks = (() => {
		const out: Array<TimeTick & { renderPos: number }> = [];
		let lastLeadingNegative: TimeTick | null = null;
		for (const tick of scale.ticks) {
			if (tick.pos < 0) {
				lastLeadingNegative = tick;
			} else {
				if (lastLeadingNegative && out.length === 0) {
					// Avoid hiding the leading quarter/month label behind the sticky left grid
					// while keeping space before the next tick.
					if (tick.pos >= 56) {
						out.push({ ...lastLeadingNegative, renderPos: 0 });
					}
					lastLeadingNegative = null;
				}
				out.push({ ...tick, renderPos: tick.pos });
			}
		}
		if (lastLeadingNegative && out.length === 0) {
			out.push({ ...lastLeadingNegative, renderPos: 0 });
		}
		return out;
	})();
	return (
		<div
			className="relative flex-shrink-0"
			style={{
				width: scale.totalPx,
				height: HEADER_HEIGHT,
			}}
		>
			{visibleTicks.map((tick, i) => (
				<div
					key={i}
					className="absolute top-0 bottom-0 flex items-center"
					style={{
						left: tick.renderPos,
						borderLeft: tick.renderPos > 0 ? `1px ${tick.major ? "solid" : "dashed"} ${lineColor}` : undefined,
						paddingLeft: tick.renderPos === 0 ? 8 : 4,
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
export function GanttTrackGrid({
	scale,
	dark,
	lineColor: lineColorOverride,
}: {
	scale: TimeScale;
	dark?: boolean;
	/** One screen-configured color for every guide. */
	lineColor?: string;
}) {
	const lineColor = lineColorOverride ?? (dark ? "rgba(148,163,184,0.10)" : "rgba(148,163,184,0.14)");
	const majorLine = lineColorOverride ?? (dark ? "rgba(148,163,184,0.18)" : "rgba(148,163,184,0.22)");
	return (
		<>
			{scale.ticks
				.filter((tick) => tick.pos >= 0)
				.map((tick, i) => (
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
