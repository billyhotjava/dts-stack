import { useEffect, useMemo, useState } from "react";
import type { ModelPackageJson, OfflineKitFreshness } from "@/api/modelSpecImportApi";

type KitSource = { assetKey: string; name: string; columns: string[] };

/** Sources the selection needs that came from an offline kit (they carry the platform asset key). */
export function kitSourcesToCheck(modelPackage: ModelPackageJson, requiredSourceIds: string[]): KitSource[] {
	const required = new Set(requiredSourceIds);
	return (modelPackage.sources || [])
		.filter((source) => required.has(source.dbtUniqueId) && source.assetKey)
		.map((source) => ({
			assetKey: source.assetKey as string,
			name: source.name,
			columns: (source.columns || []).map((column) => column.name),
		}));
}

/**
 * S106: an offline kit is a snapshot of the plan's sources. Before building, tell the operator which of those sources
 * are no longer confirmed or changed columns since the kit was exported. Advisory only; it never blocks the import.
 */
export function ReverseImportKitFreshness({ planId, sources }: { planId: string; sources: KitSource[] }) {
	const [result, setResult] = useState<OfflineKitFreshness | null>(null);
	const [failed, setFailed] = useState(false);
	const request = useMemo(() => JSON.stringify(sources), [sources]);

	useEffect(() => {
		const payload = JSON.parse(request) as KitSource[];
		setResult(null);
		setFailed(false);
		if (!planId || !payload.length) return;
		let cancelled = false;
		// Loaded on demand: the wizard steps otherwise depend on the API module for types only.
		import("@/api/modelSpecImportApi")
			.then(({ checkOfflineKitFreshness }) => checkOfflineKitFreshness(planId, payload))
			.then((next) => {
				if (!cancelled) setResult(next);
			})
			.catch(() => {
				if (!cancelled) setFailed(true);
			});
		return () => {
			cancelled = true;
		};
	}, [planId, request]);

	if (!planId || !sources.length) return null;
	return (
		<section aria-label="离线开发包来源核对" className="dmx-import-batch-settings">
			<h4>离线开发包来源核对</h4>
			{failed ? <p>暂时无法核对离线开发包来源，不影响导入；构建前请确认来源结构未变化。</p> : null}
			{!failed && !result ? <p>正在核对来自离线开发包的 {sources.length} 个来源…</p> : null}
			{result && !result.findings.length ? (
				<output>来自离线开发包的 {result.checkedSources} 个来源与当前规划一致。</output>
			) : null}
			{result?.findings.length ? (
				<ul>
					{result.findings.map((finding) => (
						<li key={`${finding.code}-${finding.source}`} role={finding.severity === "WARNING" ? "alert" : undefined}>
							{finding.message}
						</li>
					))}
				</ul>
			) : null}
		</section>
	);
}
