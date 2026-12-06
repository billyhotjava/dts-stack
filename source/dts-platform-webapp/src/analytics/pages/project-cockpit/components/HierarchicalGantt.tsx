// @ts-nocheck — shared with the existing project gantt presentation.
import { formatGanttUnit } from "../utils/ganttFields";
import { useScreenRuntime } from "../../screens/ScreenRuntimeContext";
import { useContext, useEffect, useMemo, useRef, useState } from "react";
import { EquipmentDateContext } from "../utils/equipmentDateContext";
import { GanttRiskLegend } from "./GanttRiskLegend";
import type { MajorProject } from "../../screens/types";
import {
	flattenEquipmentProjects,
	type EquipmentGanttProject,
	type EquipmentGanttRow,
} from "../utils/equipmentGanttAdapter";
import {
	type GanttGridColumnKey,
	type GanttStyleOptions,
	type GanttViewOptions,
	resolveGanttSideTextStyle,
	resolveGanttViewOptions,
} from "./projectGanttBoard.helpers";
import {
	LEFT_GRID_WIDTH_HIER,
	HEADER_HEIGHT,
	HIER_ROW_HEIGHT,
	resolveToneBackground,
	scaledFontSize,
	toDateValue,
	minMax,
	useGanttTimeScale,
	GanttZoomToolbar,
	GanttTimelineHeader,
	GanttTrackGrid,
	formatDateShort,
	EmptyShell,
	type GanttZoom,
	type TimeScale,
} from "./GanttTimeline";

const BUILT_IN_VIEW = resolveGanttViewOptions({});

