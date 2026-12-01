import { useEffect, useState } from "react";
import { listPlanExecutionPublications, type PlanExecutionDeployment } from "@/api/modelSpecApi";
import type { PlanningDefaultTarget } from "@/api/planExecutionDefaultApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { PlanningDefaultSyncDialog } from "@/pages/ops/PlanningDefaultSyncDialog";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };

type SyncTarget = PlanningDefaultTarget & { canDeploy: boolean; modelIds: Set<string> };

/** Lets a modeler put built models into the plan's default processing task without leaving modeling. */
export function ModelTaskSyncAction({
	planId,
	models,
	environment,
	zIndex,
	onSynced,
}: {
	planId: string;
	models: Pick<ModelSpecView, "id" | "name">[];
	environment?: string;
	zIndex?: number;
	onSynced: (result: PlanExecutionDeployment) => void;
}) {
	const [targets, setTargets] = useState<SyncTarget[]>();
	const [failure, setFailure] = useState("");
	const [open, setOpen] = useState<PlanningDefaultTarget>();
	const modelKey = models.map(model => model.id).join(",");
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
					if (!publication.entries.some(entry => wanted.has(entry.modelSpecId))) continue;
					const key = `${publication.environment}\u0000${publication.executionTargetKey}`;
					const target = found.get(key) ?? {
						environment: publication.environment,
						executionTargetKey: publication.executionTargetKey,
						canDeploy: false,
						modelIds: new Set<string>(),
					};
					target.canDeploy ||= publication.canDeploy;
					for (const { modelSpecId } of publication.entries) target.modelIds.add(modelSpecId);
					found.set(key, target);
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
	const matching = (targets ?? []).filter(target => models.some(model => target.modelIds.has(model.id)));
	const complete = matching.filter(target => models.every(model => target.modelIds.has(model.id)));
	const usable = complete.filter(({ canDeploy }) => canDeploy);
	let unavailable = failure;
	let missing = "";
	if (!failure && !usable.length) {
		if (!targets) {
			unavailable = "正在读取可加入的加工任务";
		} else if (!matching.length) {
			unavailable = "所选模型在该环境还没建好表结构，暂不能加入加工任务";
			missing = `缺少所选模型：${models.map(model => model.name).join("、")}`;
		} else if (complete.length) {
			unavailable = "当前账号没有部署加工任务的权限";
		} else {
			missing = matching.map(target => {
				const names = models.filter(model => !target.modelIds.has(model.id)).map(model => model.name);
				return `${ENVIRONMENT_LABELS[target.environment] || target.environment} · ${target.executionTargetKey} 缺少 ${names.join("、")}`;
			}).join("。");
			unavailable = missing;
		}
	}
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
			{missing ? <span>{missing}</span> : null}
			{open ? (
				<PlanningDefaultSyncDialog
					planId={planId}
					planName="当前规划"
					target={open}
					requiredModels={models}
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
