import type { ModelSpecImportPreviewJob } from "@/api/modelSpecImportApi";
import { Button } from "./PrototypePrimitives";
export function ReverseImportInspectionProgress({
	job,
	activeJobId,
	available,
	onResume,
	onCancel,
}: {
	job: ModelSpecImportPreviewJob | null;
	activeJobId: string;
	available: ModelSpecImportPreviewJob[];
	onResume: (id: string) => void;
	onCancel: () => void;
}) {
	if (activeJobId)
		return (
			<section className="dmx-panel" aria-label="后台检查进度" aria-live="polite">
				<strong>
					{job?.status === "QUEUED" ? "检查已排队" : job?.status === "RUNNING" ? "正在检查 ZIP" : "正在读取检查结果"}
				</strong>
				<p>检查在后台继续执行，可刷新页面后恢复。服务重启时会在租约到期后恢复；已取消或过期的作业不会继续。</p>
				<Button onClick={onCancel}>请求取消检查</Button>
			</section>
		);
	if (!available.length) return null;
	return (
		<section className="dmx-panel">
			<strong>尚未结束的 ZIP 检查</strong>
			{available.map((item) => (
				<Button key={item.jobId} onClick={() => onResume(item.jobId)}>
					继续查看 {new Date(item.createdAt).toLocaleString()} 的检查
				</Button>
			))}
		</section>
	);
}