export function HierarchicalGantt({
	equipment,
	majorProjects,
	onProjectClick,
	maxHeight,
	dark,
	sideTextColor,
	defaultZoom,
	styleOptions,
	defaultCollapsed,
	viewOptions,
}: {
	equipment?: boolean;
	majorProjects: MajorProject[];
	onProjectClick?: (project: MajorProject) => void;
	maxHeight?: number;
	dark?: boolean;
	sideTextColor?: string;
	/** "fit" (适应) spreads the whole range over the visible track and adds that button to the toolbar. */
	defaultZoom?: GanttZoom;
	styleOptions?: GanttStyleOptions;
	/** Equipment mode: every device starts folded (gantt-chart config ganttDefaultCollapsed). */
	defaultCollapsed?: boolean;
	/** Screen-configured toolbar, grid columns, wording and line colors (see resolveGanttViewOptions). */
	viewOptions?: GanttViewOptions;
}) {
	// Devices the user folded or unfolded away from the default, so rows a new filter brings in follow the default.
	const [flipped, setFlipped] = useState<Set<string>>(() => new Set());
	const deviceIds = useMemo(
		() => (majorProjects as EquipmentGanttProject[]).map((p) => p.equipmentId),
		[majorProjects],
	);
	const collapsed = useMemo(
		() => (defaultCollapsed ? new Set(deviceIds.filter((id) => !flipped.has(id))) : flipped),
		[defaultCollapsed, deviceIds, flipped],
	);
	const equipmentRows = useMemo(
		() => (equipment ? flattenEquipmentProjects(majorProjects as EquipmentGanttProject[], collapsed) : []),
		[equipment, majorProjects, collapsed],
	);
	const toggle = (id: string) =>
		setFlipped((previous) => {
			const next = new Set(previous);
			if (next.has(id)) next.delete(id);
			else next.add(id);
			return next;
		});
	const expandAll = () => setFlipped(new Set(defaultCollapsed ? deviceIds : []));
	const collapseAll = () => setFlipped(new Set(defaultCollapsed ? [] : deviceIds));
	const viewportRef = useRef<HTMLDivElement>(null);
	const [viewportWidth, setViewportWidth] = useState(1200);
	useEffect(() => {
		const element = viewportRef.current;
		if (!equipment || !element) return;
		const update = () => setViewportWidth(element.clientWidth || 1200);
		update();
		if (typeof ResizeObserver !== "undefined") {
			const observer = new ResizeObserver(update);
			observer.observe(element);
			return () => observer.disconnect();
		}
		window.addEventListener("resize", update);
		return () => window.removeEventListener("resize", update);
	}, [equipment]);
	const compact = equipment && viewportWidth < 700;
	const leftWidth = compact
		? Math.min(280, Math.max(180, Math.floor(viewportWidth * 0.65)))
		: (styleOptions?.leftWidth ?? (equipment ? 720 : LEFT_GRID_WIDTH_HIER));
	const view = viewOptions ?? BUILT_IN_VIEW;
	// Completion and date follow 侧边文字色 when it is set, otherwise the grid text color.
	const sideTextStyle = resolveGanttSideTextStyle(sideTextColor) ?? resolveGanttSideTextStyle(view.colors.text);
	const fontScale = styleOptions?.fontScale ?? 1;
	const labelFontSize = styleOptions?.labelFontSize;
	const rowHeight = styleOptions?.rowHeight ?? (equipment ? 72 : HIER_ROW_HEIGHT);
	const barHeight = Math.min(styleOptions?.barHeight ?? 28, rowHeight - 4);
	const grid = hierGridLayout(equipment, compact, leftWidth, view);

	const fitZoom = defaultZoom === "fit";
	const [scrollEl, setScrollEl] = useState<HTMLDivElement | null>(null);
	const [scrollWidth, setScrollWidth] = useState(0);
	useEffect(() => {
		if (!fitZoom || !scrollEl) return;
		const update = () => setScrollWidth(scrollEl.clientWidth);
		update();
		if (typeof ResizeObserver !== "undefined") {
			const observer = new ResizeObserver(update);
			observer.observe(scrollEl);
			return () => observer.disconnect();
		}
		window.addEventListener("resize", update);
		return () => window.removeEventListener("resize", update);
	}, [fitZoom, scrollEl]);
	// The fitted track stays 2px inside the scroll area so rounding never brings back a horizontal scrollbar.
	const fitPx = fitZoom && scrollWidth > leftWidth ? scrollWidth - leftWidth - 2 : undefined;

	const projectDates = useMemo(
		() =>
			majorProjects
				.flatMap((p) =>
					p.subprojects.flatMap((sp) =>
						sp.tasks.flatMap((t) => [
							toDateValue(t.planStartDate ?? t.planDate),
							toDateValue(t.planEndDate),
							toDateValue(t.actualStartDate),
							toDateValue(t.actualDate),
						]),
					),
				)
				.filter((value): value is number => value != null),
		[majorProjects],
	);

	const databaseDay = useContext(EquipmentDateContext);
	const allDates = useMemo(() => {
		if (!equipment) return projectDates;
		const ranges = majorProjects
			.flatMap((p) => [toDateValue(p.equipmentPlanStart), toDateValue(p.equipmentPlanEnd)])
			.filter((v) => v != null);
		if (projectDates.length || ranges.length) return [...projectDates, ...ranges];
		return databaseDay == null ? [] : [databaseDay];
	}, [equipment, majorProjects, projectDates, databaseDay]);

	const { zoom, setZoom, scale } = useGanttTimeScale(allDates, defaultZoom, fitPx);

	if (majorProjects.length === 0) {
		return (
			<EmptyShell
				dark={dark}
				message={view.emptyText ?? (equipment ? "当前筛选范围暂无设备。" : "当前筛选范围暂无重大项目。")}
			/>
		);
	}
	if (!scale) {
		return <EmptyShell dark={dark} message="缺少计划日期，无法渲染甘特视图。" />;
	}

	const headerBg = styleOptions?.headerBg ?? (dark ? (equipment ? "#1c4e85" : "rgba(15,23,36,0.95)") : "#f8fafc");
	const rowBg = styleOptions?.rowBg ?? (dark ? (equipment ? "#285f96" : "rgba(15,23,36,0.6)") : "#ffffff");
	const rowHoverBg =
		view.colors.hoverBg ?? (dark ? (equipment ? "#347bb7" : "rgba(59,130,246,0.1)") : "rgba(37,99,235,0.05)");
	const lineColor = view.colors.line ?? (dark ? "rgba(148,163,184,0.16)" : "rgba(148,163,184,0.22)");

	const dateRange = `${formatDateShort(scale.start)} ~ ${formatDateShort(scale.end)}`;
	// compact only happens in equipment mode, which shows the bare range.
	const meta =
		view.hideDateRange || compact ? "" : equipment ? dateRange : `${majorProjects.length} 个重大项目 · ${dateRange}`;
	const toolbarButtonStyle = {
		padding: "4px 10px",
		border: "1px solid #64748b",
		borderRadius: 4,
		fontSize: scaledFontSize(fontScale, 14, 14),
		color: view.colors.toolbarText,
	};
	const expandButtons =
		equipment && !view.hideExpandButtons ? (
			<div style={{ display: "flex", gap: 12, marginLeft: 12 }}>
				<button type="button" style={toolbarButtonStyle} onClick={expandAll}>
					全部展开
				</button>
				<button type="button" style={toolbarButtonStyle} onClick={collapseAll}>
					全部收起
				</button>
			</div>
		) : undefined;
	const legend =
		!view.hideLegend ? (
			<GanttRiskLegend
				dark={dark}
				toneColors={styleOptions?.toneColors}
				fontSize={scaledFontSize(fontScale, equipment ? 14 : 12, 12)}
				labels={view.legendLabels}
				textColor={view.colors.toolbarText}
				todayColor={view.colors.today}
				hideToday={view.hideToday}
			/>
		) : undefined;

	return (
		<div
			ref={viewportRef}
			className="flex flex-col"
			style={{ height: maxHeight ?? 520, minHeight: 0 }}
			role={equipment ? "treegrid" : undefined}
			aria-label={equipment ? "设备采购层级甘特图" : undefined}
		>
			{view.hideZoom && !expandButtons && !legend && !meta ? null : (
				<GanttZoomToolbar
					zoom={zoom}
					setZoom={setZoom}
					dark={dark}
					meta={meta}
					largeText={equipment}
					fontSize={scaledFontSize(fontScale, equipment ? 14 : undefined, 12)}
					fitOption={fitZoom}
					hideZoom={view.hideZoom}
					zoomLabel={view.zoomLabel}
					textColor={view.colors.toolbarText}
					actions={expandButtons}
					extra={legend}
				/>
			)}
			<div
				ref={setScrollEl}
				className="rounded-xl overflow-auto border"
				style={{
					flex: "1 1 0",
					minHeight: 120,
					overflowX: fitZoom ? "auto" : "scroll",
					overflowY: "auto",
					borderColor: lineColor,
					background: styleOptions?.rowBg ?? (dark ? (equipment ? "#285f96" : "rgba(15,23,36,0.4)") : "#fff"),
				}}
			>
				<div style={{ minWidth: "100%", width: leftWidth + scale.totalPx }}>
					{/* Sticky header */}
					<div
						className="flex sticky top-0 z-20"
						style={{
							top: equipment ? 0 : undefined,
							background: headerBg,
							borderBottom: `1px solid ${lineColor}`,
							height: HEADER_HEIGHT,
						}}
					>
						<HierGridHeader
							compact={compact}
							leftWidth={leftWidth}
							equipment={equipment}
							dark={dark}
							headerBg={headerBg}
							lineColor={lineColor}
							fontScale={fontScale}
							labelFontSize={labelFontSize}
							grid={grid}
							textColor={view.colors.headerText}
						/>
						<GanttTimelineHeader
							scale={scale}
							dark={dark}
							largeText={equipment}
							fontSize={styleOptions?.axisFontSize ?? scaledFontSize(fontScale, equipment ? 14 : undefined, 11)}
							textColor={view.colors.headerText}
							lineColor={view.colors.line}
						/>
					</div>

					{(equipment ? equipmentRows : majorProjects.map((project) => ({ project }))).map((row) => (
						<HierGanttRow
							key={equipment ? row.project.equipmentId : row.project.name}
							project={row.project}
							treeRow={equipment ? row : undefined}
							compact={compact}
							leftWidth={leftWidth}
							onToggle={toggle}
							scale={scale}
							dark={dark}
							rowBg={rowBg}
							rowHoverBg={rowHoverBg}
							lineColor={lineColor}
							sideTextStyle={sideTextStyle}
							onProjectClick={onProjectClick}
							rowHeight={rowHeight}
							barHeight={barHeight}
							fontScale={fontScale}
							labelFontSize={labelFontSize}
							toneColors={styleOptions?.toneColors}
							grid={grid}
							view={view}
						/>
					))}
				</div>
			</div>
		</div>
	);
}

