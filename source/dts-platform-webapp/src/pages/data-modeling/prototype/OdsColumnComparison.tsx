import { useMemo, useState } from "react";
import type { OdsPreparation } from "@/api/odsPreparationApi";
import { Button } from "./PrototypePrimitives";

/** Closed details do not mount potentially thousands of metadata cells. */
export function OdsColumnComparison({ preparation: p }: { preparation: OdsPreparation }) {
	const [open, setOpen] = useState(false);
	const [page, setPage] = useState(0);
	const actual = useMemo(() => new Map(p.actualColumns.map((c) => [c.name, c])), [p.actualColumns]);
	const fields = useMemo(
		() => [
			...p.declaredColumns.map((c) => ({ name: c.name, declared: c, actual: actual.get(c.name) })),
			...p.actualColumns
				.filter((c) => !p.declaredColumns.some((d) => d.name === c.name))
				.map((c) => ({ name: c.name, declared: undefined, actual: c })),
		],
		[p.declaredColumns, p.actualColumns, actual],
	);
	const current = Math.min(page, Math.max(0, Math.ceil(fields.length / 50) - 1));
	const detail = (c: (typeof p.declaredColumns)[number] | undefined) =>
		c
			? (c.primaryKey ? "主键" : "非主键") +
				" / " +
				(c.nullable ? "可空" : "非空") +
				" / " +
				(c.generation === "NONE" ? "无自动生成" : "自动生成") +
				" / " +
				(c.defaultValue || "无默认值")
			: "—";
	return (
		<details onToggle={(e) => setOpen(e.currentTarget.open)}>
			<summary>核对声明与实际结构（{fields.length} 个字段）</summary>
			{open ? (
				<>
					<div className="dmx-table-scroll">
						<table className="dmx-table">
							<thead>
								<tr>
									<th>字段</th>
									<th>模型类型</th>
									<th>实际类型</th>
									<th>模型主键 / 可空 / 生成 / 默认值</th>
									<th>实际主键 / 可空 / 生成 / 默认值</th>
								</tr>
							</thead>
							<tbody>
								{fields.slice(current * 50, current * 50 + 50).map((f) => (
									<tr key={f.name}>
										<td>{f.name}</td>
										<td>{f.declared?.dataType || "模型未声明"}</td>
										<td>{f.actual?.dataType || "未创建或无权查看"}</td>
										<td>{detail(f.declared)}</td>
										<td>{detail(f.actual)}</td>
									</tr>
								))}
							</tbody>
						</table>
					</div>
					{fields.length > 50 ? (
						<nav aria-label="字段分页">
							<Button disabled={current === 0} onClick={() => setPage(current - 1)}>
								上一页字段
							</Button>
							<span>
								{current + 1}/{Math.ceil(fields.length / 50)}
							</span>
							<Button disabled={(current + 1) * 50 >= fields.length} onClick={() => setPage(current + 1)}>
								下一页字段
							</Button>
						</nav>
					) : null}
				</>
			) : null}
		</details>
	);
}
