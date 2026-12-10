// @ts-nocheck — relies on @ts-nocheck'd ProjectGanttBoard, JSX-heavy modal
import { useScreenRuntime } from "../../screens/ScreenRuntimeContext";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import ReactDOM from "react-dom";
import type { CardData, MajorProject, MajorProjectRisk } from "../../screens/types";
import { EquipmentDateContext, useEquipmentDay } from "../utils/useEquipmentDay";
import { buildEquipmentGanttProjects } from "../utils/equipmentGanttAdapter";
import {
	formatDetailValue,
	formatGanttUnit,
	type GanttDetailField,
	type GanttFieldKey,
	type ResolvedDetailField,
	resolveDetailFields,
	resolveGanttColumns,
} from "../utils/ganttFields";
import { aggregateMajorProjects } from "../utils/majorProjectAggregator";
import { buildFlatRowsFromCardData } from "../utils/projectGanttRows";
import { EquipmentDateLegend } from "./EquipmentGanttDates";
import type { GanttZoom } from "./GanttTimeline";
import { ProjectGanttBoard, type ProjectGanttTask } from "./ProjectGanttBoard";
import {
	type GanttFlatColumnMode,
	type GanttLegendKey,
	type GanttStyleOptions,
	type GanttViewOptions,
	resolveGanttLegend,
} from "./projectGanttBoard.helpers";
import "./ProjectDetailGanttModal.css";

/**
 * Optional per-screen settings of the detail modal (gantt-chart config detailColumns / detailLegend /
 * detailHideEmptyInfo). Omitted values keep the PJM cockpit layout that existing screens rely on.
 */
export interface GanttDetailOptions {
	entity?: "equipment";
	columns?: GanttFlatColumnMode;
	legend?: GanttLegendKey[];
	hideEmptyInfo?: boolean;
	/** Sprint108 F3-T04: equipment node columns or project info rows, from ganttDetailFields. */
	fields?: ResolvedDetailField[];
}

interface Props {
	project: MajorProject | null;
	onClose: () => void;
	detail?: GanttDetailOptions;
}

/**
 * Wrapper that combines:
 *  - hierarchical ProjectGanttBoard rendering one row per major project
 *  - ProjectDetailGanttModal that opens on row click
 *
 * Used by EChartsRenderer when a gantt-chart's renderMode is 'board-hierarchical'.
 * Accepts CardData (SQL query result) and converts the flat rows into MajorProject[].
 */
export function BoardHierarchicalGanttWithModal({
	cardData,
	hierarchyMode,
	maxHeight,
	dark,
	sideTextColor,
	defaultZoom,
	detail,
	styleOptions,
	defaultCollapsed,
	viewOptions,
	fieldOverrides,
	detailFields,
}: {
	cardData: CardData | null | undefined;
	hierarchyMode?: "equipment";
	maxHeight?: number;
	dark?: boolean;
	sideTextColor?: string;
	defaultZoom?: GanttZoom;
	defaultCollapsed?: boolean;
	detail?: GanttDetailOptions;
	styleOptions?: GanttStyleOptions;
	viewOptions?: GanttViewOptions;
	/** Sprint108 F3-T01: config.ganttFields, logical field → column name. */
	fieldOverrides?: Partial<Record<GanttFieldKey, string>>;
	/** Sprint108 F3-T04: config.ganttDetailFields. */
	detailFields?: GanttDetailField[];
}) {
	const [activeProject, setActiveProject] = useState<MajorProject | null>(null);
	// Both modes use the database day (sprint108 D20); the project summary has none when its source is not a database.
	const equipmentClock = useEquipmentDay(hierarchyMode === "equipment" || !!cardData?.databaseId, cardData);

	// A fresh overrides object arrives on every render; compare it by content.
	const overridesKey = JSON.stringify(fieldOverrides ?? {});
	const detailKey = JSON.stringify(detailFields ?? []);
	const resolvedDetail = useMemo(() => {
		const fields = JSON.parse(detailKey) as GanttDetailField[];
		if (fields.length === 0) return undefined;
		const preset = hierarchyMode === "equipment" ? "equipment" : "project";
		const columns = resolveGanttColumns(
			(cardData?.cols ?? []).map((c) => c.name),
			preset,
			JSON.parse(overridesKey) as Partial<Record<GanttFieldKey, string>>,
		);
		return resolveDetailFields(fields, columns, preset);
	}, [cardData?.cols, detailKey, hierarchyMode, overridesKey]);
	const keepRaw = !!resolvedDetail;
	const majorProjects = useMemo(() => {
		if (!cardData?.rows?.length || !cardData.cols?.length) return [];
		const overrides = JSON.parse(overridesKey) as Partial<Record<GanttFieldKey, string>>;
		if (hierarchyMode === "equipment") return equipmentClock.now == null ? [] : buildEquipmentGanttProjects(cardData, equipmentClock.now, overrides, keepRaw);
		const flatRows = buildFlatRowsFromCardData(cardData, overrides, keepRaw);
		return aggregateMajorProjects(flatRows);
	}, [cardData, hierarchyMode, equipmentClock.now, overridesKey, keepRaw]);

	// Stable identity so child useEffect deps don't churn on each parent re-render
	const handleClose = useCallback(() => setActiveProject(null), []);

	const needsDay = hierarchyMode === "equipment" || !!cardData?.databaseId;
	if (needsDay && cardData?.rows?.length && equipmentClock.now == null) {
		return <div role={equipmentClock.error ? "alert" : "status"} style={{ padding: 16 }}>{equipmentClock.error ?? "正在读取数据源当前日期…"}</div>;
	}

	return (
		<EquipmentDateContext.Provider value={equipmentClock.now}>
			<ProjectGanttBoard
				renderMode="hierarchical"
				hierarchyMode={hierarchyMode}
				majorProjects={majorProjects}
				maxHeight={maxHeight}
				dark={dark}
				sideTextColor={sideTextColor}
				defaultZoom={defaultZoom}
				styleOptions={styleOptions}
				defaultCollapsed={defaultCollapsed}
				viewOptions={viewOptions}
				onProjectClick={setActiveProject}
			/>
			<ProjectDetailGanttModal
				project={hierarchyMode === "equipment" && activeProject ? majorProjects.find(project => project.equipmentId === activeProject.equipmentId) ?? null : activeProject}
				onClose={handleClose}
				detail={{ ...detail, entity: hierarchyMode, fields: resolvedDetail }}
			/>
		</EquipmentDateContext.Provider>
	);
}