type HierGridLayout = {
	template: string;
	show: Record<GanttGridColumnKey, boolean>;
	headers: Record<"name" | GanttGridColumnKey, string>;
};

/**
 * Left grid: name, unit / person, completion, date. The equipment name takes the remaining room, and a grid
 * narrowed below the built-in 720px (ganttLeftWidth) shrinks the three fixed columns; the compact (narrow
 * viewport) equipment grid keeps only the name and completion. Screen config can rename, hide or size the last three.
 */
function hierGridLayout(
	equipment: boolean | undefined,
	compact: boolean | undefined,
	leftWidth: number,
	view: GanttViewOptions,
): HierGridLayout {
	const builtIn: Record<GanttGridColumnKey, string | null> = !equipment
		? { unit: "1fr", rate: "0.7fr", date: "0.8fr" }
		: compact
			? { unit: null, rate: "60px", date: null }
			: leftWidth < 720
				? { unit: "128px", rate: "72px", date: "100px" }
				: { unit: "156px", rate: "84px", date: "104px" };
	const tracks = [equipment ? "minmax(0, 1fr)" : "1.5fr"];
	const show = {} as Record<GanttGridColumnKey, boolean>;
	for (const key of ["unit", "rate", "date"] as const) {
		const column = view.columns[key];
		const track = builtIn[key];
		show[key] = track != null && !column?.hidden;
		if (track == null || !show[key]) continue;
		tracks.push(column?.width != null && !compact ? `${column.width}px` : track);
	}
	return {
		template: tracks.join(" "),
		show,
		headers: {
			name: view.nameHeader ?? (equipment ? "设备层级 / 序号" : "重大项目"),
			unit: view.columns.unit?.header ?? (equipment ? "责任单位 / 责任人" : "责任科室 / 经理"),
			rate: view.columns.rate?.header ?? "完成率",
			date: view.columns.date?.header ?? (equipment ? "后墙时间" : "交付日期"),
		},
	};
}

