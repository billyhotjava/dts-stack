import { useEffect, useMemo, useState } from "react";
import type { ModelSpecImportSqlComparison } from "@/api/modelSpecImportApi";
import { Button, Modal } from "./PrototypePrimitives";
import { type DiffBlock, diffSqlLines, foldUnchanged } from "./services/sqlLineDiff";

const PAGE_LINES = 400;
const MARKS = { same: " ", removed: "-", added: "+" } as const;

/** S106 F5-T01: side effects of a re-import on a model's SQL, as a folded line comparison shown page by page. */
export function ReverseImportSqlComparison({
	runId,
	dbtUniqueId,
	onClose,
}: {
	runId: string;
	dbtUniqueId: string;
	onClose: () => void;
}) {
	const [comparison, setComparison] = useState<ModelSpecImportSqlComparison | null>(null);
	const [failed, setFailed] = useState(false);
	const [shown, setShown] = useState(PAGE_LINES);

	useEffect(() => {
		let active = true;
		import("@/api/modelSpecImportApi")
			.then(({ getModelSpecImportPreviewSql }) => getModelSpecImportPreviewSql(runId, dbtUniqueId))
			.then((next) => {
				if (active) setComparison(next);
			})
			.catch(() => {
				if (active) setFailed(true);
			});
		return () => {
			active = false;
		};
	}, [runId, dbtUniqueId]);

	const blocks = useMemo<DiffBlock[]>(
		() => (comparison ? foldUnchanged(diffSqlLines(comparison.currentSql, comparison.incomingSql)) : []),
		[comparison],
	);
	const changes = blocks.filter((block) => block.kind === "added" || block.kind === "removed").length;

	return (
		<Modal onClose={onClose} title={`SQL 对比：${dbtUniqueId}`} wide>
			{failed ? <p role="alert">SQL 读取失败，请稍后重试。</p> : null}
			{!failed && !comparison ? <p>正在读取 SQL…</p> : null}
			{comparison && !comparison.incomingAvailable ? (
				<p role="alert">预览已过期，本包 SQL 已清理，请重新预览后再对比。</p>
			) : null}
			{comparison && !comparison.currentSql ? (
				<p>平台上暂无该模型的 SQL（新建模型或尚未导入过加工逻辑），以下全部为本包内容。</p>
			) : null}
			{comparison ? (
				<>
					<p>“-”为平台当前版本，“+”为本包版本；已忽略空白差异，共 {changes} 行变化。</p>
					<pre className="dmx-table-issues dmx-sql-diff">
						{blocks.slice(0, shown).map((block, index) =>
							block.kind === "folded" ? (
								// biome-ignore lint/suspicious/noArrayIndexKey: blocks are positional and never reordered
								<div key={index}>… {block.count} 行未变化 …</div>
							) : (
								// biome-ignore lint/suspicious/noArrayIndexKey: blocks are positional and never reordered
								<div className={`dmx-sql-diff__${block.kind}`} key={index}>
									{MARKS[block.kind]} {block.text}
								</div>
							),
						)}
					</pre>
					{blocks.length > shown ? (
						<Button onClick={() => setShown((current) => current + PAGE_LINES)}>
							显示更多（剩余 {blocks.length - shown} 行）
						</Button>
					) : null}
				</>
			) : null}
		</Modal>
	);
}