export function ProjectDetailGanttModal({ project, onClose, detail }: Props) {
	const [highlightedTask, setHighlightedTask] = useState<string | undefined>(undefined);
	const [activeSub, setActiveSub] = useState<string>("全部");
	const highlightTimerRef = useRef<number | null>(null);

	// Reset chip + highlight whenever the project changes (depend on project only,
	// NOT onClose — otherwise an unstable parent callback would reset state on every
	// parent re-render mid-modal-open and lose the user's chip selection).
	useEffect(() => {
		if (!project) return;
		setActiveSub("全部");
		setHighlightedTask(undefined);
		if (highlightTimerRef.current != null) {
			window.clearTimeout(highlightTimerRef.current);
			highlightTimerRef.current = null;
		}
	}, [project]);

	// ESC handler — separate effect so onClose changes don't reset chip state.
	useEffect(() => {
		if (!project) return;
		const onKey = (e: KeyboardEvent) => {
			if (e.key === "Escape") onClose();
		};
		window.addEventListener("keydown", onKey);
		return () => window.removeEventListener("keydown", onKey);
	}, [project, onClose]);

	// Cleanup any pending highlight timer on unmount.
	useEffect(() => {
		return () => {
			if (highlightTimerRef.current != null) {
				window.clearTimeout(highlightTimerRef.current);
				highlightTimerRef.current = null;
			}
		};
	}, []);

	const allTasks: ProjectGanttTask[] = useMemo(() => {
		if (!project) return [];
		return project.subprojects.flatMap((sp) => sp.tasks.map((t) => ({ ...t, subprojectName: sp.name })));
	}, [project]);

	const visibleTasks: ProjectGanttTask[] = useMemo(() => {
		if (activeSub === "全部") return allTasks;
		return allTasks.filter((t) => t.subprojectName === activeSub);
	}, [allTasks, activeSub]);

	if (!project) return null;

	const handleRiskClick = (taskRef: string | undefined) => {
		if (!taskRef) return;
		// Clear any in-flight timer so a quick second click doesn't get prematurely
		// faded by the previous click's pending timer.
		if (highlightTimerRef.current != null) {
			window.clearTimeout(highlightTimerRef.current);
			highlightTimerRef.current = null;
		}
		setHighlightedTask(taskRef);
		highlightTimerRef.current = window.setTimeout(() => {
			setHighlightedTask(undefined);
			highlightTimerRef.current = null;
		}, 1200);
	};

	return ReactDOM.createPortal(
		<div className="pgm-modal-overlay" onClick={onClose}>
			<div
				className="pgm-modal-window"
				data-equipment={detail?.entity === "equipment" ? "true" : undefined}
				onClick={(e) => e.stopPropagation()}
			>
				<ModalHeader project={project} onClose={onClose} />
				<div className="pgm-modal-body">
					<ModalSidebar
						equipment={detail?.entity === "equipment"}
						project={project}
						onRiskClick={handleRiskClick}
						hideEmpty={detail?.hideEmptyInfo === true}
						fields={detail?.entity === "equipment" ? undefined : detail?.fields}
					/>
					<ModalGanttArea
						equipment={detail?.entity === "equipment"}
						project={project}
						visibleTasks={visibleTasks}
						activeSub={activeSub}
						onSubChange={setActiveSub}
						highlightedTaskName={highlightedTask}
						columns={detail?.columns}
						detailFields={detail?.entity === "equipment" ? detail?.fields : undefined}
					/>
				</div>
				{detail?.entity === "equipment" ? (
					<EquipmentDateLegend />
				) : (
					<ModalFooter legend={resolveGanttLegend(detail?.legend)} />
				)}
			</div>
		</div>,
		document.body,
	);
}