function HierGridHeader({
	compact,
	leftWidth,
	equipment,
	dark,
	headerBg,
	lineColor,
	fontScale,
	labelFontSize,
	grid,
	textColor,
}: {
	compact?: boolean;
	leftWidth: number;
	equipment?: boolean;
	dark?: boolean;
	headerBg: string;
	lineColor: string;
	fontScale: number;
	labelFontSize?: number;
	grid: HierGridLayout;
	textColor?: string;
}) {
	const text = dark ? "text-white/70" : "text-[#475569]";
	return (
		<div
			className={`sticky left-0 z-30 flex-shrink-0 grid gap-3 items-center px-4 text-xs font-semibold ${text}`}
			style={{
				width: leftWidth,
				left: 0,
				gap: 12,
				padding: "0 16px",
				height: HEADER_HEIGHT,
				fontSize: labelFontSize ?? scaledFontSize(fontScale, equipment ? (compact ? 14 : 16) : undefined, 12),
				gridTemplateColumns: grid.template,
				background: headerBg,
				borderRight: `1px solid ${lineColor}`,
				color: textColor,
			}}
		>
			<span>{grid.headers.name}</span>
			{grid.show.unit ? <span>{grid.headers.unit}</span> : null}
			{grid.show.rate ? <span className="text-right">{grid.headers.rate}</span> : null}
			{grid.show.date ? <span className="text-right">{grid.headers.date}</span> : null}
		</div>
	);
}

