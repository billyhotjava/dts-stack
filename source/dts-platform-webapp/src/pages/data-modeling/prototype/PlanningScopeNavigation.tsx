import { Eye, Pencil } from "lucide-react";
import { type CompactColumns, CompactTable, RowActions } from "@/components/table";
import { Button } from "./PrototypePrimitives";
import type { PlanningProjectionRow } from "./services/planningProjectionService";

type CategoryRow = { key: string; code: string; name: string; domains: number; row: PlanningProjectionRow };

const parentOf = (row: PlanningProjectionRow) => (row.source as { parentId?: string | null } | undefined)?.parentId;

export function PlanningScopeNavigation({
	view,
	rows,
	value,
	onChange,
	onEditCategory,
	canMaintain = true,
}: {
	view: string;
	rows: PlanningProjectionRow[];
	value: string;
	onChange: (id: string) => void;
	onEditCategory: (row: PlanningProjectionRow) => void;
	canMaintain?: boolean;
}) {
	if (view === "business-domains") {
		const categories: CategoryRow[] = rows
			.filter((row) => row.source && !parentOf(row))
			.map((row) => ({
				key: row.id,
				code: row.cells[1] || "",
				name: row.cells[2] || "",
				domains: rows.filter((item) => parentOf(item) === row.id).length,
				row,
			}));
		const columns: CompactColumns<CategoryRow> = [
			{ title: "分类名称", dataIndex: "name" },
			{ title: "编码", dataIndex: "code" },
			{ title: "数据域", dataIndex: "domains", width: 64, align: "right" },
			{
				title: "操作",
				dataIndex: "actions",
				width: 56,
				align: "center",
				onCell: () => ({ onClick: (event) => event.stopPropagation() }),
				render: (_: unknown, item: CategoryRow) => (
					<RowActions
						items={[
							{
								key: "edit",
								label: canMaintain ? <Pencil size={14} /> : <Eye size={14} />,
								ariaLabel: `${canMaintain ? "编辑" : "查看"}分类 ${item.name}`,
								tooltip: canMaintain ? "编辑分类" : "查看分类",
								onClick: () => onEditCategory(item.row),
							},
						]}
					/>
				),
			},
		];
		return (
			<nav aria-label="业务分类导航" className="dmx-planning-category-nav">
				<div className="dmx-planning-category-head">
					<strong>业务分类</strong>
					<Button className={!value ? "active" : ""} onClick={() => onChange("")} type="link">
						全部数据域
					</Button>
				</div>
				<CompactTable<CategoryRow>
					columns={columns}
					dataSource={categories}
					locale={{ emptyText: "暂无业务分类，请先建立分类。" }}
					onRow={(item) => ({ onClick: () => onChange(item.key) })}
					pagination={false}
					rowClassName={(item) => (item.key === value ? "selected" : "")}
					rowKey="key"
					scroll={{ x: "max-content" }}
				/>
				<small>点击分类只看它下面的数据域。分类组织数据域；业务过程归属数据域。分类本身不能作为模型的数据域。</small>
			</nav>
		);
	}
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