function ModalHeader({ project, onClose }: { project: MajorProject; onClose: () => void }) {
	const { orgShortNameMap } = useScreenRuntime();
	return (
		<div className="flex items-center justify-between px-6 h-14 border-b border-slate-200 flex-shrink-0">
			<div className="flex items-baseline gap-3">
				<h2 className="text-xl font-bold text-slate-900">{project.name}</h2>
				<span className="text-sm text-slate-500">
					{formatGanttUnit(project.responsibleDept, orgShortNameMap)}
					{project.manager ? ` · ${project.manager}` : ""}
				</span>
			</div>
			<button
				type="button"
				onClick={onClose}
				className="w-8 h-8 rounded-full flex items-center justify-center text-slate-500 hover:bg-slate-100"
				aria-label="关闭"
			>
				✕
			</button>
		</div>
	);
}

function ModalSidebar({
	equipment,
	project,
	onRiskClick,
	hideEmpty,
	fields,
}: {
	equipment?: boolean;
	project: MajorProject;
	onRiskClick: (taskRef: string | undefined) => void;
	hideEmpty?: boolean;
	fields?: ResolvedDetailField[];
}) {
	const { orgShortNameMap } = useScreenRuntime();
	const milestoneRatePct = project.kpi?.milestoneRate != null ? Math.round(project.kpi.milestoneRate * 100) : undefined;
	return (
		<aside className="w-80 flex-shrink-0 border-r border-slate-200 overflow-y-auto p-5 flex flex-col gap-5">
			{/* 项目元信息 */}
			<section>
				<h3 className="text-xs font-semibold text-slate-400 uppercase tracking-wide mb-2">
					{equipment ? "设备信息" : "项目信息"}
				</h3>
				<dl className="grid grid-cols-[80px_1fr] gap-y-1.5 text-xs">
					{(
						(fields
							? fields.map((field) => {
								const raw = formatDetailValue(project.raw?.[field.column]);
								if (field.kind === "unit") return [field.label, formatGanttUnit(raw, orgShortNameMap)];
								return [field.label, field.kind === "raw" ? raw : undefined];
							})
							: [
							[equipment ? "责任单位" : "责任部门", project.responsibleDept && formatGanttUnit(project.responsibleDept, orgShortNameMap)],
							[equipment ? "责任人" : "项目经理", project.manager],
							["所领导", project.instituteLeader],
							[equipment ? "计划开始" : "启动", project.startDate],
							[equipment ? "后墙时间" : "计划交付", project.plannedDeliveryDate],
							["阶段", project.stage],
						]) as Array<[string, string | undefined]>
					)
						.filter(([, value]) => !hideEmpty || (value != null && String(value).trim() !== ""))
						.map(([label, value]) => (
							<InfoRow key={label} label={label} value={value} />
						))}
				</dl>
			</section>

			{/* KPI */}
			<section>
				<h3 className="text-xs font-semibold text-slate-400 uppercase tracking-wide mb-2">关键指标</h3>
				<div className="grid grid-cols-2 gap-2">
					<KpiMini label="完成率" value={project.kpi?.completionRate ?? 0} suffix="%" />
					{!equipment && (!hideEmpty || milestoneRatePct != null) ? (
						<KpiMini label="里程碑" value={milestoneRatePct ?? "--"} suffix={milestoneRatePct != null ? "%" : ""} />
					) : null}
					{!hideEmpty || project.kpi?.highRiskCount != null ? (
						<KpiMini label="高风险" value={project.kpi?.highRiskCount ?? 0} suffix="项" />
					) : null}
					<KpiMini label={equipment ? "逾期时间" : "累计延期"} value={project.kpi?.delayDays ?? 0} suffix="天" />
				</div>
			</section>

			{/* 风险列表 */}
			<section>
				<h3 className="text-xs font-semibold text-slate-400 uppercase tracking-wide mb-2">{equipment ? "逾期与延期" : "风险与延期"}</h3>
				<ul className="flex flex-col gap-1.5">
					{(project.risks ?? []).length === 0 ? (
						<li className="text-xs text-slate-400">暂无风险项</li>
					) : (
						(project.risks ?? []).map((risk: MajorProjectRisk, i: number) => (
							<li
								key={`${risk.taskRef ?? "risk"}-${i}`}
								onClick={() => onRiskClick(risk.taskRef)}
								className="flex items-center gap-1.5 px-2 py-1.5 rounded text-xs cursor-pointer hover:bg-slate-100"
								role="button"
								tabIndex={0}
								onKeyDown={(e) => {
									if (e.key === "Enter" || e.key === " ") {
										e.preventDefault();
										onRiskClick(risk.taskRef);
									}
								}}
							>
								<span>{risk.level === "high" ? "🔴" : "🟡"}</span>
								<span className="flex-1 min-w-0 truncate text-slate-700">{risk.label.replace(/\((\d+)d\)$/, "($1天)")}</span>
							</li>
						))
					)}
				</ul>
			</section>
		</aside>
	);
}

