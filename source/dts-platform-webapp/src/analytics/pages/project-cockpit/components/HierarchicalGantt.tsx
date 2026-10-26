// @ts-nocheck — shared with the existing project gantt presentation.
import { useEffect, useMemo, useRef, useState } from "react";
import { GanttRiskLegend } from "./GanttRiskLegend";
import type { MajorProject } from "../../screens/types";
import {
	flattenEquipmentProjects,
	type EquipmentGanttProject,
	type EquipmentGanttRow,
} from "../utils/equipmentGanttAdapter";
import { type GanttStyleOptions, resolveGanttSideTextStyle } from "./projectGanttBoard.helpers";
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
	type ZoomLevel,
	type TimeScale,
} from "./GanttTimeline";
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
}: {
	equipment?: boolean;
	majorProjects: MajorProject[];
	onProjectClick?: (project: MajorProject) => void;
	maxHeight?: number;
	dark?: boolean;
	sideTextColor?: string;
	defaultZoom?: ZoomLevel;
	styleOptions?: GanttStyleOptions;
	/** Equipment mode: every device starts folded (gantt-chart config ganttDefaultCollapsed). */
	defaultCollapsed?: boolean;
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
	const sideTextStyle = resolveGanttSideTextStyle(sideTextColor);
	const fontScale = styleOptions?.fontScale ?? 1;
	const rowHeight = styleOptions?.rowHeight ?? (equipment ? 72 : HIER_ROW_HEIGHT);
	const barHeight = Math.min(styleOptions?.barHeight ?? 28, rowHeight - 4);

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

	const allDates = useMemo(() => {
		if (!equipment) return projectDates;
		const ranges = majorProjects
			.flatMap((p) => [toDateValue(p.equipmentPlanStart), toDateValue(p.equipmentPlanEnd)])
			.filter((v) => v != null);
		return projectDates.length || ranges.length ? [...projectDates, ...ranges] : [Date.now()];
	}, [equipment, majorProjects, projectDates]);

	const { zoom, setZoom, scale } = useGanttTimeScale(allDates, defaultZoom);

	if (majorProjects.length === 0) {
		return <EmptyShell dark={dark} message={equipment ? "当前筛选范围暂无设备。" : "当前筛选范围暂无重大项目。"} />;
	}
	if (!scale) {
		return <EmptyShell dark={dark} message="缺少计划日期，无法渲染甘特视图。" />;
	}

	const headerBg = styleOptions?.headerBg ?? (dark ? (equipment ? "#1c4e85" : "rgba(15,23,36,0.95)") : "#f8fafc");
	const rowBg = styleOptions?.rowBg ?? (dark ? (equipment ? "#285f96" : "rgba(15,23,36,0.6)") : "#ffffff");
	const rowHoverBg = dark ? (equipment ? "#347bb7" : "rgba(59,130,246,0.1)") : "rgba(37,99,235,0.05)";
	const lineColor = dark ? "rgba(148,163,184,0.16)" : "rgba(148,163,184,0.22)";

	const dateRange = `${formatDateShort(scale.start)} ~ ${formatDateShort(scale.end)}`;
	const meta = equipment ? (compact ? "" : dateRange) : `${majorProjects.length} 个重大项目 · ${dateRange}`;

	return (
		<div
			ref={viewportRef}
			className="flex flex-col"
			style={equipment ? { height: maxHeight ?? 520, minHeight: 0 } : undefined}
			role={equipment ? "treegrid" : undefined}
			aria-label={equipment ? "设备采购层级甘特图" : undefined}
		>
			<GanttZoomToolbar
				zoom={zoom}
				setZoom={setZoom}
				dark={dark}
				meta={meta}
				largeText={equipment}
				fontSize={scaledFontSize(fontScale, equipment ? 14 : undefined, 12)}
			/>
			{equipment ? (
				<div
					style={{
						display: "flex",
						flexWrap: "wrap",
						alignItems: "center",
						justifyContent: "space-between",
						gap: "8px 16px",
						paddingBottom: 8,
						fontSize: scaledFontSize(fontScale, 14, 14),
						flexShrink: 0,
					}}
				>
					<div style={{ display: "flex", gap: 12 }}>
						<button
							type="button"
							style={{
								padding: "4px 10px",
								border: "1px solid #64748b",
								borderRadius: 4,
								fontSize: scaledFontSize(fontScale, 14, 14),
							}}
							onClick={expandAll}
						>
							全部展开
						</button>
						<button
							type="button"
							style={{
								padding: "4px 10px",
								border: "1px solid #64748b",
								borderRadius: 4,
								fontSize: scaledFontSize(fontScale, 14, 14),
							}}
							onClick={collapseAll}
						>
							全部收起
						</button>
					</div>
					<GanttRiskLegend
						dark={dark}
						toneColors={styleOptions?.toneColors}
						fontSize={scaledFontSize(fontScale, 14, 14)}
					/>
				</div>
			) : null}
			<div
				className="rounded-xl overflow-auto border"
				style={{
					maxHeight: equipment ? undefined : (maxHeight ?? 520),
					flex: equipment ? "1 1 0" : undefined,
					minHeight: equipment ? 120 : undefined,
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
						/>
						<GanttTimelineHeader
							scale={scale}
							dark={dark}
							largeText={equipment}
							fontSize={scaledFontSize(fontScale, equipment ? 14 : undefined, 11)}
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
							toneColors={styleOptions?.toneColors}
						/>
					))}
				</div>
			</div>
		</div>
	);
}

