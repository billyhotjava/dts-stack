import type { ModelCurrentProgress, ModelCurrentProgressState } from "@/api/modelCurrentProgress";
import styles from "./ModelCurrentProgressBadge.module.css";
import { Status } from "./PrototypePrimitives";

const PRESENTATION: Record<ModelCurrentProgressState, { label: string; tone: "info" | "success" | "danger" }> = {
	NOT_READY: { label: "未就绪", tone: "info" },
	PROCESSING: { label: "处理中", tone: "info" },
	READY: { label: "已就绪", tone: "success" },
	NEEDS_ATTENTION: { label: "需处理", tone: "danger" },
};

/** Shared by the list, build dialog and model detail. Status is decided by the backend. */
export function ModelCurrentProgressBadge({
	progress,
	details,
	compact = false,
}: {
	progress: ModelCurrentProgress | null | undefined;
	details?: string;
	/** List rows: status, shortened message and link on one line; the full text stays in the hover tip. */
	compact?: boolean;
}) {
	const presentation = progress && PRESENTATION[progress.state];
	const shown = presentation || PRESENTATION.NEEDS_ATTENTION;
	const message = progress && presentation ? progress.message : "状态读取失败，请刷新重试";
	const upstreamTask = progress?.upstreams.find((source) => source.taskId != null && source.state !== "READY")?.taskId;
	const taskId = progress?.taskId ?? upstreamTask;
	const canOpenTask = Number.isSafeInteger(taskId) && Number(taskId) > 0;
	const needsAccess =
		progress?.reasonCode === "ODS_NOT_INGESTED" || progress?.reasonCode === "MODEL_UPSTREAM_NOT_READY";
	return (
		<span
			className={compact ? `${styles.progress} ${styles.compact}` : styles.progress}
			title={[message, details].filter(Boolean).join("\n")}
		>
			<Status tone={shown.tone}>{shown.label}</Status>
			<span className={styles.message}>
				{message}
			</span>
			{canOpenTask ? (
				<a
					className={styles.action}
					href={`#/foundation/data-sources/access/${taskId}`}
					target="_blank"
					rel="noopener noreferrer"
				>
					查看接入任务
				</a>
			) : needsAccess ? (
				<a
					className={styles.action}
					href="#/foundation/data-sources/access/new?kind=file"
					target="_blank"
					rel="noopener noreferrer"
				>
					配置数据接入
				</a>
			) : null}
		</span>
	);
}

/** Counts the backend states without deriving any new readiness rule in the browser. */
export function ModelCurrentProgressSummary({
	progress,
}: {
	progress: Array<ModelCurrentProgress | null | undefined>;
}) {
	const counts: Record<ModelCurrentProgressState, number> = {
		NOT_READY: 0,
		PROCESSING: 0,
		READY: 0,
		NEEDS_ATTENTION: 0,
	};
	for (const row of progress) counts[row && PRESENTATION[row.state] ? row.state : "NEEDS_ATTENTION"]++;
	return (
		<span>
			{(Object.keys(counts) as ModelCurrentProgressState[])
				.map((state) => `${PRESENTATION[state].label} ${counts[state]} 个`)
				.join("，")}
		</span>
	);
}
