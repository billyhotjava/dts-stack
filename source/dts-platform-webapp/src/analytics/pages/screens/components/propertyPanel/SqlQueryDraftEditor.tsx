import { useEffect, useState } from "react";

interface SqlQueryDraftEditorProps {
	/** SQL currently stored on the component (the one the renderer queries). */
	value: string;
	/** Whether a database has been chosen; without one the SQL cannot run. */
	databaseSelected: boolean;
	onCommit: (query: string) => void;
}

/**
 * SQL text is edited as a local draft and only written to the component (which is what triggers the
 * query) on an explicit action: the "运行查询" button, Ctrl/⌘+Enter, or leaving the editor. Writing
 * every keystroke used to fire one POST /bi/api/dataset per character (S10DC-179).
 */
export function SqlQueryDraftEditor({ value, databaseSelected, onCommit }: SqlQueryDraftEditorProps) {
	const [draft, setDraft] = useState(value);

	useEffect(() => {
		setDraft(value);
	}, [value]);

	const dirty = draft !== value;
	const commit = () => {
		if (draft !== value) onCommit(draft);
	};

	return (
		<>
			<div className="property-row flex items-center mb-3">
				<label className="property-label w-20 text-xs text-text-secondary" htmlFor="screen-sql-query">
					SQL
				</label>
				<textarea
					id="screen-sql-query"
					className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
					rows={6}
					value={draft}
					onChange={(e) => setDraft(e.target.value)}
					onBlur={commit}
					onKeyDown={(e) => {
						if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
							e.preventDefault();
							commit();
						}
					}}
					placeholder="select * from public.table where day = {{day}} limit 200"
				/>
			</div>
			<div className="property-row flex items-center mb-3" style={{ gap: 8 }}>
				<span className="w-20" />
				<button
					type="button"
					className="property-btn-small inline-flex items-center justify-center px-3 py-1.5 min-h-8 border border-border-default rounded bg-surface-card text-text-primary text-xs cursor-pointer transition-all duration-200 hover:border-brand hover:bg-brand/10 disabled:opacity-45 disabled:cursor-not-allowed"
					disabled={!databaseSelected || !dirty || draft.trim().length === 0}
					onClick={commit}
				>
					运行查询
				</button>
				<span className="text-xs text-text-secondary" aria-live="polite">
					{!databaseSelected
						? "请先选择数据库"
						: dirty
							? "SQL 已修改，点击运行查询或按 Ctrl+Enter 读取样例"
							: "样例按当前 SQL 读取"}
				</span>
			</div>
		</>
	);
}
