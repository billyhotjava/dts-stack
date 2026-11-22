import type { PlanningProjectionRow } from "./services/planningProjectionService";

export function PlanningScopeNavigation({
	view,
	rows,
	value,
	onChange,
}: {
	view: string;
	rows: PlanningProjectionRow[];
	value: string;
	onChange: (id: string) => void;
	onEditCategory?: (row: PlanningProjectionRow) => void;
	canMaintain?: boolean;
}) {
	const key = view === "processes" ? "domainId" : view === "subjects" ? "martId" : null;
	if (!key) return null;
	const options = new Map<string, string>();
	rows.forEach((row) => {
		const id = (row.source as Record<string, unknown> | undefined)?.[key];
		if (typeof id === "string") options.set(id, row.cells[2] || id);
	});
	return (
		<label className="dmx-planning-scope-filter">
			{view === "processes" ? "数据域" : "所属数据集市"}
			<select
				aria-label={view === "processes" ? "按数据域筛选业务过程" : "按数据集市筛选分析主题"}
				value={value}
				onChange={(e) => onChange(e.target.value)}
			>
				<option value="">全部</option>
				{[...options].map(([id, label]) => (
					<option key={id} value={id}>
						{label}
					</option>
				))}
				{value && !options.has(value) ? <option value={value}>当前范围暂无记录</option> : null}
			</select>
		</label>
	);
}