function InfoRow({ label, value }: { label: string; value?: string }) {
	return (
		<>
			<dt className="text-slate-500">{label}</dt>
			<dd className="font-semibold text-slate-700">{value ?? "--"}</dd>
		</>
	);
}

function KpiMini({ label, value, suffix }: { label: string; value: number | string; suffix?: string }) {
	return (
		<div className="bg-slate-50 rounded-lg p-2.5">
			<div className="text-[11px] text-slate-500">{label}</div>
			<div className="text-xl font-bold text-slate-900 leading-tight">
				{value}
				{suffix ? <span className="text-xs font-normal text-slate-500 ml-0.5">{suffix}</span> : null}
			</div>
		</div>
	);
}

function ModalGanttArea({
	equipment,
	project,
	visibleTasks,
	activeSub,
	onSubChange,
	highlightedTaskName,
	columns,
	detailFields,
}: {
	equipment?: boolean;
	project: MajorProject;
	detailFields?: ResolvedDetailField[];
	visibleTasks: ProjectGanttTask[];
	activeSub: string;
	onSubChange: (sub: string) => void;
	highlightedTaskName?: string;
	columns?: GanttFlatColumnMode;
}) {
	const subNames = ["全部", ...project.subprojects.map((sp) => sp.name)];
	return (
		<div className="flex-1 flex flex-col min-w-0 overflow-hidden">
			{/* Sub chips */}
			<div className="flex items-center gap-1.5 px-5 py-2 border-b border-slate-100 flex-shrink-0 flex-wrap">
				{subNames.map((name) => (
					<button
						key={name}
						type="button"
						onClick={() => onSubChange(name)}
						className={`px-2.5 py-1 rounded-full text-xs ${
							activeSub === name ? "bg-blue-600 text-white" : "bg-slate-100 text-slate-600 hover:bg-slate-200"
						}`}
					>
						{name}
					</button>
				))}
			</div>
			{/* Gantt 主体 */}
			<div className="flex-1 overflow-y-auto px-5 py-3 min-h-0">
				<ProjectGanttBoard
					hierarchyMode={equipment ? "equipment" : undefined}
					tasks={visibleTasks}
					renderMode="flat"
					highlightedTaskName={highlightedTaskName}
					dark={false}
					flatColumns={columns}
					detailFields={detailFields}
				/>
			</div>
		</div>
	);
}

const LEGEND_ENTRIES: Record<GanttLegendKey, { color: string; label: string; shape?: "diamond" | "line" }> = {
	plan: { color: "#2563eb", label: "计划" },
	actual: { color: "#10b981", label: "实际" },
	baseline: { color: "#cbd5e1", label: "基线" },
	milestone: { color: "#f59e0b", label: "里程碑", shape: "diamond" },
	today: { color: "#ef4444", label: "今日", shape: "line" },
};

function ModalFooter({ legend }: { legend: GanttLegendKey[] }) {
	return (
		<div className="flex items-center justify-center gap-5 h-11 border-t border-slate-200 bg-slate-50 flex-shrink-0 text-xs text-slate-500">
			{legend.map((key) => (
				<Legend key={key} {...LEGEND_ENTRIES[key]} />
			))}
		</div>
	);
}

function Legend({ color, label, shape }: { color: string; label: string; shape?: "diamond" | "line" }) {
	return (
		<span className="flex items-center gap-1.5">
			{shape === "diamond" ? (
				<span className="w-2 h-2 rotate-45" style={{ background: color }} />
			) : shape === "line" ? (
				<span className="w-3 h-0.5" style={{ background: color }} />
			) : (
				<span className="w-3 h-2 rounded-sm" style={{ background: color }} />
			)}
			{label}
		</span>
	);
}
