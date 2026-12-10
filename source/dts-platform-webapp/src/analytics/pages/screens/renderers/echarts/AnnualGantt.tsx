import { useId, useMemo, useState, type CSSProperties } from "react";
import type { ScreenThemeTokens } from "../../screenThemes";
import type { CardData } from "../../types";
import { buildAnnualGantt, resolveAnnualGanttAxis, type AnnualGanttTask } from "./annualGanttModel";
import { ANNUAL_GANTT_DEFAULT_FIELDS, ANNUAL_GANTT_LABELS, formatAnnualGanttYearMonth, resolveAnnualGanttFields, resolveAnnualGanttLabels, type AnnualGanttSettings } from "./annualGanttSettings";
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

const DEFAULT_GROUP_COLORS = ["#4169cb", "#217b71", "#7656bd"];
const LABEL_LINE_HEIGHT = 1.15;

interface AnnualGanttTimeline {
	startMonth: number;
	endMonth: number;
	reportMonth: number;
	labels: typeof ANNUAL_GANTT_LABELS;
	formatPeriod: (month: number) => string;
	showOngoingLabel: boolean;
}

function renderTimeline(task: AnnualGanttTask, timeline: AnnualGanttTimeline) {
	const { startMonth, endMonth, reportMonth, labels, formatPeriod, showOngoingLabel } = timeline;
	const acceptanceMonth = task.acceptanceMonth;
	const pending = acceptanceMonth === null;
	const implementationStart = Math.max(startMonth, task.startMonth);
	const implementationEnd = Math.min(endMonth, pending ? reportMonth : acceptanceMonth - 1);
	const showsAcceptance = acceptanceMonth !== null && acceptanceMonth >= startMonth && acceptanceMonth <= endMonth;
	const startLabel = labels.start === ANNUAL_GANTT_LABELS.start ? "开始" : labels.start;
	const statusLabel = pending
		? `${labels.missingAcceptance}，${labels.ongoing}`
		: `${formatPeriod(acceptanceMonth)}${labels.acceptance}`;
	return (
		<div
			className="annual-gantt__track"
			role="cell"
			aria-colspan={endMonth - startMonth + 1}
			aria-label={`${startLabel} ${formatPeriod(task.startMonth)}，${statusLabel}`}
		>
			{implementationEnd >= implementationStart && (
				<span
					className={pending ? "annual-gantt__pending" : "annual-gantt__implementation"}
					style={{ gridColumn: `${implementationStart - startMonth + 1} / ${implementationEnd - startMonth + 2}` }}
					aria-hidden="true"
				>
					{pending && showOngoingLabel && labels.ongoing}
				</span>
			)}
			{showsAcceptance && (
				<span
					className="annual-gantt__acceptance"
					style={{ gridColumn: acceptanceMonth - startMonth + 1 }}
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
	const fieldMapping = settings?.fields;
	const dataFields = resolveAnnualGanttFields(fieldMapping);
	const periodMode = settings?.periodMode;
	const yearMonthMode = periodMode === "year-month";
	const model = useMemo(() => buildAnnualGantt(cardData, fieldMapping, periodMode), [cardData, fieldMapping, periodMode]);
	const fields = useMemo(
		() => new Map(cardData?.cols.map(({ name }, index) => [name.trim(), index])),
		[cardData?.cols],
	);
	const labels = resolveAnnualGanttLabels(settings?.labels);
	const formatPeriod = yearMonthMode ? formatAnnualGanttYearMonth : (month: number) => `${month} ${labels.monthSuffix}`;
	const { startMonth, endMonth, reportMonth, error: axisError } = resolveAnnualGanttAxis(model.groups, settings);
	const monthCount = axisError ? 0 : endMonth - startMonth + 1;
	const months = Array.from({ length: monthCount }, (_, index) => startMonth + index);
	const showLegend = settings?.showLegend !== false;
	const reportCutoff = settings?.showReportCutoff === false ? "" : `（${labels.reportCutoff} ${formatPeriod(reportMonth)}）`;
	const showTooltip = settings?.showTooltip !== false;
	const showOngoingLabel = settings?.showOngoingLabel !== false;
	const timeline = { startMonth, endMonth, reportMonth, labels, formatPeriod, showOngoingLabel };
	const implementationLabel = labels.implementation === ANNUAL_GANTT_LABELS.implementation ? "建设" : labels.implementation;
	const defaultLabelWidth = width < 760 ? 172 : 230;
	const configuredColumns = settings?.columns ?? [];
	const legacyTaskField = ANNUAL_GANTT_DEFAULT_FIELDS.task;
	const remapLegacyTaskColumn = !fields.has(legacyTaskField) && !configuredColumns.some(({ field }) => field === dataFields.task);
	const visibleColumns: VisibleColumn[] = configuredColumns
		.map((column) => remapLegacyTaskColumn && column.field === legacyTaskField ? { ...column, field: dataFields.task } : column)
		.filter(({ field, hidden }) => !hidden && fields.has(field))
		.map(({ field, title, width }) => ({
			field,
			title: title || field,
			width: width ?? (field === dataFields.task ? defaultLabelWidth : 100),
		}));
	if (!visibleColumns.length) {
		visibleColumns.push({ field: dataFields.task, title: labels.leftHeader, width: defaultLabelWidth });
	}
	const standardTooltipFields = [...Object.values(dataFields), ANNUAL_GANTT_LABELS.status];
	const extraTooltipFields = settings?.tooltipFields?.filter(
		(field) => fields.has(field) && !standardTooltipFields.includes(field),
	) ?? [];

	const collapsible = settings?.collapsible === true;
	const showFoldControls = collapsible && settings?.showFoldControls !== false;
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
	const activeTask = !showTooltip || activeRow === null
		? undefined
		: model.groups.filter((group) => !isCollapsed(group.name)).flatMap((group) => group.tasks).find((task) => task.row === activeRow);
	const expandedCount = model.groups.filter((group) => !isCollapsed(group.name)).length;

	const palette = colors.length > 0 ? colors : DEFAULT_GROUP_COLORS;
	const requestedFrozenWidth = visibleColumns.reduce((total, column) => total + column.width, 0);
	const frozenWidth = Math.min(requestedFrozenWidth, Math.max(1, Math.floor(width * 0.75)));
	const columnScale = frozenWidth / requestedFrozenWidth;
	const taskFontSize = settings?.taskFontSize;
	const monthFontSize = settings?.monthFontSize;
	const ongoingFontSize = settings?.ongoingFontSize;
	const minimumPendingHeight = ongoingFontSize !== undefined && showOngoingLabel
		? Math.ceil(ongoingFontSize * LABEL_LINE_HEIGHT) + 2
		: 0;
	const requestedRowHeight = settings?.rowHeight ?? (height < 390 ? 20 : 23);
	const rowHeight = Math.max(requestedRowHeight, Math.ceil((taskFontSize ?? 0) * LABEL_LINE_HEIGHT + 2), minimumPendingHeight + 3);
	const barHeight = Math.min(settings?.barHeight ?? 12, requestedRowHeight - 4);
	const pendingHeight = Math.max(Math.min(barHeight + 3, requestedRowHeight - 3), minimumPendingHeight);
	const headerHeight = Math.max(26, Math.ceil(Math.max(taskFontSize ?? 0, monthFontSize ?? 0) * LABEL_LINE_HEIGHT + 4));
	const baseFontSize = width < 760 ? 12 : 13;
	const minimumMonthWidth = yearMonthMode
		? Math.ceil((monthFontSize ?? baseFontSize) * 4.5 + 12)
		: Math.max(24, Math.ceil((monthFontSize ?? 0) * (1.5 + labels.monthSuffix.length) + 6));
	const fixedMonthWidth = settings?.viewMode === "scroll" ? Math.max(settings.monthWidth ?? 86, minimumMonthWidth) : null;
	const chartColors = settings?.colors;
	const themeSurface = /^#(?:[\da-f]{3}|[\da-f]{6})$/i.test(theme.cardBackground) ? theme.cardBackground : theme.canvasBackground;
	const implementationOpacity = settings?.implementationOpacity;
	const themeStyle = {
		"--annual-gantt-line": chartColors?.grid ?? theme.echarts.splitLineColor,
		"--annual-gantt-grid-line": settings?.showGridLines === false ? "transparent" : undefined,
		"--annual-gantt-header": chartColors?.header ?? theme.canvasBackground,
		"--annual-gantt-surface": chartColors?.surface ?? themeSurface,
		"--annual-gantt-text": chartColors?.text ?? theme.textPrimary,
		"--annual-gantt-secondary": chartColors?.secondary ?? theme.textSecondary,
		"--annual-gantt-tooltip": chartColors?.tooltip ?? theme.echarts.tooltipBg,
		"--annual-gantt-tooltip-border": chartColors?.tooltipBorder ?? theme.echarts.tooltipBorder,
		"--annual-gantt-header-position": settings?.freezeHeader === false ? "relative" : undefined,
		"--annual-gantt-frozen-position": settings?.freezeColumns === false ? "relative" : undefined,
		"--annual-gantt-frozen-width": `${frozenWidth}px`,
		"--annual-gantt-frozen-columns": visibleColumns.map(({ width }) => `${width * columnScale}px`).join(" "),
		"--annual-gantt-month-count": monthCount,
		"--annual-gantt-grid-width": fixedMonthWidth === null ? "100%" : `${frozenWidth + monthCount * fixedMonthWidth}px`,
		"--annual-gantt-min-width": `${frozenWidth + monthCount * minimumMonthWidth}px`,
		"--annual-gantt-header-height": `${headerHeight}px`,
		"--annual-gantt-row-height": `${rowHeight}px`,
		"--annual-gantt-task-font-size": taskFontSize === undefined ? undefined : `${taskFontSize}px`,
		"--annual-gantt-task-line-height": taskFontSize === undefined ? undefined : LABEL_LINE_HEIGHT,
		"--annual-gantt-month-font-size": monthFontSize === undefined ? undefined : `${monthFontSize}px`,
		"--annual-gantt-month-line-height": monthFontSize === undefined ? undefined : LABEL_LINE_HEIGHT,
		"--annual-gantt-legend-font-size": settings?.legendFontSize === undefined ? undefined : `${settings.legendFontSize}px`,
		"--annual-gantt-tooltip-font-size": settings?.tooltipFontSize === undefined ? undefined : `${settings.tooltipFontSize}px`,
		"--annual-gantt-ongoing-font-size": ongoingFontSize === undefined ? undefined : `${ongoingFontSize}px`,
		"--annual-gantt-bar-height": `${barHeight}px`,
		"--annual-gantt-bar-radius": settings?.barRadius === undefined ? undefined : `${settings.barRadius}px`,
		"--annual-gantt-pending-height": `${pendingHeight}px`,
		"--annual-gantt-implementation-color": chartColors?.implementation,
		"--annual-gantt-implementation-opacity": implementationOpacity === undefined ? (chartColors?.implementation ? 1 : 0.32) : implementationOpacity / 100,
		"--annual-gantt-acceptance-color": chartColors?.acceptance,
		"--annual-gantt-ongoing-color": chartColors?.ongoing,
		fontSize: baseFontSize,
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
			case dataFields.project: return task.project;
			case dataFields.task: return task.name;
			case dataFields.start: return formatPeriod(task.startMonth);
			case dataFields.acceptance: return task.acceptanceMonth === null ? labels.missingAcceptance : formatPeriod(task.acceptanceMonth);
			default: {
				const index = fields.get(field);
				return index === undefined ? "—" : String(cardData?.rows[task.row][index] ?? "").trim() || "—";
			}
		}
	}

	if (!cardData) return <div className="annual-gantt__empty" role="status">{labels.empty}</div>;
	if (model.invalidFields.length > 0) {
		return <div className="annual-gantt__empty" role="alert">请保留且仅填写一次这些列：{model.invalidFields.join("、")}</div>;
	}
	if (axisError) return <div className="annual-gantt__empty" role="alert">{axisError}</div>;

	return (
		<div className="annual-gantt" style={themeStyle}>
			{model.rowErrors.length > 0 && (
				<div className="annual-gantt__errors" role="alert" title={model.rowErrors.join("；")}>
					{model.rowErrors[0]}{model.rowErrors.length > 1 ? `，共 ${model.rowErrors.length} 条需修正` : ""}
				</div>
			)}
			{model.groups.length === 0 && model.rowErrors.length === 0 && (
				<div className="annual-gantt__empty" role="status">{labels.empty}</div>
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
						<div className="annual-gantt__grid" role="table" aria-label={`${yearMonthMode ? "跨年" : "年度"}${implementationLabel}与${labels.acceptance}甘特图`}>
							<div className="annual-gantt__row annual-gantt__header" role="row">
								<div className="annual-gantt__frozen annual-gantt__columns" role="presentation">
									{visibleColumns.map(({ field, title }) => <span className="annual-gantt__label" role="columnheader" key={field}>{title}</span>)}
								</div>
								<div className="annual-gantt__months" role="presentation">
									{months.map((month) => <span role="columnheader" key={month}>{formatPeriod(month)}</span>)}
								</div>
							</div>
							{model.groups.map((group, index) => {
								const collapsed = isCollapsed(group.name);
								const accepted = group.tasks.filter((task) => task.acceptanceMonth !== null).length;
								const groupColor = getProjectColor(settings?.projectColors, group.name, palette[index % palette.length]);
								const groupLabel = (
									<>
										<span className="annual-gantt__group-name">{group.name}</span>
										{settings?.showGroupCounts !== false && <span className="annual-gantt__group-count">{group.tasks.length} {labels.countUnit}</span>}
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
											<div className="annual-gantt__group-count annual-gantt__group-status" role="cell" aria-colspan={monthCount}>
												{settings?.showGroupStatus !== false && `${labels.completed} ${accepted} · ${labels.ongoing} ${group.tasks.length - accepted}`}
											</div>
										</div>
										{!collapsed && group.tasks.map((task) => (
											<div
												className="annual-gantt__row annual-gantt__task"
												data-annual-gantt-task={task.name}
												role="row"
												key={task.row}
												tabIndex={showTooltip ? 0 : undefined}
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
															role={field === dataFields.task ? "rowheader" : "cell"}
															key={field}
														>
															{displayValue(task, field)}
														</span>
													))}
												</div>
												{renderTimeline(task, timeline)}
											</div>
										))}
									</div>
								);
							})}
						</div>
					</div>
					{(showLegend || showFoldControls) && (
						<div className="annual-gantt__legend">
							{showLegend && (
								<div className="annual-gantt__legend-labels">
									<span><i className="annual-gantt__implementation" aria-hidden="true" />{labels.implementation}</span>
									<span><i className="annual-gantt__acceptance" aria-hidden="true" />{labels.acceptance}</span>
									<span><i className="annual-gantt__pending" aria-hidden="true" />{labels.ongoing}{reportCutoff}</span>
								</div>
							)}
							{showFoldControls && (
								<div className="annual-gantt__controls">
									<button type="button" disabled={expandedCount === model.groups.length} onClick={() => toggleAll(false)}>{labels.expandAll}</button>
									<button type="button" disabled={expandedCount === 0} onClick={() => toggleAll(true)}>{labels.collapseAll}</button>
								</div>
							)}
						</div>
					)}
				</>
			)}
			{activeTask && (
				<div className="annual-gantt__tooltip" role="tooltip" id={tooltipId}>
					<strong>{activeTask.name}</strong>
					<span>{labels.project}：{activeTask.project}</span>
					<span>{labels.start}：{displayValue(activeTask, dataFields.start)}</span>
					<span>{labels.acceptanceMonth}：{displayValue(activeTask, dataFields.acceptance)}</span>
					<span>{labels.status}：{activeTask.acceptanceMonth === null ? labels.ongoing : labels.completed}</span>
					{extraTooltipFields.map((field) => <span key={field}>{field}：{displayValue(activeTask, field)}</span>)}
				</div>
			)}
		</div>
	);
}