/** Equipment left grid: name, unit / person, completion, back-wall date. A grid narrowed below the built-in
 * 720px (ganttLeftWidth) shrinks the three fixed columns so the device name keeps most of the room. */
function equipmentGridColumns(leftWidth: number): string {
	return leftWidth < 720 ? "minmax(0, 1fr) 128px 72px 100px" : "minmax(0, 1fr) 156px 84px 104px";
}

function HierGridHeader({
	compact,
	leftWidth,
	equipment,
	dark,
	headerBg,
	lineColor,
	fontScale,
}: {
	compact?: boolean;
	leftWidth: number;
	equipment?: boolean;
	dark?: boolean;
	headerBg: string;
	lineColor: string;
	fontScale: number;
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
				fontSize: scaledFontSize(fontScale, equipment ? (compact ? 14 : 16) : undefined, 12),
				gridTemplateColumns: equipment
					? compact
						? "minmax(0, 1fr) 60px"
						: equipmentGridColumns(leftWidth)
					: "1.5fr 1fr 0.7fr 0.8fr",
				background: headerBg,
				borderRight: `1px solid ${lineColor}`,
			}}
		>
			<span>{equipment ? "设备层级 / 序号" : "重大项目"}</span>
			{!compact ? <span>{equipment ? "责任单位 / 责任人" : "责任科室 / 经理"}</span> : null}
			<span className="text-right">完成率</span>
			{!compact ? <span className="text-right">{equipment ? "后墙时间" : "交付日期"}</span> : null}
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
	toneColors,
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
	toneColors?: GanttStyleOptions["toneColors"];
}) {
	const font = (px: number | undefined, classPx: number) => scaledFontSize(fontScale, px, classPx);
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

	const todayPx = scale.toPx(Date.now());
	const showToday = todayPx >= 0 && todayPx <= scale.totalPx;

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
					gridTemplateColumns: treeRow
						? compact
							? "minmax(0, 1fr) 60px"
							: equipmentGridColumns(leftWidth)
						: "1.5fr 1fr 0.7fr 0.8fr",
					background: treeRow && dark ? rowBg : effectiveBg,
					borderRight: `1px solid ${lineColor}`,
				}}
			>
				<div
					className={`flex flex-col gap-0.5 min-w-0 text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}
					style={{ fontSize: font(treeRow ? 14 : undefined, 12) }}
				>
					<div
						className="flex items-center min-w-0"
						style={treeRow ? { paddingLeft: treeRow.depth * (compact ? 10 : 16) } : undefined}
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
							style={{ fontSize: font(treeRow ? (compact ? 16 : 18) : undefined, 14) }}
							title={project.name}
						>
							{project.name}
						</strong>
					</div>
					<span className="truncate">
						{treeRow
							? `${project.equipmentId} · ${allTasks.length} 节点`
							: `${project.subprojects.length} 子项目 · ${allTasks.length} 任务`}
					</span>
				</div>
				<span
					hidden={compact}
					className={`truncate text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}
					style={{ fontSize: font(treeRow ? 16 : undefined, 12) }}
				>
					{project.responsibleDept ?? ""}
					{project.manager ? ` · ${project.manager}` : ""}
				</span>
				<span
					className="text-right text-[18px] font-bold"
					style={{ ...sideTextStyle, fontSize: font(treeRow ? (compact ? 18 : 20) : undefined, 18) }}
				>
					{treeRow && project.kpi?.completionRate == null ? "—" : `${project.kpi?.completionRate ?? 0}%`}
				</span>
				<span
					hidden={compact}
					className="text-right text-xs"
					style={{ ...sideTextStyle, fontSize: font(treeRow ? 16 : undefined, 12) }}
				>
					{project.plannedDeliveryDate ?? "--"}
				</span>
			</div>

			{/* Right side: timeline track */}
			<div className="relative flex-shrink-0" style={{ width: scale.totalPx, background: effectiveBg }}>
				<GanttTrackGrid scale={scale} dark={dark} />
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
						}}
					>
						{widthPx > 120
							? treeRow
								? `${allTasks.length} 节点`
								: `${project.subprojects.length} 子项目 · ${allTasks.length} 任务`
							: widthPx > 48
								? `${allTasks.length} ${treeRow ? "节点" : "任务"}`
								: ""}
					</div>
				) : treeRow ? (
					<span
						className="absolute left-4 text-xs opacity-60"
						style={{ top: "50%", transform: "translateY(-50%)", fontSize: font(14, 14) }}
					>
						暂无节点计划
					</span>
				) : null}
				{showToday ? (
					<div
						className="absolute top-0 bottom-0 w-0.5 bg-red-500/60 pointer-events-none z-[4]"
						style={{ left: todayPx }}
					/>
				) : null}
			</div>
		</div>
	);
}
