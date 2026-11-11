import { useQuery } from "@tanstack/react-query";
import { getModelWorkbenchSummaries } from "@/api/modelDeliveryStatusApi";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { Status } from "./PrototypePrimitives";

export function ModelCurrentProgressCard({
	modelSpecId,
	revision,
	checksum,
	environment,
	observationKey,
}: {
	modelSpecId: string;
	revision: number;
	checksum: string | null;
	environment: string;
	observationKey?: string | null;
}) {
	const query = useQuery({
		queryKey: ["model-current-progress", modelSpecId, revision, checksum, environment, observationKey],
		queryFn: async () =>
			(await getModelWorkbenchSummaries([modelSpecId], environment)).find((row) => row.modelSpecId === modelSpecId) ||
			null,
		retry: false,
		refetchInterval: (current) =>
			["NOT_READY", "PROCESSING"].includes(current.state.data?.progress?.state || "") ? 3000 : false,
	});
	return (
		<section className="dmx-wizard-results" aria-label="当前状态">
			<div>
				<strong>当前状态</strong>
				{query.isPending ? (
					<Status tone="info">读取中</Status>
				) : (
					<ModelCurrentProgressBadge
						progress={!query.isError && query.data?.readState === "OK" ? query.data.progress : null}
					/>
				)}
			</div>
		</section>
	);
}
