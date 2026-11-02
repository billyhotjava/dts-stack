import type { ReactNode } from "react";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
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
	if (summary.readState === "FAILED") return <Status tone="danger">状态读取失败</Status>;
	const build = summary.build;
	if (!build || build.state === "NOT_STARTED") return <Status tone="info">未构建</Status>;
	const mode = build.buildMode === "SCHEMA_ONLY" ? "仅结构" : "数据构建";
	const facts = [`r${build.modelRevision}`, environmentLabel(build.environment), mode].filter(Boolean).join(" · ");
	if (build.state === "SUCCEEDED")
		return (
			<Tip text={[facts, formatTime(build.observedAt), build.targetRelation].filter(Boolean).join(" · ")}>
				<Status tone="success">{build.buildMode === "SCHEMA_ONLY" ? "结构已创建" : "构建完成"}</Status>
			</Tip>
		);
	if (build.state === "RUNNING")
		return (
			<Tip text={facts}>
				<Status tone="info">构建中</Status>
			</Tip>
		);
	if (build.state === "WAITING_DATA") {
		const tables = summary.waitingFor || [];
		return (
			<Tip
				text={[
					facts,
					tables.length ? `表已建，等待 ${tables.join("、")} 接入数据后自动试算` : "表已建，即将自动试算",
				].join(" · ")}
			>
				<Status tone="info">{tables.length ? "等待数据" : "等待试算"}</Status>
			</Tip>
		);
	}
	if (build.state === "STRUCTURE_READY")
		return (
			<Tip text={`${facts} · 表已建，还没有试算`}>
				<Status tone="success">结构已创建</Status>
			</Tip>
		);
	if (build.state === "FAILED")
		return (
			<Tip text={`${facts} · 打开「构建」查看原因`}>
				<Status tone="danger">构建失败</Status>
			</Tip>
		);
	return (
		<Tip text={`${facts} · 结果尚未核验或不属于当前版本`}>
			<Status tone="warning">待确认</Status>
		</Tip>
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
