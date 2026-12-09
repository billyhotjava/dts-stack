import { useId, useMemo, useState, type CSSProperties } from "react";
import type { ScreenThemeTokens } from "../../screenThemes";
import type { CardData } from "../../types";
import { ANNUAL_GANTT_END_MONTH, ANNUAL_GANTT_HEADERS, buildAnnualGantt, type AnnualGanttTask } from "./annualGanttModel";
import type { AnnualGanttSettings } from "./annualGanttSettings";
import "./AnnualGantt.css";

interface Props {
	cardData: CardData | null | undefined;
	theme: ScreenThemeTokens;
	colors: string[];
	width: number;
	height: number;
	settings?: AnnualGanttSettings;
}

interface VisibleColumn {
	field: string;
	title: string;
	width: number;
}

const [PROJECT_FIELD, TASK_FIELD, START_FIELD, ACCEPTANCE_FIELD] = ANNUAL_GANTT_HEADERS;
const DEFAULT_GROUP_COLORS = ["#4169cb", "#217b71", "#7656bd"];
const MONTHS = Array.from({ length: ANNUAL_GANTT_END_MONTH }, (_, index) => index + 1);
const STANDARD_TOOLTIP_FIELDS = new Set<string>([...ANNUAL_GANTT_HEADERS, "状态"]);
const LABEL_LINE_HEIGHT = 1.15;

function renderTimeline(task: AnnualGanttTask) {
	const acceptanceMonth = task.acceptanceMonth;
	const pending = acceptanceMonth === null;
	const implementationEnd = pending ? ANNUAL_GANTT_END_MONTH : acceptanceMonth - 1;
	return (
		<div
			className="annual-gantt__track"
			role="cell"
			aria-colspan={ANNUAL_GANTT_END_MONTH}
			aria-label={`开始 ${task.startMonth} 月，${pending ? "未验收，进行中" : `${acceptanceMonth} 月验收`}`}
		>
			{implementationEnd >= task.startMonth && (
				<span
					className={pending ? "annual-gantt__pending" : "annual-gantt__implementation"}
					style={{ gridColumn: `${task.startMonth} / ${implementationEnd + 1}` }}
					aria-hidden="true"
				>
					{pending ? "进行中" : ""}
				</span>
			)}
			{acceptanceMonth !== null && (
				<span
					className="annual-gantt__acceptance"
					style={{ gridColumn: acceptanceMonth }}
					aria-hidden="true"
				/>
			)}
		</div>
	);
}

function getProjectColor(configured: AnnualGanttSettings["projectColors"], name: string, fallback: string) {
	if (!configured || !Object.prototype.hasOwnProperty.call(configured, name)) return fallback;
	const color = configured[name];
	return typeof color === "string" && color.trim() ? color : fallback;
}

