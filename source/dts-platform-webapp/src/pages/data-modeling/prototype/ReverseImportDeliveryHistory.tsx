import { useEffect, useState } from "react";
import { getImportDeliveryHistory, type ImportDeliveryHistory } from "@/api/modelImportDeliveryApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ReverseImportDeliveryHistory({ planId, onOpen }: { planId: string; onOpen: (runId: string) => void }) {
	const [open, setOpen] = useState(false);
	const [rows, setRows] = useState<ImportDeliveryHistory[]>([]);
	const [loading, setLoading] = useState(false);
	const [failure, setFailure] = useState("");
	useEffect(() => {
		if (!open || !planId) return;
		let current = true;
		setLoading(true);
		setFailure("");
		getImportDeliveryHistory(planId)
			.then((result) => {
				if (current) setRows(result);
			})
			.catch((error) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "导入历史读取失败。").message);
			})
			.finally(() => {
				if (current) setLoading(false);
			});
		return () => {
			current = false;
		};
	}, [planId, open]);
	if (!planId) return null;
	return (
		<section className="dmx-panel">
			<Button onClick={() => setOpen((value) => !value)}>{open ? "收起导入历史" : "导入历史与批次进度"}</Button>
			{open ? (
				loading ? (
					<p aria-live="polite">正在读取导入历史…</p>
				) : failure ? (
					<p role="alert">{failure}</p>
				) : rows.length ? (
					<ul>
						{rows.map((row) => (
							<li key={row.runId}>
								<Button onClick={() => onOpen(row.runId)}>
									{new Date(row.createdAt).toLocaleString()} · {row.modelCount} 个模型
								</Button>
							</li>
						))}
					</ul>
				) : (
					<p>当前规划暂无导入历史。</p>
				)
			) : null}
		</section>
	);
}
