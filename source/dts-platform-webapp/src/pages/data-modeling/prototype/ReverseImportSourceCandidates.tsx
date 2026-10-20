import { useEffect, useMemo, useState } from "react";
import type { ImportSourceCandidates } from "@/api/modelSpecImportApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { Button, Status } from "./PrototypePrimitives";
import { isCurrentImportSource } from "./services/importSourceMapping";
import { sourceParts } from "./services/importSourceMappingCsv";

type SourceRelation = readonly [string, string, string?];
type Query = { dbtUniqueId: string; sourceName: string; tableName: string; assetKey?: string | null };

/** Requests stay well inside the proxy timeout; the server applies each one in its own chunks. */
export const REGISTRATION_REQUEST_SIZE = 100;

export function sourceCandidateQueries(relations: SourceRelation[]): Query[] {
	return relations
		.filter(([id]) => id.startsWith("source."))
		.map((relation) => {
			const { sourceName, tableName } = sourceParts(relation);
			return { dbtUniqueId: relation[0], sourceName, tableName, assetKey: relation[2] || null };
		});
}

/**
 * S106 F3-T02: the dbt sources an import needs, grouped as confirmed / uniquely matched / ambiguous / not found.
 * Unique matches are registered and confirmed in one action (server-side, with the inventory's own checks), and
 * each registered source is mapped to its dbt source. Ambiguous ones need an explicit choice; nothing is guessed.
 */
