import { Alert, Button, Modal, Select, Typography } from "antd";
import { useEffect, useState } from "react";
import { getModelingAuthorization } from "@/api/modelingAccessApi";
import {
	deployPlanExecution,
	listPlanExecutionPublications,
	type PlanExecutionDeployment,
	type PlanExecutionPublication,
} from "@/api/modelSpecApi";
import type { PlanningDefaultTarget } from "@/api/planExecutionDefaultApi";
import type { WarehousePlanHeader } from "@/api/warehousePlanApi";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";
import { PlanningDefaultSyncDialog } from "./PlanningDefaultSyncDialog";

type Choice = { plan: WarehousePlanHeader; publication: PlanExecutionPublication };
const ENV: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };

export function PlanExecutionPublicationPicker({
	plans,
	onDeployed,
	refreshKey,
}: {
	plans: WarehousePlanHeader[];
	onDeployed: () => Promise<void>;
	refreshKey: unknown;
}) {
	const [choices, setChoices] = useState<Choice[]>([]);
	const [departmentNames, setDepartmentNames] = useState<Map<string, string> | null>();
	const [departmentRefreshKey, setDepartmentRefreshKey] = useState(0);
	const [selected, setSelected] = useState<string>();
	const [releaseIds, setReleaseIds] = useState<string[]>([]);
	const [deploymentId, setDeploymentId] = useState("");
	const [failure, setFailure] = useState("");
	const [notice, setNotice] = useState("");
	const [busy, setBusy] = useState(false);
	const [confirming, setConfirming] = useState(false);
	const [defaultScope, setDefaultScope] = useState<{
		planId: string;
		planLabel: string;
		target: PlanningDefaultTarget;
	}>();
	// biome-ignore lint/correctness/useExhaustiveDependencies: the refresh button explicitly reloads the department directory.
	useEffect(() => {
		let current = true;
		void getModelingAuthorization().then(
			({ departments }) => {
				if (current) setDepartmentNames(new Map(departments.map(({ code, name }) => [code, name])));
			},
			() => {
				if (current) setDepartmentNames(null);
			},
		);
		return () => {
			current = false;
		};
	}, [departmentRefreshKey]);
	// biome-ignore lint/correctness/useExhaustiveDependencies: refreshKey is the explicit publication refresh trigger.
	useEffect(() => {
		let current = true;
		setSelected(undefined);
		setReleaseIds([]);
		setChoices([]);
		setConfirming(false);
		void Promise.all(
			plans.map(async (plan) => {
				try {
					return {
						choices: (await listPlanExecutionPublications(plan.id)).map((publication) => ({ plan, publication })),
						failed: false,
					};
				} catch {
					return { choices: [], failed: true };
				}
			}),
		).then((results) => {
			if (!current) return;
			setChoices(results.flatMap((result) => result.choices));
			setFailure(results.some((result) => result.failed) ? "部分规划的已发布版本读取失败，请刷新后重试。" : "");
		});
		return () => {
			current = false;
		};
	}, [plans, refreshKey]);
	const labelCounts = new Map<string, number>();
	const displayChoices = choices.map(({ plan, publication }) => {
		const departmentCode = plan.ownerDepartmentId;
		const department = departmentCode && (departmentNames?.get(departmentCode) || `部门 ${departmentCode}`);
		const planLabel = department ? `${department} · ${plan.name}` : plan.name;
		const targetLabel = [ENV[publication.environment] || publication.environment, publication.executionTargetKey]
			.filter(Boolean)
			.join(" · ");
		const label = `${planLabel} · ${targetLabel}`;
		labelCounts.set(label, (labelCounts.get(label) || 0) + 1);
		return { plan, publication, planLabel, targetLabel, label };
	});
	const labeledChoices = displayChoices.map((item) => {
		if (labelCounts.get(item.label) === 1) return item;
		const planLabel = `${item.plan.code} · ${item.planLabel}`;
		return { ...item, planLabel, label: `${planLabel} · ${item.targetLabel}` };
	});
	const choice = labeledChoices.find((value) => value.publication.candidateId === selected);
	const selectedEntries = choice?.publication.entries.filter((entry) => releaseIds.includes(entry.releaseId)) || [];
	const deploy = async () => {
		if (!choice || !deploymentId || !selectedEntries.length) return;
		setBusy(true);
		setFailure("");
		setNotice("");
		let result: PlanExecutionDeployment;
		try {
			result = await deployPlanExecution(choice.plan.id, choice.publication, { releaseIds, deploymentId });
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "部署提交失败，可保留当前选择重试。").message);
			return;
		} finally {
			setBusy(false);
		}
		setConfirming(false);
		setNotice(`任务版本 r${result.jobRevision} 已提交部署，部署完成后需单独启用。`);
		try {
			await onDeployed();
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "部署已提交，列表刷新失败，请点击刷新。").message);
		}
	};
	return (
		<section aria-label="部署已发布版本" style={{ marginBottom: 16 }}>
			<div>
				<div style={{ display: "flex", flexWrap: "wrap", alignItems: "center", gap: 8 }}>
					<Typography.Text strong>部署已发布版本</Typography.Text>
					<Select
						aria-label="选择部署版本"
						value={selected}
						disabled={busy}
						onChange={(value) => {
							setSelected(value);
							setReleaseIds([]);
							setDeploymentId("");
							setConfirming(false);
						}}
						style={{ width: 320, maxWidth: "100%", minWidth: 0 }}
						placeholder="选择规划与环境"
						virtual={false}
						options={labeledChoices.map(({ plan, publication, planLabel, targetLabel, label }) => ({
							value: publication.candidateId,
							label,
							planLabel,
							targetLabel,
							"aria-label": label,
							title: departmentNames === null && plan.ownerDepartmentId ? `${label}（部门名称读取失败）` : label,
							disabled: !publication.canDeploy,
						}))}
						optionRender={({ data }) => (
							<div style={{ whiteSpace: "normal", overflowWrap: "anywhere" }}>
								<div>{data.planLabel}</div>
								<div>{data.targetLabel}</div>
							</div>
						)}
					/>
					<Button
						disabled={!choice?.publication.canDeploy || !selectedEntries.length || busy}
						onClick={() => {
							setDeploymentId(crypto.randomUUID());
							setConfirming(true);
						}}
					>
						部署所选模型
					</Button>
					<Button
						disabled={busy || !choice?.publication.canDeploy || !choice.publication.executionTargetKey}
						onClick={() => {
							if (choice?.publication.executionTargetKey)
								setDefaultScope({
									planId: choice.plan.id,
									planLabel: choice.planLabel,
									target: {
										environment: choice.publication.environment,
										executionTargetKey: choice.publication.executionTargetKey,
									},
								});
						}}
					>
						同步默认加工任务
					</Button>
					<Button
						disabled={busy}
						onClick={() => {
							setDepartmentRefreshKey((key) => key + 1);
							void onDeployed();
						}}
					>
						刷新
					</Button>
				</div>
				{choice ? (
					<div style={{ marginTop: 12 }}>
						<Select
							mode="multiple"
							aria-label="选择本次执行的模型"
							optionFilterProp="label"
							value={releaseIds}
							disabled={busy}
							placeholder="请选择本次需要计算的模型"
							style={{ width: "100%" }}
							maxTagCount="responsive"
							onChange={(values: string[]) => {
								if (values.length > 100) {
									setFailure("每个任务最多选择100个模型。");
									return;
								}
								setReleaseIds(values);
								setDeploymentId("");
							}}
							options={choice.publication.entries.map((entry) => ({
								value: entry.releaseId,
								label: `${entry.name} · 模型 r${entry.modelRevision}`,
							}))}
						/>
						<p>只执行所选模型。需要重算上游时，请将对应模型一并选入本次范围。</p>
					</div>
				) : null}
				{notice ? <Alert type="success" showIcon message={notice} /> : null}
				{failure ? <Alert type="error" showIcon message={failure} /> : null}
				<Modal
					open={confirming && !!choice}
					title="确认部署范围"
					okText="确认部署"
					cancelText="取消"
					confirmLoading={busy}
					onOk={() => void deploy()}
					onCancel={() => !busy && setConfirming(false)}
				>
					<p>{choice?.label}</p>
					<ul>
						{selectedEntries.map((entry) => (
							<li key={entry.releaseId}>
								{entry.name} · 模型 r{entry.modelRevision}
							</li>
						))}
					</ul>
					<p>本次部署保存独立任务版本，默认暂停、仅支持手动运行。已有任务保留原来的模型与调度配置。</p>
				</Modal>
				{defaultScope ? (
					<PlanningDefaultSyncDialog
						planId={defaultScope.planId}
						planName={defaultScope.planLabel}
						target={defaultScope.target}
						onClose={() => setDefaultScope(undefined)}
						onSynced={(result) => {
							setDefaultScope(undefined);
							setNotice(`默认加工任务 r${result.jobRevision} 的范围已保存，可在下方查看任务状态。`);
							void onDeployed().catch((error) => {
								setFailure(
									normalizeModelingRequestFailure(error, "默认任务范围已保存，列表刷新失败，请点击刷新。").message,
								);
							});
						}}
					/>
				) : null}
			</div>
		</section>
	);
}
