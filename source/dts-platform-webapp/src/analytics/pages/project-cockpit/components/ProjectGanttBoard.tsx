// @ts-nocheck — migrated from analytics-webapp, pending unused-import cleanup
import { memo, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import type { MajorProject } from "../../screens/types";
import { EquipmentDateContext } from "../utils/equipmentDateContext";
import type { ResolvedDetailField } from "../utils/ganttFields";
import {
	defaultEquipmentFullGrid,
	EQUIPMENT_DETAIL_GRID,
	EquipmentDateCells,
	EquipmentDateHeaders,
	EquipmentDateNote,
	EquipmentDateTrack,
} from "./EquipmentGanttDates";
import { equipmentDateValue } from "./equipmentGanttDates.helpers";
import { DetailFieldCells, DetailFieldHeaders, detailFieldsGrid } from "./GanttDetailFieldCells";
import type { GanttZoom, TimeScale } from "./GanttTimeline";
import {
	EmptyShell,
	FLAT_ROW_HEIGHT,
	formatDateShort,
	GanttTimelineHeader,
	GanttTrackGrid,
	GanttZoomToolbar,
	HEADER_HEIGHT,
	MIN_BAR_PX,
	minMax,
	TONE_BG,
	toDateValue,
	useGanttTimeScale,
} from "./GanttTimeline";
import { HierarchicalGantt } from "./HierarchicalGantt";
import type {
	GanttFlatColumnLayout,
	GanttFlatColumnMode,
	GanttStyleOptions,
	GanttViewOptions,
} from "./projectGanttBoard.helpers";
import {
	getGanttOwnerLabelPlacement,
	resolveGanttBaselineRange,
	resolveGanttFlatColumns,
	resolveGanttSideTextStyle,
} from "./projectGanttBoard.helpers";

export type ProjectGanttTask = {
	id?: string;
	name?: string;
	type?: string;
	planDate?: string;
	planEndDate?: string;
	planStartDate?: string;
	actualStartDate?: string;
	baselineStartDate?: string;
	baselineEndDate?: string;
	actualDate?: string;
	delayDays?: number;
	riskLevel?: string;
	owner?: string;
	majorProjectName?: string;
	subprojectName?: string;
	/** Sprint108 F3-T04: the node's query row by column name, kept only when ganttDetailFields is set. */
	raw?: Record<string, unknown>;
};

type Props = {
	hierarchyMode?: "equipment";
	tasks?: ProjectGanttTask[];
	majorProjects?: MajorProject[];
	renderMode?: "flat" | "hierarchical";
	onTaskClick?: (task: ProjectGanttTask) => void;
	onProjectClick?: (project: MajorProject) => void;
	highlightedTaskName?: string;
	maxHeight?: number;
	sideTextColor?: string;
	dark?: boolean;
	defaultZoom?: GanttZoom;
	/** Flat mode only: left-grid columns; omitted keeps the default PJM layout. */
	flatColumns?: GanttFlatColumnMode;
	/** Flat equipment detail only: configured columns replace the date columns (sprint108 F3-T04). */
	detailFields?: ResolvedDetailField[];
	/** Hierarchical mode only: screen-configured colors and sizes. */
	styleOptions?: GanttStyleOptions;
	/** Hierarchical equipment mode only: every device starts folded. */
	defaultCollapsed?: boolean;
	/** Hierarchical mode only: screen-configured toolbar, grid columns, wording and line colors. */
	viewOptions?: GanttViewOptions;
};

// ──────────────────────────────────────────────────────────────────────────
// Time scale (enhancement B — zoom: day / week / month / quarter)
// ──────────────────────────────────────────────────────────────────────────

type GroupedProject = {
	name: string;
	tasks: ProjectGanttTask[];
};

function groupByProject(tasks: ProjectGanttTask[]): GroupedProject[] {
	const map = new Map<string, ProjectGanttTask[]>();
	for (const task of tasks) {
		const key = task.majorProjectName ?? "未分组";
		const list = map.get(key);
		if (list) {
			list.push(task);
		} else {
			map.set(key, [task]);
		}
	}
	return Array.from(map.entries()).map(([name, items]) => ({ name, tasks: items }));
}

/* ── Gantt bar gradient backgrounds (aligned to dashboard palette) ── */
/* ── Owner outside-label tone styles ── */
const OWNER_TONE_LIGHT: Record<string, string> = {
	normal: "border-blue-600/[0.18] bg-blue-50 text-blue-800",
	warn: "border-amber-600/20 bg-orange-50 text-amber-700",
	high: "border-red-600/20 bg-red-50 text-red-700",
};

const OWNER_TONE_DARK: Record<string, string> = {
	normal: "border-blue-500/[0.35] bg-blue-600/[0.22] text-blue-300",
	warn: "border-amber-400/[0.35] bg-amber-600/[0.22] text-yellow-300",
	high: "border-red-500/[0.35] bg-red-600/[0.22] text-red-300",
};

// ──────────────────────────────────────────────────────────────────────────
// Entry
// ──────────────────────────────────────────────────────────────────────────

export function ProjectGanttBoard(props: Props) {
	if (props.renderMode === "hierarchical" && props.majorProjects) {
		return (
			<HierarchicalGantt
				majorProjects={props.majorProjects}
				equipment={props.hierarchyMode === "equipment"}
				onProjectClick={props.onProjectClick}
				maxHeight={props.maxHeight}
				dark={props.dark}
				sideTextColor={props.sideTextColor}
				defaultZoom={props.defaultZoom}
				styleOptions={props.styleOptions}
				defaultCollapsed={props.defaultCollapsed}
				viewOptions={props.viewOptions}
			/>
		);
	}
	return (
		<FlatGantt
			equipment={props.hierarchyMode === "equipment"}
			tasks={props.tasks ?? []}
			maxHeight={props.maxHeight}
			onTaskClick={props.onTaskClick}
			sideTextColor={props.sideTextColor}
			dark={props.dark}
			highlightedTaskName={props.highlightedTaskName}
			defaultZoom={props.defaultZoom}
			columns={resolveGanttFlatColumns(props.flatColumns)}
			detailFields={props.detailFields}
			styleOptions={props.styleOptions}
		/>
	);
}

// ──────────────────────────────────────────────────────────────────────────
// FlatGantt — two-pane layout with sticky left grid + scrollable timeline
// ──────────────────────────────────────────────────────────────────────────

function FlatGantt({
	equipment,
	tasks,
	maxHeight,
	onTaskClick,
	sideTextColor,
	dark,
	highlightedTaskName,
	defaultZoom,
	columns,
	detailFields,
	styleOptions,
}: {
	equipment?: boolean;
	columns: GanttFlatColumnLayout;
	detailFields?: ResolvedDetailField[];
	tasks: ProjectGanttTask[];
	maxHeight?: number;
	onTaskClick?: (task: ProjectGanttTask) => void;
	sideTextColor?: string;
	dark?: boolean;
	highlightedTaskName?: string;
	defaultZoom?: GanttZoom;
	styleOptions?: GanttStyleOptions;
}) {
	// Equipment details measure the board so the grid and a fitted timeline share its width.
	const [boardEl, setBoardEl] = useState<HTMLDivElement | null>(null);
	const [boardWidth, setBoardWidth] = useState(0);
	useEffect(() => {
		if (!equipment || !boardEl) return;
		const update = () => setBoardWidth(boardEl.clientWidth);
		update();
		if (typeof ResizeObserver !== "undefined") {
			const observer = new ResizeObserver(update);
			observer.observe(boardEl);
			return () => observer.disconnect();
		}
		window.addEventListener("resize", update);
		return () => window.removeEventListener("resize", update);
	}, [equipment, boardEl]);
	const [fullGridChoice, setFullGridChoice] = useState<boolean | null>(null);
	const fullGrid = fullGridChoice ?? defaultEquipmentFullGrid(boardWidth);
	const equipmentGrid = detailFields?.length
		? detailFieldsGrid(detailFields.length, !fullGrid)
		: fullGrid
			? EQUIPMENT_DETAIL_GRID.full
			: EQUIPMENT_DETAIL_GRID.compact;
	const compactGrid = equipment && !fullGrid;
	const gridWidth = equipment ? equipmentGrid.width : columns.width;
	const sideTextStyle = resolveGanttSideTextStyle(sideTextColor);
	const [collapsedGroups, setCollapsedGroups] = useState<Set<string>>(new Set());

	const allDates = useMemo(
		() =>
			tasks
				.flatMap((task) => {
					if (equipment)
						return [
							equipmentDateValue(task.planStartDate ?? task.planDate),
							equipmentDateValue(task.planEndDate),
							equipmentDateValue(task.actualDate),
						];
					const baseline = resolveGanttBaselineRange(task);
					return [
						toDateValue(task.planStartDate ?? task.planDate),
						toDateValue(task.planEndDate),
						toDateValue(task.actualStartDate),
						toDateValue(task.actualDate),
						toDateValue(baseline.startDate),
						toDateValue(baseline.endDate),
					];
				})
				.filter((value): value is number => value != null),
		[tasks, equipment],
	);

	const { zoom, setZoom, scale } = useGanttTimeScale(
		allDates,
		defaultZoom ?? (equipment ? "fit" : undefined),
		equipment && boardWidth > 0 ? boardWidth - gridWidth : undefined,
	);

	const groups = useMemo(() => groupByProject(tasks), [tasks]);
	const useGroups = groups.length > 1;

	const toggleGroup = useCallback((name: string) => {
		setCollapsedGroups((prev) => {
			const next = new Set(prev);
			if (next.has(name)) next.delete(name);
			else next.add(name);
			return next;
		});
	}, []);

	if (tasks.length === 0) {
		return <EmptyShell dark={dark} message="当前筛选范围暂无执行任务。" />;
	}
	if (!scale) {
		return <EmptyShell dark={dark} message="缺少计划日期，无法渲染甘特视图。" />;
	}

	const headerBg = dark ? "rgba(15,23,36,0.95)" : "#f8fafc";
	const rowBg = dark ? "rgba(15,23,36,0.6)" : "#ffffff";
	const lineColor = dark ? "rgba(148,163,184,0.16)" : "rgba(148,163,184,0.22)";
	const rowHoverBg = dark ? "rgba(59,130,246,0.1)" : "rgba(37,99,235,0.05)";

	const meta = `${tasks.length} 项 · ${formatDateShort(scale.start)} ~ ${formatDateShort(scale.end)}`;

	const axisFontSize = styleOptions?.axisFontSize;
	const labelFontSize = styleOptions?.labelFontSize;

	return (
		<div
			className="flex flex-col"
			style={{
				height: maxHeight ?? undefined,
				maxHeight: maxHeight ?? 560,
			}}
		>
			<GanttZoomToolbar
				zoom={zoom}
				setZoom={setZoom}
				dark={dark}
				meta={meta}
				fontSize={axisFontSize}
				fitOption={equipment}
				actions={
					equipment ? (
						<button
							type="button"
							className="text-xs rounded-md"
							style={{ marginLeft: 8, padding: "4px 10px", border: "1px solid #64748b", color: "#334155" }}
							aria-pressed={fullGrid}
							onClick={() => setFullGridChoice(!fullGrid)}
						>
							{fullGrid ? "精简列" : "显示全部列"}
						</button>
					) : undefined
				}
			/>
			{equipment ? <EquipmentDateNote /> : null}
			<div
				className="rounded-xl overflow-auto border"
				ref={equipment ? setBoardEl : undefined}
				data-equipment-detail-scroll={equipment ? "" : undefined}
				style={{
					flex: "1 1 0",
					minHeight: 120,
					overflowX: equipment && zoom === "fit" ? "auto" : "scroll",
					overflowY: "auto",
					borderColor: lineColor,
					background: dark ? "rgba(15,23,36,0.4)" : "#fff",
				}}
			>
				<div style={{ minWidth: "100%", width: gridWidth + scale.totalPx }}>
					{/* Sticky header row */}
					<div
						className="flex sticky top-0 z-20"
						style={{ background: headerBg, borderBottom: `1px solid ${lineColor}`, height: HEADER_HEIGHT }}
					>
						<FlatGridHeader
							equipment={equipment}
							equipmentGrid={equipmentGrid}
							detailFields={detailFields}
							compact={compactGrid}
							dark={dark}
							headerBg={headerBg}
							lineColor={lineColor}
							columns={columns}
							labelFontSize={labelFontSize}
						/>
						<GanttTimelineHeader scale={scale} dark={dark} fontSize={axisFontSize} />
					</div>

					{/* Body rows */}
					{useGroups
						? groups.map((group) => {
								const collapsed = collapsedGroups.has(group.name);
								return (
									<div key={group.name}>
										<div
											className="flex items-center gap-2 py-2 px-3 cursor-pointer select-none sticky z-10"
											style={{
												left: 0,
												borderBottom: `1px solid ${lineColor}`,
												background: dark ? "rgba(15,23,36,0.85)" : "#f1f5f9",
												color: dark ? "#e8ecf2" : "inherit",
											}}
											onClick={() => toggleGroup(group.name)}
										>
											<span className={`text-xs ${dark ? "text-white/50" : "text-gray-400"}`}>
												{collapsed ? "▸" : "▾"}
											</span>
											<strong>{group.name}</strong>
											<span className={`text-xs ${dark ? "text-white/50" : "text-[#475569]"}`}>
												{group.tasks.length} 项
											</span>
										</div>
										{!collapsed &&
											group.tasks.map((task) => (
												<FlatGanttRow
													equipment={equipment}
													equipmentGrid={equipmentGrid}
													detailFields={detailFields}
													compact={compactGrid}
													key={task.id ?? task.name}
													task={task}
													scale={scale}
													dark={dark}
													rowBg={rowBg}
													rowHoverBg={rowHoverBg}
													lineColor={lineColor}
													sideTextStyle={sideTextStyle}
													highlightedTaskName={highlightedTaskName}
													onTaskClick={onTaskClick}
													columns={columns}
												/>
											))}
									</div>
								);
							})
						: tasks.map((task) => (
								<FlatGanttRow
									equipment={equipment}
									equipmentGrid={equipmentGrid}
									detailFields={detailFields}
									compact={compactGrid}
									key={task.id ?? task.name}
									task={task}
									scale={scale}
									dark={dark}
									rowBg={rowBg}
									rowHoverBg={rowHoverBg}
									lineColor={lineColor}
									sideTextStyle={sideTextStyle}
									highlightedTaskName={highlightedTaskName}
									onTaskClick={onTaskClick}
									columns={columns}
								/>
							))}
				</div>
			</div>
		</div>
	);
}

function FlatGridHeader({
	equipment,
	equipmentGrid,
	detailFields,
	compact,
	dark,
	headerBg,
	lineColor,
	columns,
	labelFontSize,
}: {
	equipment?: boolean;
	equipmentGrid: { width: number; template: string };
	detailFields?: ResolvedDetailField[];
	compact?: boolean;
	columns: GanttFlatColumnLayout;
	dark?: boolean;
	headerBg: string;
	lineColor: string;
	labelFontSize?: number;
}) {
	const text = dark ? "text-white/70" : "text-[#475569]";
	return (
		<div
			data-equipment-detail-grid={equipment ? "" : undefined}
			className={`sticky left-0 z-30 flex-shrink-0 grid gap-3 items-center px-4 text-xs font-semibold ${text}`}
			style={{
				width: equipment ? equipmentGrid.width : columns.width,
				height: HEADER_HEIGHT,
				gridTemplateColumns: equipment ? equipmentGrid.template : columns.template,
				background: headerBg,
				fontSize: labelFontSize ?? (equipment ? 14 : undefined),
				borderRight: `1px solid ${lineColor}`,
			}}
		>
			{equipment ? (
				<>
					<span>任务</span>
					{compact ? null : <span>责任人</span>}
					{detailFields?.length ? (
						<DetailFieldHeaders fields={detailFields} />
					) : (
						<EquipmentDateHeaders compact={compact} />
					)}
				</>
			) : (
				<>
					{columns.columns.map((column) => (
						<span key={column.key} className={column.key === "delay" ? "text-right" : undefined}>
							{column.label}
						</span>
					))}
				</>
			)}
		</div>
	);
}

const FlatGanttRow = memo(function FlatGanttRow({
	equipment,
	equipmentGrid,
	detailFields,
	compact,
	task,
	scale,
	dark,
	rowBg,
	rowHoverBg,
	lineColor,
	sideTextStyle,
	highlightedTaskName,
	onTaskClick,
	columns,
}: {
	equipment?: boolean;
	equipmentGrid: { width: number; template: string };
	detailFields?: ResolvedDetailField[];
	compact?: boolean;
	columns: GanttFlatColumnLayout;
	task: ProjectGanttTask;
	scale: TimeScale;
	dark?: boolean;
	rowBg: string;
	rowHoverBg: string;
	lineColor: string;
	sideTextStyle?: { color: string };
	highlightedTaskName?: string;
	onTaskClick?: (task: ProjectGanttTask) => void;
}) {
	// Plan range (gray backdrop) — 计划开始 → 计划完成
	const planStart = toDateValue(task.planStartDate ?? task.planDate) ?? scale.start;
	const planEnd = toDateValue(task.planEndDate) ?? planStart;
	// Actual range (colored overlay) — 实际开始 → 实际完成
	const actualStart = toDateValue(task.actualStartDate);
	const actualEnd = toDateValue(task.actualDate);
	const hasActualStart = actualStart != null;
	const hasActualEnd = actualEnd != null;
	const isOngoing = hasActualStart && !hasActualEnd;
	const isUnstarted = !hasActualStart;
	// Effective actual bar: [actualStart, actualEnd || today], today being the database day (sprint108 D20). Without
	// one an open task is drawn up to its plan end, or one day when that is missing or earlier.
	const today = useContext(EquipmentDateContext);
	const openEnd = today ?? Math.max(planEnd, (actualStart ?? planStart) + 86_400_000);
	const actual = hasActualEnd ? actualEnd! : hasActualStart ? openEnd : planStart;
	const hasSpan =
		(Boolean(task.planStartDate) && planEnd > planStart) ||
		(hasActualStart && hasActualEnd && actual > actualStart!);
	const isMilestone = task.type === "里程碑节点" && !hasSpan;
	const isHighlighted = !!highlightedTaskName && highlightedTaskName === task.name;

	// Pixel positions against the current scale
	const planLeftPx = scale.toPx(planStart);
	const planWidthPx = scale.widthPx(planStart, planEnd);
	const actLeftPx = hasActualStart ? scale.toPx(actualStart!) : planLeftPx;
	const actWidthPx = hasActualStart ? scale.widthPx(actualStart!, Math.max(actualStart!, actual)) : 0;
	const todayPx = today == null ? null : scale.toPx(today);
	const showToday = todayPx != null && todayPx >= 0 && todayPx <= scale.totalPx;

	const tone = task.riskLevel === "高" ? "high" : (task.delayDays ?? 0) > 0 ? "warn" : "normal";
	const owner = String(task.owner ?? "").trim();
	// The compact equipment grid drops the owner column, so the owner leads the row's second line.
	const subtitle = compact
		? [owner && `责任人 ${owner}`, task.subprojectName].filter(Boolean).join(" · ")
		: task.subprojectName;
	// Convert px back to percent of track width just for the owner-label heuristic
	const leftPctForOwner = (actLeftPx / Math.max(1, scale.totalPx)) * 100;
	const widthPctForOwner = (actWidthPx / Math.max(1, scale.totalPx)) * 100;
	const ownerPlacement = owner ? getGanttOwnerLabelPlacement(leftPctForOwner, widthPctForOwner) : "inside";

	const delayDays = task.delayDays ?? 0;
	const deviationLabel = delayDays > 0 ? `+${delayDays}天` : delayDays < 0 ? `${delayDays}天` : null;
	const deviationColor = delayDays > 0 ? "#dc2626" : "#16a34a";
	const rowInteractive = typeof onTaskClick === "function";
	const triggerTaskClick = () => {
		onTaskClick?.(task);
	};

	const barStyle: React.CSSProperties = {
		left: actLeftPx,
		width: Math.max(0, actWidthPx),
	};
	if (isUnstarted) {
		// 未开始 — 不显示实际条（只显示计划底色条）
		barStyle.display = "none";
	} else if (isOngoing) {
		barStyle.border = "2px dashed currentColor";
		barStyle.background = "none";
		barStyle.color = dark ? "rgba(255,255,255,0.5)" : "#6b7280";
		barStyle.boxShadow = "none";
	} else {
		barStyle.background = TONE_BG[tone];
	}
	if (isHighlighted && !isUnstarted) {
		barStyle.boxShadow = "0 0 0 3px rgba(239,68,68,0.5), 0 8px 16px rgba(15,23,42,0.12)";
	}

	const [hovered, setHovered] = useState(false);
	const effectiveBg = hovered && rowInteractive ? rowHoverBg : rowBg;

	return (
		<div
			className="flex"
			data-equipment-task={equipment ? task.name : undefined}
			style={{
				height: FLAT_ROW_HEIGHT,
				borderBottom: `1px solid ${lineColor}`,
				cursor: rowInteractive ? "pointer" : undefined,
			}}
			role={rowInteractive ? "button" : undefined}
			tabIndex={rowInteractive ? 0 : undefined}
			onClick={rowInteractive ? triggerTaskClick : undefined}
			onMouseEnter={() => setHovered(true)}
			onMouseLeave={() => setHovered(false)}
			onKeyDown={
				rowInteractive
					? (event) => {
							if (event.key === "Enter" || event.key === " ") {
								event.preventDefault();
								triggerTaskClick();
							}
						}
					: undefined
			}
		>
			{/* Sticky left grid cell */}
			<div
				data-equipment-detail-grid={equipment ? "" : undefined}
				className="sticky left-0 z-10 flex-shrink-0 grid gap-3 items-center px-4"
				style={{
					width: equipment ? equipmentGrid.width : columns.width,
					gridTemplateColumns: equipment ? equipmentGrid.template : columns.template,
					background: effectiveBg,
					borderRight: `1px solid ${lineColor}`,
				}}
			>
				<div className={`flex flex-col gap-0.5 min-w-0 text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}>
					<strong
						className={`truncate text-[13px] ${dark ? "text-[#e8ecf2]" : "text-[#0f172a]"}`}
						title={task.name}
						style={equipment ? { fontSize: 16 } : undefined}
					>
						{task.name}
					</strong>
					{subtitle ? (
						<span className="truncate" title={subtitle}>
							{subtitle}
						</span>
					) : null}
				</div>
				{compact ? null : (
					<span
						className={`truncate text-xs ${dark ? "text-white/85" : "text-[#475569]"}`}
						style={equipment ? { fontSize: 14 } : undefined}
						title={owner || undefined}
					>
						{owner || "--"}
					</span>
				)}
				{equipment ? (
					detailFields?.length ? (
						<DetailFieldCells task={task} fields={detailFields} />
					) : (
						<EquipmentDateCells task={task} compact={compact} />
					)
				) : (
					<>
						{columns.columns.some((column) => column.key === "planStart") ? (
							<span className="text-xs truncate" style={sideTextStyle} title="计划开始日期">
								{task.planStartDate || "--"}
							</span>
						) : null}
						<span className="text-xs truncate" style={sideTextStyle} title="计划完成日期">
							{task.planEndDate || task.planDate || "--"}
						</span>
						<span className="text-xs truncate" style={sideTextStyle} title="实际完成日期">
							{task.actualDate || (task.actualStartDate ? "进行中" : "未开始")}
						</span>
						<span
							className="text-xs text-right"
							style={deviationLabel ? { color: deviationColor, fontWeight: 600 } : sideTextStyle}
						>
							{deviationLabel ?? "--"}
						</span>
					</>
				)}
			</div>

			{/* Right side: timeline track */}
			<div className="relative flex-shrink-0" style={{ width: scale.totalPx, background: effectiveBg }}>
				<GanttTrackGrid scale={scale} dark={dark} />
				{equipment ? (
					<EquipmentDateTrack task={task} scale={scale} highlighted={isHighlighted} />
				) : (
					<>
						{/* Plan bar (gray backdrop, 计划开始→计划完成) */}
						{!isMilestone && planEnd >= planStart && (
							<div
								className="absolute rounded-full"
								style={{
									left: planLeftPx,
									width: Math.max(2, planWidthPx),
									top: FLAT_ROW_HEIGHT / 2 - 12,
									height: 24,
									background: dark ? "rgba(148,163,184,0.30)" : "#e5e7eb",
									border: dark ? "1px dashed rgba(148,163,184,0.6)" : "1px dashed #94a3b8",
									zIndex: 1,
								}}
								title={`计划: ${task.planStartDate ?? task.planDate ?? ""} → ${task.planEndDate ?? ""}`}
							/>
						)}
						{isMilestone ? (
							<div
								className="absolute z-[2]"
								style={{
									left: actLeftPx,
									top: "50%",
									width: 16,
									height: 16,
									transform: "translate(-50%, -50%) rotate(45deg)",
									background: TONE_BG[tone],
									boxShadow: isHighlighted
										? "0 0 0 3px rgba(239,68,68,0.5), 0 4px 8px rgba(15,23,42,0.18)"
										: "0 4px 8px rgba(15,23,42,0.18)",
									border: dark ? "1px solid rgba(255,255,255,0.6)" : "1px solid rgba(15,23,42,0.3)",
								}}
								title={`里程碑: ${task.name}`}
							/>
						) : (
							<>
								{/* Actual bar */}
								<div
									className="absolute inline-flex items-center justify-center px-2.5 rounded-full text-white text-xs whitespace-nowrap overflow-hidden shadow-[0_6px_14px_rgba(15,23,42,0.12)] z-[2]"
									style={{
										...barStyle,
										top: FLAT_ROW_HEIGHT / 2 - 12,
										height: 24,
									}}
									title={owner || undefined}
								>
									{owner && ownerPlacement === "inside" && actWidthPx > 40 ? (
										<span className="text-xs font-bold tracking-wide text-white/[0.98] [text-shadow:0_1px_2px_rgba(15,23,42,0.28)]">
											{owner}
										</span>
									) : null}
								</div>
								{/* Owner outside label */}
								{owner && ownerPlacement !== "inside" ? (
									<span
										className={`absolute z-[3] max-w-24 px-2 py-0.5 border rounded-full whitespace-nowrap overflow-hidden text-ellipsis text-xs font-bold tracking-wide pointer-events-none ${dark ? `shadow-[0_8px_18px_rgba(0,0,0,0.35)] ${OWNER_TONE_DARK[tone]}` : `shadow-[0_8px_18px_rgba(15,23,42,0.14)] bg-white/[0.98] ${OWNER_TONE_LIGHT[tone]}`}`}
										style={{
											top: FLAT_ROW_HEIGHT / 2,
											left: ownerPlacement === "outside-left" ? actLeftPx : actLeftPx + actWidthPx,
											transform:
												ownerPlacement === "outside-left"
													? "translate(calc(-100% - 6px), -50%)"
													: "translate(6px, -50%)",
										}}
										title={owner}
									>
										{owner}
									</span>
								) : null}
							</>
						)}
					</>
				)}
				{showToday ? (
					<div
						className="absolute top-0 bottom-0 w-0.5 bg-red-500/60 pointer-events-none z-[4]"
						data-equipment-date={equipment ? "today" : undefined}
						style={{ left: todayPx }}
					/>
				) : null}
			</div>
		</div>
	);
});

// ──────────────────────────────────────────────────────────────────────────
// HierarchicalGantt — same two-pane layout, project-level rows
// ──────────────────────────────────────────────────────────────────────────