export function ReverseImportSourceCandidates({
	planId,
	relations,
	onSourcesChanged,
	onSourceMapping,
}: {
	planId: string;
	relations: SourceRelation[];
	onSourcesChanged?: (sources: WarehousePlanSourceBindingView[], planId: string) => void;
	onSourceMapping: (sourceId: string, bindingId: string) => void;
}) {
	const queries = useMemo(() => sourceCandidateQueries(relations), [relations]);
	const request = useMemo(() => JSON.stringify(queries), [queries]);
	const [result, setResult] = useState<ImportSourceCandidates | null>(null);
	const [refresh, setRefresh] = useState(0);
	const [failed, setFailed] = useState(false);
	const [busy, setBusy] = useState("");
	const [message, setMessage] = useState("");
	const [failures, setFailures] = useState<string[]>([]);
	const [choices, setChoices] = useState<Record<string, string>>({});

	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh re-runs the lookup after a registration
	useEffect(() => {
		const payload = JSON.parse(request) as Query[];
		setFailed(false);
		if (!planId || !payload.length) {
			setResult(null);
			return;
		}
		let cancelled = false;
		import("@/api/modelSpecImportApi")
			.then(({ resolveImportSourceCandidates }) => resolveImportSourceCandidates(planId, payload))
			.then((next) => {
				if (!cancelled) setResult(next);
			})
			.catch(() => {
				if (!cancelled) setFailed(true);
			});
		return () => {
			cancelled = true;
		};
	}, [planId, request, refresh]);

	if (!planId || !queries.length) return null;
	const matched = (result?.sources || []).filter((item) => item.status === "MATCHED");
	const ambiguous = (result?.sources || []).filter((item) => item.status === "AMBIGUOUS");

	const register = async (targets: Array<{ dbtUniqueId: string; tableId: string }>) => {
		if (!targets.length) return;
		setFailures([]);
		setMessage("");
		const { batchRegisterWarehousePlanSources } = await import("@/api/warehousePlanApi");
		let registered = 0;
		let already = 0;
		const failed: string[] = [];
		let bindings: WarehousePlanSourceBindingView[] | null = null;
		const tableIds = Array.from(new Set(targets.map((target) => target.tableId)));
		try {
			for (let start = 0; start < tableIds.length; start += REGISTRATION_REQUEST_SIZE) {
				const slice = tableIds.slice(start, start + REGISTRATION_REQUEST_SIZE);
				setBusy(`正在登记 ${Math.min(start + slice.length, tableIds.length)} / ${tableIds.length}`);
				const outcome = await batchRegisterWarehousePlanSources(planId, slice);
				registered += outcome.registered;
				already += outcome.alreadyConfirmed;
				bindings = outcome.bindings;
				for (const item of outcome.items) {
					if (item.status === "FAILED") failed.push(`${item.tableId}：${item.message || item.code || "登记失败"}`);
				}
				const bindingByTable = new Map(
					outcome.items.filter((item) => item.bindingId).map((item) => [item.tableId, item.bindingId as string]),
				);
				for (const target of targets) {
					const bindingId = bindingByTable.get(target.tableId);
					if (bindingId) onSourceMapping(target.dbtUniqueId, bindingId);
				}
			}
			setMessage(
				`已登记并确认 ${registered} 个来源${already ? `，${already} 个此前已确认` : ""}${failed.length ? `，${failed.length} 个失败` : ""}。`,
			);
		} catch {
			setMessage("批量登记中断，已完成的部分已生效；请重新核对后继续登记（重复提交不会重复登记）。");
		} finally {
			setFailures(failed);
			if (bindings && onSourcesChanged) onSourcesChanged(bindings.filter(isCurrentImportSource), planId);
			setBusy("");
			setRefresh((value) => value + 1);
		}
	};

	return (
		<section aria-label="来源登记" className="dmx-import-batch-settings">
			<h4>来源登记</h4>
			{failed ? <p>暂时无法匹配平台目录。</p> : null}
			{!failed && !result ? <p>正在匹配平台目录…</p> : null}
			{result ? (
				<>
					<div className="dmx-summary-line">
						<Status tone="success">已确认 {result.counts.CONFIRMED || 0}</Status>
						<Status tone="info">唯一匹配待登记 {result.counts.MATCHED || 0}</Status>
						<Status tone={result.counts.AMBIGUOUS ? "warning" : "neutral"}>
							多义待选择 {result.counts.AMBIGUOUS || 0}
						</Status>
						<Status tone={result.counts.NOT_FOUND ? "danger" : "neutral"}>未找到 {result.counts.NOT_FOUND || 0}</Status>
					</div>
					{matched.length || busy ? (
						<Button
							disabled={Boolean(busy) || !matched.length}
							onClick={() =>
								void register(
									matched.map((item) => ({ dbtUniqueId: item.dbtUniqueId, tableId: item.candidates[0].tableId })),
								)
							}
							primary
							title="按开发包资产编号，或 source 名称 = 命名空间、表名 = 物理表名精确匹配；同名多个时不自动选择。"
						>
							{busy || `登记并确认 ${matched.length} 个唯一匹配的来源`}
						</Button>
					) : null}
					{ambiguous.length ? (
						<div className="dmx-mapping-grid">
							{ambiguous.map((item) => (
								<label key={item.dbtUniqueId}>
									<span>多义：{item.dbtUniqueId}</span>
									<select
										onChange={(event) =>
											setChoices((current) => ({ ...current, [item.dbtUniqueId]: event.target.value }))
										}
										value={choices[item.dbtUniqueId] || ""}
									>
										<option value="">请选择</option>
										{item.candidates.map((candidate) => (
											<option key={candidate.tableId} value={candidate.tableId}>
												{[candidate.namespace, candidate.tableName].filter(Boolean).join(".")} ·{" "}
												{candidate.displayName || candidate.tableId}
											</option>
										))}
									</select>
								</label>
							))}
							<Button
								disabled={Boolean(busy) || !ambiguous.some((item) => choices[item.dbtUniqueId])}
								onClick={() =>
									void register(
										ambiguous
											.filter((item) => choices[item.dbtUniqueId])
											.map((item) => ({ dbtUniqueId: item.dbtUniqueId, tableId: choices[item.dbtUniqueId] })),
									)
								}
							>
								登记所选来源
							</Button>
						</div>
					) : null}
					{result.notFound.length ? (
						<ul>
							{result.notFound.map((cause) => (
								<li key={cause.sourceName} role="alert">
									source {cause.sourceName || "（未命名）"}：{cause.sources} 张表在平台目录中找不到或无权访问（
									{cause.tables.slice(0, 10).join("、")}
									{cause.tables.length > 10 ? " 等" : ""}）
								</li>
							))}
						</ul>
					) : null}
				</>
			) : null}
			{message ? <output>{message}</output> : null}
			{failures.length ? (
				<pre className="dmx-table-issues" role="alert">
					{failures.slice(0, 50).join("\n")}
				</pre>
			) : null}
		</section>
	);
}
