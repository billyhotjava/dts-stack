import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { listSubjectDomains } from "@/api/subjectDomainApi";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { SubjectDomainForm } from "./PlanningEditors";
import { Button, RequestState, Status } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";
import {
	type HierarchicalSubjectDomainView,
	orderSubjectDomainsHierarchically,
	subjectDomainNodeTypeLabel,
} from "./services/subjectDomainHierarchyService";

const SUBJECT_STATUS_LABEL: Record<SubjectDomainView["status"], string> = {
	DRAFT: "草稿",
	CURRENT: "已确认",
	RETIRED: "已退役",
};

const SUBJECT_STATUS_TONE: Record<SubjectDomainView["status"], string> = {
	DRAFT: "warning",
	CURRENT: "success",
	RETIRED: "neutral",
};

const PAGE_SIZE = 30;

export function MartSubjectList({ martId, canMaintain }: { martId: string; canMaintain: boolean }) {
	const [rows, setRows] = useState<SubjectDomainView[]>([]);
	const [offset, setOffset] = useState(0);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState("");
	const [editing, setEditing] = useState<SubjectDomainView | "new" | null>(null);
	const [dirty, setDirty] = useState(false);
	const epoch = useRef(0);

	const load = useCallback(async () => {
		const sequence = ++epoch.current;
		setLoading(true);
		setError("");
		try {
			const result = await listSubjectDomains({ martId, offset, limit: PAGE_SIZE + 1 });
			if (!Array.isArray(result)) throw new Error("分析主题目录返回无效，请重试");
			if (sequence === epoch.current) setRows(result);
		} catch (e) {
			if (sequence === epoch.current) setError(normalizeModelingRequestFailure(e, "分析主题读取失败").message);
		} finally {
			if (sequence === epoch.current) setLoading(false);
		}
	}, [martId, offset]);

	useEffect(() => {
		void load();
		return () => {
			epoch.current++;
		};
	}, [load]);

	const choose = (row: SubjectDomainView | "new" | null) => {
		if (dirty && !window.confirm("分析主题修改尚未保存，确认放弃？")) return;
		setDirty(false);
		setEditing(row);
	};

	const pageRows = useMemo(() => rows.slice(0, PAGE_SIZE), [rows]);
	const orderedPageRows = useMemo(
		() => orderSubjectDomainsHierarchically(pageRows as HierarchicalSubjectDomainView[]),
		[pageRows],
	);
	const pageNumber = Math.floor(offset / PAGE_SIZE) + 1;
	const hasNextPage = rows.length > PAGE_SIZE;

	return (
		<section aria-label="集市分析主题" className="dmx-mart-subjects">
			<header className="dmx-mart-subjects__header">
				<div className="dmx-mart-subjects__title">
					<h3>分析主题（原主题域）</h3>
					{!editing && !loading && !error ? (
						<span className="dmx-mart-subjects__count">{pageRows.length} 项</span>
					) : null}
				</div>
				<div className="dmx-mart-subjects__actions">
					{editing ? (
						<Button onClick={() => choose(null)}>返回主题列表</Button>
					) : (
						<>
							<Button disabled={!canMaintain || loading} onClick={() => choose("new")}>
								新建分析主题
							</Button>
							<Button disabled={loading} onClick={() => void load()}>
								刷新分析主题
							</Button>
						</>
					)}
				</div>
			</header>

			{editing ? (
				<div className="dmx-mart-subjects__editor" onChange={() => setDirty(true)}>
					<SubjectDomainForm
						key={editing === "new" ? "new" : editing.id}
						initial={editing === "new" ? null : editing}
						initialMartId={martId}
						canMaintain={canMaintain}
						onDone={async () => {
							setDirty(false);
							setEditing(null);
							await load();
						}}
					/>
				</div>
			) : (
				<>
					{loading ? (
						<RequestState kind="loading" title="正在读取分析主题" description="只读取当前集市中的主题" />
					) : error ? (
						<RequestState kind="error" title="分析主题读取失败" description={error} onRetry={() => void load()} />
					) : orderedPageRows.length ? (
						<ul className="dmx-mart-subjects__list">
							{orderedPageRows.map(({ item: row, depth, parentName, nodeType }) => (
								<li
									className="dmx-mart-subjects__item"
									data-depth={depth}
									key={row.id}
									style={depth > 0 ? { paddingLeft: 12 + depth * 18 } : undefined}
								>
									<div style={{ display: "inline-flex", alignItems: "center", gap: 8, minWidth: 0, flexWrap: "wrap" }}>
										{depth > 0 ? (
											<span aria-hidden="true" style={{ color: "var(--dmx-muted, #6b7280)", fontSize: 12 }}>
												└
											</span>
										) : null}
										<Button className="dmx-mart-subjects__link" type="link" onClick={() => choose(row)}>
											<span>{row.name}</span>
											<span className="dmx-mart-subjects__code">{row.code}</span>
										</Button>
										<span
											className="dmx-mart-subjects__node-type"
											data-node-type={nodeType}
											style={{
												padding: "1px 6px",
												borderRadius: 4,
												background:
													nodeType === "SUBJECT_DOMAIN"
														? "#eef4ff"
														: nodeType === "BUSINESS_OBJECT"
															? "#f3effe"
															: "#eef2f7",
												color:
													nodeType === "SUBJECT_DOMAIN"
														? "#2557c7"
														: nodeType === "BUSINESS_OBJECT"
															? "#6236b8"
															: "#4b5563",
												fontSize: 11,
												lineHeight: "18px",
											}}
										>
											{subjectDomainNodeTypeLabel(nodeType)}
										</span>
										{parentName ? (
											<span className="dmx-mart-subjects__parent" style={{ color: "var(--dmx-muted, #6b7280)", fontSize: 12 }}>
												上级：{parentName}
											</span>
										) : null}
									</div>
									<Status tone={SUBJECT_STATUS_TONE[row.status]}>{SUBJECT_STATUS_LABEL[row.status]}</Status>
								</li>
							))}
						</ul>
					) : (
						<p className="dmx-mart-subjects__empty">当前集市暂无分析主题。</p>
					)}
					<nav aria-label="分析主题分页" className="dmx-mart-subjects__pagination">
						<span className="dmx-mart-subjects__page-label">第 {pageNumber} 页</span>
						<div className="dmx-mart-subjects__page-actions">
							<Button disabled={offset === 0 || loading} onClick={() => setOffset(Math.max(0, offset - PAGE_SIZE))}>
								上一页主题
							</Button>
							<Button disabled={!hasNextPage || loading} onClick={() => setOffset(offset + PAGE_SIZE)}>
								下一页主题
							</Button>
						</div>
					</nav>
				</>
			)}
		</section>
	);
}
