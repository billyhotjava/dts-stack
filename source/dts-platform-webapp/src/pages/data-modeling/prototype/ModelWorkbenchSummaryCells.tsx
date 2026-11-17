import type { ReactNode } from "react";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { Status } from "./PrototypePrimitives";

/**
 * F15 K1 cells for the modeling workbench list: the latest build of the current design revision and the
 * latest published version. Registration, quality, analysis and runs are owned by their own pages and are
 * deliberately not shown here.
 */

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };

const environmentLabel = (value?: string | null) => (value ? ENVIRONMENT_LABELS[value] || value : "");

const formatTime = (value?: string | null) => {
	if (!value) return "";
	const parsed = new Date(value);
	return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString("zh-CN", { hour12: false });
};

/** Details stay in the hover tip so each row is one line. */
function Tip({ text, children }: { text: string; children: ReactNode }) {
	return <span title={text || undefined}>{children}</span>;
}

export function ModelBuildSummaryCell({
	summary,
	loading,
}: {
	summary: ModelWorkbenchSummary | undefined;
	loading: boolean;
}) {
	if (loading && !summary) return <span className="dmx-table-muted">读取中…</span>;
	if (!summary) return <span className="dmx-table-muted">—</span>;
	const build = summary.build;
	const facts = build
		? [
				`r${build.modelRevision}`,
				environmentLabel(build.environment),
				build.buildMode === "SCHEMA_ONLY" ? "仅结构" : "数据构建",
				formatTime(build.observedAt),
				build.targetRelation,
			]
				.filter(Boolean)
				.join(" · ")
		: "";
	return (
		<ModelCurrentProgressBadge
			compact
			progress={summary.readState === "FAILED" ? null : summary.progress}
			details={facts}
		/>
	);
}

export function ModelPublishedSummaryCell({
	summary,
	loading,
}: {
	summary: ModelWorkbenchSummary | undefined;
	loading: boolean;
}) {
	if (loading && !summary) return <span className="dmx-table-muted">读取中…</span>;
	if (!summary) return <span className="dmx-table-muted">—</span>;
	if (summary.publishedReadState === "FAILED") return <Status tone="danger">发布记录读取失败</Status>;
	const published = summary.published;
	if (!published)
		return <span className="dmx-table-muted">{summary.readState === "FAILED" ? "发布状态待确认" : "未发布"}</span>;
	return (
		<Tip
			text={[environmentLabel(published.environment), formatTime(published.publishedAt), "发布"]
				.filter(Boolean)
				.join(" · ")}
		>
			<strong>r{published.modelRevision}</strong>
		</Tip>
	);
}
