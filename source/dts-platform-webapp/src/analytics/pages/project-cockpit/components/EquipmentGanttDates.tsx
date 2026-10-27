import { type CSSProperties, useContext } from "react";
import { EquipmentDateContext } from "../utils/equipmentDateContext";
import { type EquipmentTaskDates, resolveEquipmentTaskDates } from "./equipmentGanttDates.helpers";
import type { TimeScale } from "./GanttTimeline";

/**
 * Left grid of the equipment detail board. "full" lists every column; "compact" drops the owner and the
 * derived plan start (both still shown in the row) so the timeline gets most of the width.
 */
export const EQUIPMENT_DETAIL_GRID = {
	full: { width: 660, template: "minmax(0, 1fr) 64px 96px 96px 96px 80px" },
	compact: { width: 480, template: "minmax(0, 1fr) 96px 96px 80px" },
};

/** The full grid is the default only while the timeline keeps at least half of the board width. */
export function defaultEquipmentFullGrid(boardWidth: number): boolean {
	return boardWidth >= EQUIPMENT_DETAIL_GRID.full.width * 2;
}

export function EquipmentDateHeaders({ compact }: { compact?: boolean }) {
	return (
		<>
			{compact ? null : <span>计划开始</span>}
			<span>计划完成</span>
			<span>实际完成</span>
			<span className="text-right">完成偏差</span>
		</>
	);
}

export function EquipmentDateCells({ task, compact }: { task: EquipmentTaskDates; compact?: boolean }) {
	const dates = resolveEquipmentTaskDates(task, useContext(EquipmentDateContext));
	const cell: CSSProperties = { fontSize: 14, whiteSpace: "nowrap", color: "#334155" };
	return (
		<>
			{compact ? null : (
				<span style={cell} title="计划开始（推算）" data-equipment-date-cell="plan-start">
					{dates.start != null ? (task.planStartDate ?? task.planDate) : "—"}
				</span>
			)}
			<span style={cell} title="计划完成时间" data-equipment-date-cell="plan-finish">
				{dates.finish != null ? task.planEndDate : "—"}
			</span>
			<span
				style={{ ...cell, color: dates.overdue ? dates.color : cell.color }}
				data-equipment-date-cell="actual-finish"
			>
				{dates.actualLabel}
			</span>
			<span
				style={{
					...cell,
					color: dates.deviation == null ? "#64748b" : dates.color,
					fontWeight: 600,
					textAlign: "right",
				}}
				title={dates.overdue ? "截至今日的逾期天数" : "实际完成与计划完成的日期差"}
				data-equipment-date-cell="deviation"
			>
				{dates.deviationLabel}
			</span>
		</>
	);
}

export function EquipmentDateTrack({
	task,
	scale,
	highlighted,
}: {
	task: EquipmentTaskDates;
	scale: TimeScale;
	highlighted?: boolean;
}) {
	const dates = resolveEquipmentTaskDates(task, useContext(EquipmentDateContext));
	const startPx = dates.start == null ? null : scale.toPx(dates.start);
	const finishPx = dates.finish == null ? null : scale.toPx(dates.finish);
	const actualPx = dates.actual == null ? null : scale.toPx(dates.actual);
	const marker: CSSProperties = { position: "absolute", zIndex: 2, transform: "translate(-50%, -50%)" };
	return (
		<>
			{startPx != null && finishPx != null && !dates.invalidPlan ? (
				<div
					data-equipment-date="plan-range"
					style={{
						position: "absolute",
						left: startPx,
						width: Math.max(2, finishPx - startPx),
						top: 14,
						height: 8,
						background: "#bfdbfe",
						borderRadius: 4,
					}}
					title={`计划区间：${task.planStartDate ?? task.planDate}（推算） → ${task.planEndDate}`}
				/>
			) : null}
			{startPx != null ? (
				<span
					data-equipment-date="plan-start"
					data-date={task.planStartDate ?? task.planDate}
					style={{ ...marker, left: startPx, top: 18, width: 6, height: 14, background: "#2563eb", borderRadius: 2 }}
					title={`计划开始（推算）：${task.planStartDate ?? task.planDate}`}
				/>
			) : null}
			{finishPx != null ? (
				<span
					data-equipment-date="plan-finish"
					data-date={task.planEndDate}
					style={{
						...marker,
						left: finishPx,
						top: 18,
						width: 11,
						height: 11,
						background: "#fff",
						border: "2px solid #2563eb",
						boxShadow: highlighted && dates.actual == null ? "0 0 0 3px rgba(239,68,68,0.45)" : undefined,
						transform: "translate(-50%, -50%) rotate(45deg)",
					}}
					title={`计划完成：${task.planEndDate}${dates.invalidPlan ? "（计划日期顺序异常）" : ""}`}
				/>
			) : null}
			{finishPx != null && actualPx != null && finishPx !== actualPx ? (
				<span
					data-equipment-date="completion-deviation"
					style={{
						position: "absolute",
						left: Math.min(finishPx, actualPx),
						width: Math.abs(actualPx - finishPx),
						top: 37,
						borderTop: `1px dashed ${dates.color}`,
					}}
					title={dates.deviationLabel}
				/>
			) : null}
			{actualPx != null ? (
				<span
					data-equipment-date="actual-finish"
					data-date={task.actualDate}
					style={{
						...marker,
						left: actualPx,
						top: 37,
						width: 13,
						height: 13,
						borderRadius: "50%",
						background: dates.color,
						border: "2px solid #fff",
						boxShadow: highlighted ? "0 0 0 3px rgba(239,68,68,0.45)" : "0 0 0 1px rgba(15,23,42,0.15)",
					}}
					title={`实际完成：${task.actualDate} · ${dates.deviationLabel}`}
				/>
			) : null}
		</>
	);
}

export function EquipmentDateNote() {
	return (
		<p style={{ fontSize: 13, color: "#64748b", margin: "8px 0", lineHeight: 1.6 }}>
			计划开始（推算）：首节点按计划完成前30天，其余取上一需要节点的计划完成时间。实际完成以客户填报日期为准。
		</p>
	);
}

export function EquipmentDateLegend() {
	const item: CSSProperties = { display: "inline-flex", alignItems: "center", gap: 8, whiteSpace: "nowrap" };
	return (
		<div
			aria-label="设备节点时间说明"
			style={{
				display: "flex",
				flexWrap: "wrap",
				alignItems: "center",
				justifyContent: "center",
				gap: "10px 20px",
				padding: "12px 16px",
				fontSize: 14,
				color: "#475569",
				borderTop: "1px solid #e2e8f0",
				background: "#f8fafc",
				flexShrink: 0,
			}}
		>
			<span style={item}>
				<i style={{ width: 6, height: 14, background: "#2563eb", borderRadius: 2 }} />
				计划开始（推算）
			</span>
			<span style={item}>
				<i
					style={{ width: 10, height: 10, background: "#fff", border: "2px solid #2563eb", transform: "rotate(45deg)" }}
				/>
				计划完成
			</span>
			<span style={item}>
				<i style={{ width: 12, height: 12, background: "#059669", borderRadius: "50%" }} />
				<i style={{ width: 12, height: 12, background: "#d97706", borderRadius: "50%" }} />
				实际完成（绿：按期，橙：延期）
			</span>
			<span style={item}>
				<i style={{ width: 2, height: 16, background: "#ef4444" }} />
				今日
			</span>
		</div>
	);
}
