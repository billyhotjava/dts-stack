import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { getModelWorkbenchSummaries } from "@/api/modelDeliveryStatusApi";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { buildModelDataManagementUrl, buildModelWorkbenchReturnUrl } from "./modelDataManagementLink";
import { Status } from "./PrototypePrimitives";

export function ModelCurrentProgressCard({
	modelSpecId,
	revision,
	checksum,
	environment,
	refreshKey,
}: {
	modelSpecId: string;
	revision: number;
	checksum: string | null;
	environment: string;
	refreshKey?: number;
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
	const row = query.data;
	const progress =
		!query.isError && row?.readState === "OK" && row.modelRevision === revision && row.modelChecksum === checksum
			? row.progress
			: null;
	return (
		<section className="dmx-wizard-results" aria-label="当前状态">
			<div>
				<strong>当前状态</strong>
				{query.isPending ? (
					<Status tone="info">读取中</Status>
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
