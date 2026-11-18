import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { getModelServingSyncStatus, retryModelServingSync } from "@/api/modelSpecApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelAnalysisPreparationAction({
	modelSpecId,
	revision,
	checksum,
	datasetId,
	canMaintain,
}: {
	modelSpecId: string;
	revision: number;
	checksum: string;
	datasetId: string;
	canMaintain: boolean;
}) {
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const query = useQuery({
		queryKey: ["model-serving-sync", modelSpecId, revision, checksum, datasetId],
		queryFn: () => getModelServingSyncStatus(modelSpecId),
		retry: false,
	});
	const current = query.data;
	const published = current?.latestPublishedRef;
	const matches =
		current?.modelSpecId === modelSpecId &&
		published?.modelSpecId === modelSpecId &&
		published.modelRevision === revision &&
		published.modelChecksum === checksum &&
		published.physicalAssetId === datasetId;
	const retry = async () => {
		if (busy || !canMaintain || !matches || !current) return;
		setBusy(true);
		setFailure("");
		try {
			await retryModelServingSync(current);
			await query.refetch();
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "分析准备重试失败").message);
		} finally {
			setBusy(false);
		}
	};
	if (query.isError) {
		return (
			<div role="status">
				分析状态读取失败 <Button onClick={() => void query.refetch()}>刷新分析状态</Button>
			</div>
		);
	}
	if (!matches || current?.syncStatus !== "SYNC_FAILED") return null;
	return (
		<div>
			{failure ? <div role="alert">{failure}</div> : null}
			<Button disabled={!canMaintain || busy} onClick={() => void retry()}>
				{busy ? "处理中…" : "重试分析准备"}
			</Button>
		</div>
	);
}