export function AnnualGantt({ cardData, theme, colors, width, height, settings }: Props) {
	const model = useMemo(() => buildAnnualGantt(cardData), [cardData]);
	const fields = useMemo(
		() => new Map(cardData?.cols.map(({ name }, index) => [name.trim(), index])),
		[cardData?.cols],
	);
	const defaultLabelWidth = width < 760 ? 172 : 230;
	const visibleColumns: VisibleColumn[] = (settings?.columns ?? [])
		.filter(({ field, hidden }) => !hidden && fields.has(field))
		.map(({ field, title, width }) => ({
			field,
			title: title || field,
			width: width ?? (field === TASK_FIELD ? defaultLabelWidth : 100),
		}));
	if (!visibleColumns.length) {
		visibleColumns.push({ field: TASK_FIELD, title: "项目 / 阶段事项", width: defaultLabelWidth });
	}
	const extraTooltipFields = settings?.tooltipFields?.filter(
		(field) => fields.has(field) && !STANDARD_TOOLTIP_FIELDS.has(field),
	) ?? [];

	const collapsible = settings?.collapsible === true;
	const defaultCollapsed = collapsible && settings?.defaultCollapsed === true;
	const [folding, setFolding] = useState(() => ({
		collapsible,
		defaultCollapsed,
		allCollapsed: defaultCollapsed,
		toggled: new Set<string>(),
	}));
	const [hoveredRow, setHoveredRow] = useState<number | null>(null);
	const [focusedRow, setFocusedRow] = useState<number | null>(null);
	if (folding.collapsible !== collapsible || folding.defaultCollapsed !== defaultCollapsed) {
		setFolding({ collapsible, defaultCollapsed, allCollapsed: defaultCollapsed, toggled: new Set() });
		setHoveredRow(null);
		setFocusedRow(null);
	}
	const tooltipId = useId();
	const activeRow = hoveredRow ?? focusedRow;
	const isCollapsed = (name: string) => collapsible && folding.allCollapsed !== folding.toggled.has(name);
	const activeTask = activeRow === null
		? undefined
		: model.groups.filter((group) => !isCollapsed(group.name)).flatMap((group) => group.tasks).find((task) => task.row === activeRow);
	const expandedCount = model.groups.filter((group) => !isCollapsed(group.name)).length;

	const palette = colors.length > 0 ? colors : DEFAULT_GROUP_COLORS;
	const requestedFrozenWidth = visibleColumns.reduce((total, column) => total + column.width, 0);
	const frozenWidth = Math.min(requestedFrozenWidth, Math.max(1, Math.floor(width * 0.75)));
	const columnScale = frozenWidth / requestedFrozenWidth;
	const taskFontSize = settings?.taskFontSize;
	const monthFontSize = settings?.monthFontSize;
	const requestedRowHeight = settings?.rowHeight ?? (height < 390 ? 20 : 23);
	const rowHeight = Math.max(requestedRowHeight, Math.ceil((taskFontSize ?? 0) * LABEL_LINE_HEIGHT + 2));
	const barHeight = Math.min(settings?.barHeight ?? 12, requestedRowHeight - 4);
	const headerHeight = Math.max(26, Math.ceil(Math.max(taskFontSize ?? 0, monthFontSize ?? 0) * LABEL_LINE_HEIGHT + 4));
	// Reserve room for two digits, a space, and the 月 suffix when widening the month labels.
	const minimumMonthWidth = Math.max(24, Math.ceil((monthFontSize ?? 0) * 2.5 + 6));
	const fixedMonthWidth = settings?.viewMode === "scroll" ? Math.max(settings.monthWidth ?? 86, minimumMonthWidth) : null;
	const themeStyle = {
		"--annual-gantt-line": theme.echarts.splitLineColor,
		"--annual-gantt-header": theme.canvasBackground,
		"--annual-gantt-surface": /^#(?:[\da-f]{3}|[\da-f]{6})$/i.test(theme.cardBackground) ? theme.cardBackground : theme.canvasBackground,
		"--annual-gantt-text": theme.textPrimary,
		"--annual-gantt-secondary": theme.textSecondary,
		"--annual-gantt-tooltip": theme.echarts.tooltipBg,
		"--annual-gantt-tooltip-border": theme.echarts.tooltipBorder,
		"--annual-gantt-frozen-width": `${frozenWidth}px`,
		"--annual-gantt-frozen-columns": visibleColumns.map(({ width }) => `${width * columnScale}px`).join(" "),
		"--annual-gantt-grid-width": fixedMonthWidth === null ? "100%" : `${frozenWidth + MONTHS.length * fixedMonthWidth}px`,
		"--annual-gantt-min-width": `${frozenWidth + MONTHS.length * minimumMonthWidth}px`,
		"--annual-gantt-header-height": `${headerHeight}px`,
		"--annual-gantt-row-height": `${rowHeight}px`,
		"--annual-gantt-task-font-size": taskFontSize === undefined ? undefined : `${taskFontSize}px`,
		"--annual-gantt-task-line-height": taskFontSize === undefined ? undefined : LABEL_LINE_HEIGHT,
		"--annual-gantt-month-font-size": monthFontSize === undefined ? undefined : `${monthFontSize}px`,
		"--annual-gantt-month-line-height": monthFontSize === undefined ? undefined : LABEL_LINE_HEIGHT,
		"--annual-gantt-bar-height": `${barHeight}px`,
		"--annual-gantt-pending-height": `${Math.min(barHeight + 3, requestedRowHeight - 3)}px`,
		"--annual-gantt-implementation-color": settings?.colors?.implementation,
		"--annual-gantt-implementation-opacity": settings?.colors?.implementation ? 1 : 0.32,
		"--annual-gantt-acceptance-color": settings?.colors?.acceptance,
		"--annual-gantt-ongoing-color": settings?.colors?.ongoing,
		fontSize: width < 760 ? 12 : 13,
	} as CSSProperties;

	function clearTooltip() {
		setHoveredRow(null);
		setFocusedRow(null);
	}

	function toggleGroup(name: string) {
		clearTooltip();
		setFolding((previous) => {
			const toggled = new Set(previous.toggled);
			if (toggled.has(name)) toggled.delete(name);
			else toggled.add(name);
			return { ...previous, toggled };
		});
	}

	function toggleAll(allCollapsed: boolean) {
		clearTooltip();
		setFolding({ collapsible, defaultCollapsed, allCollapsed, toggled: new Set() });
	}

	function displayValue(task: AnnualGanttTask, field: string) {
		switch (field) {
			case PROJECT_FIELD: return task.project;
			case TASK_FIELD: return task.name;
			case START_FIELD: return `${task.startMonth} 月`;
			case ACCEPTANCE_FIELD: return task.acceptanceMonth === null ? "未验收" : `${task.acceptanceMonth} 月`;
			default: {
				const index = fields.get(field);
				return index === undefined ? "—" : String(cardData?.rows[task.row][index] ?? "").trim() || "—";
			}
		}
	}

	if (!cardData) return <div className="annual-gantt__empty" role="status">暂无阶段事项</div>;
	if (model.invalidFields.length > 0) {
		return <div className="annual-gantt__empty" role="alert">请保留且仅填写一次这些列：{model.invalidFields.join("、")}</div>;
	}

	return (
		<div className="annual-gantt" style={themeStyle}>
			{model.rowErrors.length > 0 && (
				<div className="annual-gantt__errors" role="alert" title={model.rowErrors.join("；")}>
					{model.rowErrors[0]}{model.rowErrors.length > 1 ? `，共 ${model.rowErrors.length} 条需修正` : ""}
				</div>
			)}
			{model.groups.length === 0 && model.rowErrors.length === 0 && (
				<div className="annual-gantt__empty" role="status">暂无阶段事项</div>
			)}
			{model.groups.length > 0 && (
				<>
					<div
						className="annual-gantt__scroll"
						role="region"
						aria-label="甘特图滚动区域"
						tabIndex={0}
						onScroll={() => setHoveredRow(null)}
					>
						<div className="annual-gantt__grid" role="table" aria-label="年度建设与验收甘特图">
							<div className="annual-gantt__row annual-gantt__header" role="row">
								<div className="annual-gantt__frozen annual-gantt__columns" role="presentation">
									{visibleColumns.map(({ field, title }) => <span className="annual-gantt__label" role="columnheader" key={field}>{title}</span>)}
								</div>
								<div className="annual-gantt__months" role="presentation">
									{MONTHS.map((month) => <span role="columnheader" key={month}>{month} 月</span>)}
								</div>
							</div>
							{model.groups.map((group, index) => {
								const collapsed = isCollapsed(group.name);
								const accepted = group.tasks.filter((task) => task.acceptanceMonth !== null).length;
								const groupColor = getProjectColor(settings?.projectColors, group.name, palette[index % palette.length]);
								const groupLabel = (
									<>
										<span className="annual-gantt__group-name">{group.name}</span>
										<span className="annual-gantt__group-count">{group.tasks.length} 项</span>
									</>
								);
								return (
									<div role="rowgroup" style={{ "--annual-gantt-group": groupColor } as CSSProperties} key={group.name}>
										<div className="annual-gantt__row annual-gantt__group" role="row">
											<div className="annual-gantt__frozen" role="cell" aria-colspan={visibleColumns.length}>
											{collapsible ? (
												<button className="annual-gantt__group-label" type="button" aria-expanded={!collapsed} onClick={() => toggleGroup(group.name)}>
													<span className="annual-gantt__group-caret" aria-hidden="true">{collapsed ? "▸" : "▾"}</span>
													{groupLabel}
												</button>
											) : (
												<div className="annual-gantt__group-label">{groupLabel}</div>
											)}
											</div>
											<div className="annual-gantt__group-count annual-gantt__group-status" role="cell" aria-colspan={ANNUAL_GANTT_END_MONTH}>
												已验收 {accepted} · 进行中 {group.tasks.length - accepted}
											</div>
										</div>
										{!collapsed && group.tasks.map((task) => (
											<div
												className="annual-gantt__row annual-gantt__task"
												data-annual-gantt-task={task.name}
												role="row"
												key={task.row}
												tabIndex={0}
												aria-describedby={activeTask?.row === task.row ? tooltipId : undefined}
												onMouseEnter={() => setHoveredRow(task.row)}
												onMouseLeave={() => setHoveredRow(null)}
												onFocus={() => {
													setHoveredRow(null);
													setFocusedRow(task.row);
												}}
												onBlur={() => setFocusedRow(null)}
											>
												<div className="annual-gantt__frozen annual-gantt__columns" role="presentation">
													{visibleColumns.map(({ field }) => (
														<span
															className="annual-gantt__label"
															role={field === TASK_FIELD ? "rowheader" : "cell"}
															key={field}
														>
															{displayValue(task, field)}
														</span>
													))}
												</div>
												{renderTimeline(task)}
											</div>
										))}
									</div>
								);
							})}
						</div>
					</div>
					<div className="annual-gantt__legend">
						<div className="annual-gantt__legend-labels">
							<span><i className="annual-gantt__implementation" aria-hidden="true" />实施</span>
							<span><i className="annual-gantt__acceptance" aria-hidden="true" />验收</span>
							<span><i className="annual-gantt__pending" aria-hidden="true" />进行中（统计截至 12 月）</span>
						</div>
						{collapsible && (
							<div className="annual-gantt__controls">
								<button type="button" disabled={expandedCount === model.groups.length} onClick={() => toggleAll(false)}>展开全部</button>
								<button type="button" disabled={expandedCount === 0} onClick={() => toggleAll(true)}>收起全部</button>
							</div>
						)}
					</div>
				</>
			)}
			{activeTask && (
				<div className="annual-gantt__tooltip" role="tooltip" id={tooltipId}>
					<strong>{activeTask.name}</strong>
					<span>项目：{activeTask.project}</span>
					<span>开始月份：{displayValue(activeTask, START_FIELD)}</span>
					<span>验收月份：{displayValue(activeTask, ACCEPTANCE_FIELD)}</span>
					<span>状态：{activeTask.acceptanceMonth === null ? "进行中" : "已验收"}</span>
					{extraTooltipFields.map((field) => <span key={field}>{field}：{displayValue(activeTask, field)}</span>)}
				</div>
			)}
		</div>
	);
}
