import { Alert, Button, Checkbox, Modal, Space, Spin } from "antd";
import { useEffect, useRef, useState } from "react";
import {
	getPlanningDefaultPreview,
	type PlanningDefaultModel,
	type PlanningDefaultPreview,
	type PlanningDefaultTarget,
	syncPlanningDefault,
} from "@/api/planExecutionDefaultApi";
import type { PlanExecutionDeployment } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { CompactTable } from "@/components/table";
import { normalizeModelingRequestFailure } from "@/pages/data-modeling/prototype/services/planningProjectionService";

export function PlanningDefaultSyncDialog({
	planId,
	planName,
	target,
	requiredModels,
	zIndex,
	onClose,
	onSynced,
}: {
	planId: string;
	planName: string;
	target: PlanningDefaultTarget;
	requiredModels?: Pick<ModelSpecView, "id" | "name">[];
	zIndex?: number;
	onClose: () => void;
	onSynced: (result: PlanExecutionDeployment) => void;
}) {
	const [preview, setPreview] = useState<PlanningDefaultPreview>();
	const [attempt, setAttempt] = useState(0);
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [selectedBinding, setSelectedBinding] = useState("");
	const [changeConfirmed, setChangeConfirmed] = useState(false);
	const deploymentId = useRef<string>();
	useEffect(() => {
		let active = true;
		void getPlanningDefaultPreview(planId, target)
			.then(
				(result) => {
					if (active) {
						setPreview(result);
						setChangeConfirmed(false);
					}
				},
				(error: unknown) => {
					if (active) setFailure(normalizeModelingRequestFailure(error, "读取默认任务范围失败。").message);
				},
			)
			.finally(() => {
				if (active) setLoading(false);
			});
		return () => {
			active = false;
		};
	}, [planId, target, attempt]);
	const chosen = preview?.eligibleExistingBindings.find(({ bindingId }) => bindingId === selectedBinding);
	const existingDefault = preview?.eligibleExistingBindings.find((binding) => binding.defaultBinding);
	const bindingId = preview?.bindingId ?? chosen?.bindingId;
	const bindingVersion = preview?.bindingVersion ?? chosen?.bindingVersion;
	const previousRoles = new Set(preview?.removedModels?.map(item => item.modelSpecId));
	const changedRoles = (preview?.models ?? []).filter(item => previousRoles.has(item.modelSpecId));
	const memberIds = new Set(preview?.models.map(item => item.modelSpecId));
	const missingModels = requiredModels?.filter(model => !memberIds.has(model.id)) ?? [];
	const removedModels = (preview?.removedModels ?? []).filter(item => !memberIds.has(item.modelSpecId));
	const renamedModels = (preview?.models ?? []).filter((item) => Boolean(item.previousTargetIdentifier));
	const needsScopeChangeConfirmation = removedModels.length > 0 || renamedModels.length > 0 || changedRoles.length > 0;
	const canSync = Boolean(preview?.canSync && preview.models.length && !missingModels.length && (!bindingId || bindingVersion != null));
	const confirmDisabled = loading || !canSync || (needsScopeChangeConfirmation && !changeConfirmed);
	const reload = () => {
		deploymentId.current = undefined;
		setFailure("");
		setPreview(undefined);
		setSelectedBinding("");
		setChangeConfirmed(false);
		setLoading(true);
		setAttempt((value) => value + 1);
	};
	const sync = async () => {
		if (!preview || !canSync || (needsScopeChangeConfirmation && !changeConfirmed)) return;
		setBusy(true);
		setFailure("");
		deploymentId.current ??= crypto.randomUUID();
		let result: PlanExecutionDeployment;
		try {
			result = await syncPlanningDefault(planId, {
				...target,
				previewChecksum: preview.previewChecksum,
				deploymentId: deploymentId.current,
				...(bindingId ? { bindingId, expectedBindingVersion: bindingVersion ?? undefined } : {}),
			});
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "同步默认任务失败。").message);
			return;
		} finally {
			setBusy(false);
		}
		onSynced(result);
	};
	return (
		<Modal
			open
			title="同步默认加工任务"
			width={900}
			zIndex={zIndex}
			maskClosable={false}
			onCancel={busy ? undefined : onClose}
			footer={
				<Space wrap>
					<Button disabled={busy || loading} onClick={reload}>
						重新读取范围
					</Button>
					<Button type="primary" loading={busy} disabled={confirmDisabled} onClick={() => void sync()}>
						确认同步
					</Button>
				</Space>
			}
		>
			<p>
				{planName} · {target.environment} · {target.executionTargetKey}
			</p>
			{failure ? <Alert type="error" showIcon message={failure} /> : null}
			<Spin spinning={loading}>
				{preview ? (
					<Space direction="vertical" style={{ width: "100%" }}>
						{preview.bindingId ? (
							<p>
								当前默认加工任务{existingDefault ? ` r${existingDefault.jobRevision}` : ""} · 编号尾号{" "}
								{preview.bindingId.slice(-8)}
							</p>
						) : null}
						{!preview.bindingId && preview.eligibleExistingBindings.length > 0 ? (
							<label style={{ display: "grid", gap: 6 }}>
								默认加工任务
								<select
									disabled={busy}
									value={selectedBinding}
									onChange={(event) => {
										deploymentId.current = undefined;
										setSelectedBinding(event.target.value);
									}}
								>
									<option value="">新建默认加工任务</option>
									{preview.eligibleExistingBindings.map((binding) => (
										<option key={binding.bindingId} value={binding.bindingId}>
											使用任务 r{binding.jobRevision} · {binding.modelCount} 个模型 · 编号尾号{" "}
											{binding.bindingId.slice(-8)}
										</option>
									))}
								</select>
							</label>
						) : null}
						{canSync ? (
							<>
								<p>
									{bindingId
										? "范围调整后，需要在调度计划重新确认定时运行配置。已启动的实例按原范围执行。"
										: "新建默认任务后处于暂停状态，可在调度计划单独启用。"}
								</p>
								{removedModels.length > 0 ? (
									<Alert
										type="warning"
										showIcon
										message={`以下 ${removedModels.length} 个模型已移出可同步模型范围，本次同步将从默认任务移除`}
										description={removedModels
											.map((item) => (item.targetIdentifier ? `${item.name}（${item.targetIdentifier}）` : item.name))
											.join("、")}
									/>
								) : null}
								{changedRoles.length > 0 ? (
									<Alert
										type="warning"
										showIcon
										message="以下模型在任务中的角色将变更"
										description={changedRoles.map(item => item.name + (item.view ? "（写入表 → 业务视图）" : "（业务视图 → 写入表）")).join("、")}
									/>
								) : null}
								{renamedModels.length > 0 ? (
									<Alert
										type="warning"
										showIcon
										message={`以下 ${renamedModels.length} 个模型的产出对象名称已变更`}
										description={renamedModels
											.map((item) => `${item.name}（${item.previousTargetIdentifier} → ${item.targetIdentifier}）`)
											.join("、")}
									/>
								) : null}
								{needsScopeChangeConfirmation ? (
									<Checkbox
										disabled={busy}
										checked={changeConfirmed}
										onChange={(event) => setChangeConfirmed(event.target.checked)}
									>
										确认按以上范围和产出对象变更同步默认加工任务（已启动的实例仍按原范围执行）
									</Checkbox>
								) : null}
							</>
						) : missingModels.length ? (
							<Alert
								type="warning"
								showIcon
								message="当前同步范围缺少所选模型，请核对构建环境与执行目标后重新读取范围。"
								description={missingModels.map(model => model.name).join("、")}
							/>
						) : preview.models.length || preview.blockerReason ? (
							<Alert
								type="warning"
								showIcon
								message={
									preview.blockerReason ||
									(preview.models.length > 100
										? "默认任务最多包含 100 个模型，请在调度计划分开部署所需范围。"
										: "当前范围无法同步，请核对模型构建状态、默认任务和操作权限。")
								}
							/>
						) : null}
						<CompactTable<PlanningDefaultModel>
							rowKey="modelSpecId"
							dataSource={preview.models}
							scroll={{ x: 650 }}
							pagination={preview.models.length > 10 ? { pageSize: 10, showSizeChanger: false } : false}
							locale={{ emptyText: "当前环境与执行目标暂无可同步模型" }}
							columns={[
								{ title: "模型", dataIndex: "name" },
								{ title: "类型", width: 72, render: (_, item) => item.view ? "视图" : "表" },
								{
									title: "设计 / 加工版本",
									render: (_, item) => `V${item.modelRevision} / V${item.implementationRevision}`,
									width: 145,
								},
								{
									title: "产出对象",
									render: (_, item) =>
										item.previousTargetIdentifier
											? `${item.previousTargetIdentifier} → ${item.targetIdentifier}`
											: item.targetIdentifier,
								},
								{
									title: "默认任务范围",
									render: (_, item) =>
										item.previousTargetIdentifier ? "产出对象变更" : item.inCurrentScope ? "已在范围" : "本次纳入",
									width: 130,
								},
							]}
						/>
					</Space>
				) : loading ? (
					<p>正在读取已构建模型和默认任务。</p>
				) : null}
			</Spin>
		</Modal>
	);
}
