import { useEffect, useState } from "react";
import { listPlanExecutionPublications, type PlanExecutionDeployment } from "@/api/modelSpecApi";
import type { PlanningDefaultTarget } from "@/api/planExecutionDefaultApi";
import { PlanningDefaultSyncDialog } from "@/pages/ops/PlanningDefaultSyncDialog";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };

type SyncTarget = PlanningDefaultTarget & { canDeploy: boolean };

/** Lets a modeler put built models into the plan's default processing task without leaving modeling. */
export function ModelTaskSyncAction({
	planId,
	modelIds,
	environment,
	zIndex,
	onSynced,
}: {
	planId: string;
	modelIds: string[];
	environment?: string;
	zIndex?: number;
	onSynced: (result: PlanExecutionDeployment) => void;
}) {
	const [targets, setTargets] = useState<SyncTarget[]>();
	const [failure, setFailure] = useState("");
	const [open, setOpen] = useState<PlanningDefaultTarget>();
	const modelKey = modelIds.join(",");
	useEffect(() => {
		let current = true;
		setTargets(undefined);
		setFailure("");
		const wanted = new Set(modelKey.split(","));
		void listPlanExecutionPublications(planId).then(
			(publications) => {
				if (!current) return;
				const found = new Map<string, SyncTarget>();
				for (const publication of publications) {
					if (!publication.executionTargetKey) continue;
					if (environment && publication.environment !== environment) continue;
					if (!publication.entries.some(({ modelSpecId }) => wanted.has(modelSpecId))) continue;
					const key = `${publication.environment}\u0000${publication.executionTargetKey}`;
					const prior = found.get(key);
					found.set(key, {
						environment: publication.environment,
						executionTargetKey: publication.executionTargetKey,
						canDeploy: Boolean(prior?.canDeploy || publication.canDeploy),
					});
				}
				setTargets([...found.values()]);
			},
			(error: unknown) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "读取可加入的加工任务失败。").message);
			},
		);
		return () => {
			current = false;
		};
	}, [planId, environment, modelKey]);
	const unavailable = failure
		? failure
		: !targets
			? "正在读取可加入的加工任务"
			: !targets.length
				? "所选模型在该环境还没建好表结构，暂不能加入加工任务"
				: targets.every(({ canDeploy }) => !canDeploy)
					? "当前账号没有部署加工任务的权限"
					: "";
	const usable = unavailable ? [] : targets!.filter(({ canDeploy }) => canDeploy);
	return (
		<>
			{usable.length ? (
				usable.map((target) => (
					<Button
						key={`${target.environment}:${target.executionTargetKey}`}
						primary
						onClick={() => setOpen({ environment: target.environment, executionTargetKey: target.executionTargetKey })}
					>
						{usable.length > 1
							? `加入加工任务（${ENVIRONMENT_LABELS[target.environment] || target.environment} · ${target.executionTargetKey}）`
							: "加入加工任务"}
					</Button>
				))
			) : (
				<Button disabled title={unavailable}>
					加入加工任务
				</Button>
			)}
			{open ? (
				<PlanningDefaultSyncDialog
					planId={planId}
					planName="当前规划"
					target={open}
					zIndex={zIndex}
					onClose={() => setOpen(undefined)}
					onSynced={(result) => {
						setOpen(undefined);
						onSynced(result);
					}}
				/>
			) : null}
		</>
	);
}
