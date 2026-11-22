import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { getModelWorkbenchSummaries } from "@/api/modelDeliveryStatusApi";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { buildModelDataManagementUrl, buildModelWorkbenchReturnUrl } from "./modelDataManagementLink";
import { Button, Status } from "./PrototypePrimitives";

export function ModelCurrentProgressCard({
	modelSpecId,
	revision,
	checksum,
	environment,
	refreshKey,
	onRefreshModel,
}: {
	modelSpecId: string;
	revision: number;
	checksum: string | null;
	environment: string;
	refreshKey?: number;
	onRefreshModel?: () => void;
}) {
	const query = useQuery({
		queryKey: ["model-current-progress", modelSpecId, revision, checksum, environment, refreshKey],
		queryFn: async () =>
			(await getModelWorkbenchSummaries([modelSpecId], environment)).find((row) => row.modelSpecId === modelSpecId) ||
			null,
		retry: false,
		refetchInterval: (current) =>
			["NOT_READY", "PROCESSING"].includes(current.state.data?.progress?.state || "") ? 3000 : false,
	});
	const row = !query.isError && query.data?.readState === "OK" ? query.data : null;
	const versionChanged = row && (
		row.modelRevision !== revision ||
		row.modelChecksum !== checksum ||
		row.progress?.reasonCode === "MODEL_PROGRESS_VERSION_CHANGED"
	);
	const progress = !versionChanged && row?.progress?.reasonCode !== "MODEL_PROGRESS_READ_FAILED" ? row?.progress : null;
	return (
		<section className="dmx-wizard-results" aria-label="当前状态">
			<div>
				<strong>当前状态</strong>
				{query.isPending ? (
					<Status tone="info">读取中</Status>
				) : versionChanged ? (
					<>
						<Status tone="warning">模型版本已变化</Status>
						{onRefreshModel ? <Button type="link" onClick={onRefreshModel}>刷新模型</Button> : null}
					</>
				) : !progress ? (
					<>
						<Status tone="warning">状态读取失败</Status>
						<Button type="link" disabled={query.isFetching} onClick={() => void query.refetch()}>重试</Button>
					</>
				) : (
					<ModelCurrentProgressBadge progress={progress} compact />
				)}
				{progress?.state === "READY" ? (
					<Link
						className="dmx-wizard-asset-link"
						to={buildModelDataManagementUrl({
							modelSpecId,
							environment,
							returnTo: buildModelWorkbenchReturnUrl(modelSpecId, environment),
						})}
					>
						查看数据资产
					</Link>
				) : null}
			</div>
		</section>
	);
}