function HierGanttRow({
	compact,
	leftWidth,
	treeRow,
	onToggle,
	project,
	scale,
	dark,
	rowBg,
	rowHoverBg,
	lineColor,
	sideTextStyle,
	onProjectClick,
	rowHeight,
	barHeight,
	fontScale,
	labelFontSize,
	toneColors,
	grid,
	view,
}: {
	compact?: boolean;
	leftWidth: number;
	treeRow?: EquipmentGanttRow;
	onToggle?: (id: string) => void;
	project: MajorProject;
	scale: TimeScale;
	dark?: boolean;
	rowBg: string;
	rowHoverBg: string;
	lineColor: string;
	sideTextStyle?: { color: string };
	onProjectClick?: (project: MajorProject) => void;
	rowHeight: number;
	barHeight: number;
	fontScale: number;
	labelFontSize?: number;
	toneColors?: GanttStyleOptions["toneColors"];
	grid: HierGridLayout;
	view: GanttViewOptions;
}) {
	const today = useContext(EquipmentDateContext);
	const { orgShortNameMap } = useScreenRuntime();
	const font = (px: number | undefined, classPx: number) => scaledFontSize(fontScale, px, classPx);
	// Left grid text: a configured 任务列字号 replaces every built-in size there; unset keeps them.
	const labelFont = (px: number | undefined, classPx: number) => labelFontSize ?? font(px, classPx);
	const allTasks = project.subprojects.flatMap((sp) => sp.tasks);
	const dates = (
		treeRow
			? [toDateValue(project.equipmentPlanStart), toDateValue(project.equipmentPlanEnd)]
			: allTasks.map((t) => toDateValue(t.planDate))
	).filter((v): v is number => v != null);

	const interactive = typeof onProjectClick === "function";
	const triggerClick = () => {
		onProjectClick?.(project);
	};
	const [hovered, setHovered] = useState(false);
	const effectiveBg = hovered && interactive ? rowHoverBg : rowBg;

	const tone = treeRow
		? project.equipmentTone
		: (project.kpi?.highRiskCount ?? 0) > 0
			? "high"
			: (project.kpi?.delayDays ?? 0) > 0
				? "warn"
				: "normal";

	// Compute bar position only if we have data
	let leftPx = 0;
	let widthPx = 0;
	let hasBar = false;
	if (dates.length > 0) {
		const { min: projectStart, max: projectEnd } = minMax(dates);
		leftPx = scale.toPx(projectStart);
		widthPx = scale.widthPx(projectStart, projectEnd);
		hasBar = true;
	}

	const todayPx = today == null ? null : scale.toPx(today);
	const showToday = !view.hideToday && todayPx != null && todayPx >= 0 && todayPx <= scale.totalPx;
	const indent = view.indent ?? 16;
	const countLabel =
		widthPx > 120
			? treeRow
				? `${allTasks.length} 节点`
				: `${project.subprojects.length} 子项目 · ${allTasks.length} 任务`
			: widthPx > 48
				? `${allTasks.length} ${treeRow ? "节点" : "任务"}`
				: "";
	const barText =
		view.barLabel === "none" ? "" : view.barLabel === "name" ? (widthPx > 48 ? project.name : "") : countLabel;

	return (
		<div
			className="flex"
			style={{
				height: rowHeight,
				borderBottom: `1px solid ${lineColor}`,
				cursor: interactive ? "pointer" : undefined,
			}}
			data-equipment-id={treeRow?.project.equipmentId}
			aria-level={treeRow ? treeRow.depth + 1 : undefined}
			role={treeRow ? "row" : interactive ? "button" : undefined}
			tabIndex={interactive ? 0 : undefined}
			onClick={interactive ? triggerClick : undefined}
			onMouseEnter={() => setHovered(true)}
			onMouseLeave={() => setHovered(false)}
			onKeyDown={
				interactive
					? (event) => {
							if (event.target !== event.currentTarget) return;
							if (event.key === "Enter" || event.key === " ") {
								event.preventDefault();
								triggerClick();
							}
						}
					: undefined
			}
		>
			{/* Sticky left grid cell: on a device with children a click folds/unfolds it; the timeline opens details */}
			<div
				className="sticky left-0 z-10 flex-shrink-0 grid gap-3 items-center px-4"
				onClick={
					treeRow?.hasChildren
						? (event) => {
								event.stopPropagation();
								onToggle?.(project.equipmentId);
							}
						: undefined
				}
				style={{
					width: leftWidth,
					left: 0,
					gap: 12,
					padding: "0 16px",
					gridTemplateColumns: grid.template,
					background: treeRow && dark ? rowBg : effectiveBg,
					borderRight: `1px solid ${lineColor}`,
				}}
			>
				<div
					className={`flex flex-col gap-0.5 min-w-0 text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}
					style={{ fontSize: labelFont(treeRow ? 14 : undefined, 12), color: view.colors.text }}
				>
					<div
						className="flex items-center min-w-0"
						style={treeRow ? { paddingLeft: treeRow.depth * (compact ? Math.min(10, indent) : indent) } : undefined}
					>
						{treeRow ? (
							treeRow.hasChildren ? (
								<button
									type="button"
									className="w-5 flex-shrink-0"
									style={{ width: 24, flexShrink: 0, fontSize: font(18, 18) }}
									aria-label={`${treeRow.expanded ? "收起" : "展开"}${project.name}`}
									aria-expanded={treeRow.expanded}
									onClick={(event) => {
										event.stopPropagation();
										onToggle?.(project.equipmentId);
									}}
								>
									{treeRow.expanded ? "▾" : "▸"}
								</button>
							) : (
								<span className="w-5 flex-shrink-0" style={{ width: 24, flexShrink: 0, fontSize: font(18, 18) }} />
							)
						) : null}
						{treeRow ? <span className="mr-1.5 flex-shrink-0">{project.seqNo}</span> : null}
						<strong
							className={`truncate text-[14px] ${dark ? "text-[#e8ecf2]" : "text-[#0f172a]"}`}
							style={{ fontSize: labelFont(treeRow ? (compact ? 16 : 18) : undefined, 14), color: view.colors.text }}
							title={project.name}
						>
							{project.name}
						</strong>
					</div>
					{view.hideSubline ? null : (
						<span className="truncate">
							{treeRow
								? `${project.equipmentId} · ${allTasks.length} 节点`
								: `${project.subprojects.length} 子项目 · ${allTasks.length} 任务`}
						</span>
					)}
				</div>
				<span
					hidden={!grid.show.unit}
					className={`truncate text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}
					style={{ fontSize: labelFont(treeRow ? 16 : undefined, 12), color: view.colors.text }}
				>
					{formatGanttUnit(project.responsibleDept, orgShortNameMap)}
					{project.manager ? ` · ${project.manager}` : ""}
				</span>
				<span
					hidden={!grid.show.rate}
					className="text-right text-[18px] font-bold"
					style={{ ...sideTextStyle, fontSize: labelFont(treeRow ? (compact ? 18 : 20) : undefined, 18) }}
				>
					{treeRow && project.kpi?.completionRate == null ? "—" : `${project.kpi?.completionRate ?? 0}%`}
				</span>
				<span
					hidden={!grid.show.date}
					className="text-right text-xs"
					style={{ ...sideTextStyle, fontSize: labelFont(treeRow ? 16 : undefined, 12) }}
				>
					{project.plannedDeliveryDate ?? "--"}
				</span>
			</div>

			{/* Right side: timeline track */}
			<div className="relative flex-shrink-0" style={{ width: scale.totalPx, background: effectiveBg }}>
				<GanttTrackGrid scale={scale} dark={dark} lineColor={view.colors.line} />
				{hasBar ? (
					<div
						data-gantt-tone={treeRow ? tone : undefined}
						className="absolute inline-flex items-center justify-center px-3 rounded-full text-white text-xs whitespace-nowrap overflow-hidden shadow-[0_6px_14px_rgba(15,23,42,0.12)] z-[2]"
						style={{
							left: leftPx,
							width: widthPx,
							top: (rowHeight - barHeight) / 2,
							fontSize: font(treeRow ? 14 : undefined, 12),
							height: barHeight,
							background: resolveToneBackground(tone, toneColors),
							borderRadius: treeRow ? barHeight / 2 : undefined,
							color: view.colors.barText,
						}}
					>
						{barText}
					</div>
				) : treeRow ? (
					<span
						className="absolute left-4 text-xs opacity-60"
						style={{ top: "50%", transform: "translateY(-50%)", fontSize: font(14, 14) }}
					>
						{view.noPlanText ?? "暂无节点计划"}
					</span>
				) : null}
				{showToday ? (
					<div
						className="absolute top-0 bottom-0 w-0.5 bg-red-500/60 pointer-events-none z-[4]"
						style={{ left: todayPx, background: view.colors.today }}
					/>
				) : null}
			</div>
		</div>
	);
}
