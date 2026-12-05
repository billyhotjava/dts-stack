import { Alert, Button, Card, Descriptions, Input, Modal, message, Space, Tabs, Tag, Typography } from "antd";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { sha256Hex } from "@/utils/sha256";
import { getGovernanceControlPolicy } from "@/api/governanceControlPolicyApi";
import {
	applyClassificationMigrationBatch,
	approveCatalogLifecycleAction,
	type ClassificationFactView,
	type ClassificationMigrationItem,
	type ClassificationMigrationReconciliation,
	type ClassificationMigrationRun,
	type ClassificationWriteFreeze,
	createClassificationMigrationDryRun,
	freezeLegacyClassificationWrites,
	type GovernanceIssueView,
	getClassificationMigrationRun,
	type LifecycleActionView,
	listClassificationMigrationItems,
	listClassificationWriteFreezes,
	pauseClassificationMigration,
	reconcileClassificationMigration,
	rejectCatalogLifecycleAction,
	resumeClassificationMigration,
	retryCatalogLifecycleDestruction,
	submitCatalogLifecycleAction,
} from "@/api/platformApi";
import { actionColumn, CompactTable } from "@/components/table";
import { useRouter } from "@/routes/hooks";
import { governanceEventLabel, migrationDecisionLabel, qualityLabel, statusLabel } from "@/utils/customerDisplayLabels";
import type { AssetRow } from "./assetPageShared";
import { classificationText, formatTime } from "./assetPageShared";
import { useAssetLifecycleWorkspace } from "./useAssetLifecycleWorkspace";

type Props = {
	open: boolean;
	asset: AssetRow | null;
	classificationFact?: ClassificationFactView;
	onClose: () => void;
	onChanged?: () => void;
};

const ACTION_LABELS: Record<string, string> = {
	ARCHIVE: "申请归档",
	TRASH: "申请临时销毁",
	RESTORE: "申请恢复",
	PERMANENT_DESTROY: "申请永久销毁",
};

const LIFECYCLE_LABELS: Record<string, string> = {
	IN_USE: "在用",
	SHARED: "共享",
	ARCHIVED: "归档",
	TRASH: "回收站",
	DESTROYED: "永久销毁",
};

const LIFECYCLE_STAGE_LABELS: Record<string, string> = {
	CREATE: "创建",
	STORAGE: "存储",
	USE: "使用",
	SHARE: "共享",
	ARCHIVE: "归档",
	DESTROY: "销毁",
};

const LIFECYCLE_STAGE_ORDER = ["CREATE", "STORAGE", "USE", "SHARE", "ARCHIVE", "DESTROY"];

const LIFECYCLE_STATUS_LABELS: Record<string, string> = {
	NOT_STARTED: "未开始",
	REGISTERED: "已登记",
	ACTIVE: "在用",
	INACTIVE: "未启用",
	PENDING: "待审批",
	SECOND_APPROVAL_PENDING: "待第二人审批",
	APPROVED: "已批准",
	REJECTED: "已驳回",
	EXECUTED: "已执行",
	ARCHIVED: "已归档",
	TRASHED: "回收站",
	RESTORED: "已恢复",
	DESTRUCTION_CANDIDATE: "待永久销毁",
	DESTROYED: "已永久销毁",
	FAILED: "执行失败",
	EXPIRED: "已过期",
};

const lifecycleStatusText = (status?: string | null) => {
	const normalized = String(status || "NOT_STARTED").toUpperCase();
	return LIFECYCLE_STATUS_LABELS[normalized] || statusLabel(normalized);
};

const lifecycleStatusColor = (status?: string | null) => {
	const normalized = String(status || "").toUpperCase();
	if (!normalized || normalized === "NOT_STARTED") return "default";
	if (normalized.includes("FAIL") || normalized.includes("BLOCK")) return "red";
	if (normalized.includes("PENDING") || normalized.includes("REQUEST")) return "gold";
	if (normalized.includes("DESTROY")) return "purple";
	return "green";
};

const digestPayload = (value: string) => sha256Hex(value);

const promptReason = (title: string, relaxed: boolean, warning?: string, irreversible = false) =>
	new Promise<string>((resolve, reject) => {
		let reason = "";
		Modal.confirm({
			title,
			width: 560,
			okText: relaxed ? (irreversible ? "确认永久销毁" : "确认并执行") : "提交审批",
			cancelText: "取消",
			okButtonProps: warning ? { danger: true } : undefined,
			content: (
				<div className="space-y-3 pt-2">
					{warning ? <Alert type="warning" showIcon message={warning} /> : null}
					<Input.TextArea
						rows={4}
						maxLength={500}
						showCount
						placeholder={relaxed ? "操作说明（可选）" : "请填写业务原因和影响范围"}
						onChange={(event) => {
							reason = event.target.value.trim();
						}}
					/>
				</div>
			),
			onOk: () => {
				if (!relaxed && reason.length < 5) {
					message.error("审批原因至少填写 5 个字符");
					return Promise.reject();
				}
				resolve(reason);
			},
			onCancel: () => reject(new Error("cancelled")),
		});
	});

export function AssetLifecycleWorkbenchDrawer({ open, asset, classificationFact, onClose, onChanged }: Props) {
	const router = useRouter();
	const [migrationRun, setMigrationRun] = useState<ClassificationMigrationRun | null>(null);
	const [migrationItems, setMigrationItems] = useState<ClassificationMigrationItem[]>([]);
	const [reconciliation, setReconciliation] = useState<ClassificationMigrationReconciliation | null>(null);
	const [writeFreezes, setWriteFreezes] = useState<ClassificationWriteFreeze[]>([]);
	const [actingId, setActingId] = useState<string | null>(null);
	const [relaxed, setRelaxed] = useState<boolean | null>(null);
	const [policyError, setPolicyError] = useState(false);
	const [policyReload, setPolicyReload] = useState(0);
	// biome-ignore lint/correctness/useExhaustiveDependencies: policyReload 用于用户重试读取处理策略。
	useEffect(() => {
		if (!open) return;
		let live = true;
		setRelaxed(null);
		setPolicyError(false);
		void getGovernanceControlPolicy()
			.then((policy) => {
				if (live) setRelaxed(policy.relaxed);
			})
			.catch(() => {
				if (live) setPolicyError(true);
			});
		return () => {
			live = false;
		};
	}, [open, policyReload]);
	const actionLabel = (action: string) => {
		if (!relaxed) return ACTION_LABELS[action] || action;
		return (
			(
				{ ARCHIVE: "归档", TRASH: "移入回收站", RESTORE: "恢复", PERMANENT_DESTROY: "永久销毁" } as Record<
					string,
					string
				>
			)[action] || action
		);
	};

	const datasetId = asset?.legacyDatasetId || (asset?.metadataSource === "dts-catalog" ? asset.id : undefined);
	const subjectKey = asset?.assetKey;
	const { workspace, metrics, issues, loading, load, activeTab, setActiveTab } = useAssetLifecycleWorkspace(
		open,
		datasetId,
		subjectKey,
	);
	const fact = workspace?.classification || classificationFact;
	const lifecycle = workspace?.lifecycle;
	const lifecycleStages = lifecycle ? lifecycle.stages || [] : [];
	const lifecycleEvents = lifecycle ? lifecycle.events || [] : [];
	const destructionProofs = lifecycle ? lifecycle.destructionProofs || [] : [];
	const lifecycleStageMap = new Map(lifecycleStages.map((stage) => [String(stage.stage).toUpperCase(), stage]));

	const refreshMigration = useCallback(async (runId: string) => {
		const [runResult, itemsResult, reconciliationResult, freezesResult] = await Promise.allSettled([
			getClassificationMigrationRun(runId),
			listClassificationMigrationItems(runId, { limit: 200 }),
			reconcileClassificationMigration(runId),
			listClassificationWriteFreezes(),
		]);
		setMigrationRun(runResult.status === "fulfilled" ? runResult.value : null);
		setMigrationItems(itemsResult.status === "fulfilled" && Array.isArray(itemsResult.value) ? itemsResult.value : []);
		setReconciliation(reconciliationResult.status === "fulfilled" ? reconciliationResult.value : null);
		setWriteFreezes(
			freezesResult.status === "fulfilled" && Array.isArray(freezesResult.value) ? freezesResult.value : [],
		);
	}, []);

	useEffect(() => {
		if (!open || activeTab !== "migration") return;
		const runId = window.localStorage.getItem("catalog.classification.migration.run");
		if (runId) void refreshMigration(runId);
	}, [open, activeTab, refreshMigration]);

	const availableActions = useMemo(() => {
		if (!workspace?.lifecycle || !fact?.sealed || !datasetId) return [];
		const lifecycleStatus = String(workspace.lifecycle.lifecycleStatus || "").toUpperCase();
		const trashStatus = String(workspace.lifecycle.trash?.status || "").toUpperCase();
		const actions: string[] = [];
		if (lifecycleStatus !== "ARCHIVED" && (!trashStatus || trashStatus === "RESTORED")) actions.push("ARCHIVE");
		if (!trashStatus || trashStatus === "RESTORED") actions.push("TRASH");
		if (["TRASHED", "DESTRUCTION_CANDIDATE", "RESTORE_REQUESTED"].includes(trashStatus)) {
			actions.push("RESTORE");
		}
		if (trashStatus === "DESTRUCTION_CANDIDATE") actions.push("PERMANENT_DESTROY");
		return actions;
	}, [datasetId, fact?.sealed, workspace?.lifecycle]);

	const submitAction = async (actionType: string) => {
		if (relaxed === null) return;
		if (!datasetId || !fact?.snapshotId || fact.snapshotVersion == null) {
			message.error("当前资产缺少可验证的密级快照，不能执行生命周期操作");
			return;
		}
		try {
			const reason = await promptReason(
				actionLabel(actionType),
				relaxed,
				actionType === "PERMANENT_DESTROY"
					? relaxed
						? "永久销毁不可恢复，仅处理 DTS 管理副本；确认后立即执行，请核对所选资产。"
						: "永久销毁不可恢复，且只删除 DTS 管理副本；必须经过不同人员双重审批。"
					: undefined,
				actionType === "PERMANENT_DESTROY",
			);
			setActingId(actionType);
			const payloadChecksum = await digestPayload(
				JSON.stringify({
					datasetId,
					actionType,
					sealId: fact.snapshotId,
					sealVersion: fact.snapshotVersion,
					reason,
				}),
			);
			const result = await submitCatalogLifecycleAction({
				datasetId,
				actionType,
				payloadChecksum,
				sealId: fact.snapshotId,
				sealVersion: fact.snapshotVersion,
				reason,
				retentionDays: actionType === "TRASH" ? 30 : undefined,
			});
			if (result.status === "FAILED") message.error(result.errorMessage || "生命周期操作未完成，请查看处理记录");
			else message.success(result.status === "EXECUTED" ? "生命周期操作已执行" : "生命周期申请已提交");
		} catch (error) {
			if (error instanceof Error && error.message === "cancelled") return;
			message.error(error instanceof Error ? error.message : "生命周期申请提交失败");
			return;
		} finally {
			setActingId(null);
		}
		await load();
		onChanged?.();
	};

	const decide = async (action: LifecycleActionView, decision: "approve" | "reject") => {
		if (relaxed === null || (decision === "approve" && ["CREATE", "STORE"].includes(action.actionType))) return;
		try {
			const irreversible = decision === "approve" && action.actionType === "PERMANENT_DESTROY";
			const notes = await promptReason(
				decision === "approve"
					? relaxed
						? "确认执行生命周期操作"
						: "批准生命周期申请"
					: relaxed
						? "拒绝执行待处理操作"
						: "驳回生命周期申请",
				relaxed,
				irreversible ? "永久销毁不可恢复，仅处理 DTS 管理副本；请核对所选资产后确认。" : undefined,
				irreversible,
			);
			setActingId(action.id);
			if (decision === "approve") {
				const result = await approveCatalogLifecycleAction(action.id, notes);
				if (!result.action) throw new Error("生命周期处理结果缺失，请刷新确认");
				if (result.action.status === "FAILED")
					message.error(result.action.errorMessage || "生命周期操作未完成，请查看处理记录");
				else message.success(result.action.status === "EXECUTED" ? "生命周期操作已执行" : "审批已提交");
			} else {
				await rejectCatalogLifecycleAction(action.id, notes);
				message.success(relaxed ? "已拒绝执行" : "申请已驳回");
			}
		} catch (error) {
			if (error instanceof Error && error.message === "cancelled") return;
			message.error(error instanceof Error ? error.message : "审批操作失败");
			return;
		} finally {
			setActingId(null);
		}
		await load();
		onChanged?.();
	};

	const retryDestruction = async (action: LifecycleActionView) => {
		if (relaxed === null || !window.confirm("永久销毁不可恢复，仅处理 DTS 管理副本。确定重试当前资产的永久销毁吗？"))
			return;
		setActingId(action.id);
		try {
			const result = await retryCatalogLifecycleDestruction(action.id);
			if (result.status === "FAILED") message.error(result.errorMessage || "永久销毁未完成，请查看处理记录");
			else message.success(result.status === "EXECUTED" ? "永久销毁已完成" : "永久销毁重试已提交");
		} catch (error) {
			message.error(error instanceof Error ? error.message : "重试失败");
			return;
		} finally {
			setActingId(null);
		}
		await load();
		onChanged?.();
	};

	const startMigrationDryRun = async () => {
		setActingId("migration-dry-run");
		try {
			const run = await createClassificationMigrationDryRun({
				idempotencyKey: `sprint72-${Date.now()}`,
				batchSize: 200,
			});
			window.localStorage.setItem("catalog.classification.migration.run", run.id);
			await refreshMigration(run.id);
			message.success("存量密级 dry-run 已生成；尚未写入密级事实");
		} catch (error) {
			message.error(error instanceof Error ? error.message : "dry-run 失败");
		} finally {
			setActingId(null);
		}
	};

	const operateMigration = async (operation: "apply" | "pause" | "resume" | "reconcile" | "freeze") => {
		if (!migrationRun?.id) return;
		setActingId(`migration-${operation}`);
		try {
			if (operation === "apply") {
				await applyClassificationMigrationBatch(migrationRun.id, migrationRun.batchSize || 200);
			} else if (operation === "pause") {
				await pauseClassificationMigration(migrationRun.id);
			} else if (operation === "resume") {
				await resumeClassificationMigration(migrationRun.id);
			} else if (operation === "reconcile") {
				await reconcileClassificationMigration(migrationRun.id);
			} else {
				await freezeLegacyClassificationWrites(migrationRun.id, {
					reason: "Sprint-72 双读对账通过，旧字段仅允许保持或升高密级",
				});
			}
			await refreshMigration(migrationRun.id);
			message.success("迁移控制状态已更新");
		} catch (error) {
			message.error(error instanceof Error ? error.message : "迁移操作失败");
		} finally {
			setActingId(null);
		}
	};

	const panelRef = useRef<HTMLDivElement | null>(null);
	useEffect(() => {
		if (open && typeof panelRef.current?.scrollIntoView === "function") {
			panelRef.current.scrollIntoView({ behavior: "smooth", block: "nearest" });
		}
	}, [open, asset?.id]);

	if (!open) return null;

	return (
		<div ref={panelRef} data-testid="asset-lifecycle-workbench-panel">
			<Card
				title={`${asset?.name || "资产"} · 密级与生命周期工作台`}
				loading={loading}
				extra={
					<Button size="small" onClick={onClose}>
						收起工作台
					</Button>
				}
			>
			{lifecycle ? (
				<div className="mb-4 rounded-lg border border-slate-200 bg-slate-50 p-3">
					<div className="mb-3 flex flex-wrap items-center justify-between gap-2">
						<div>
							<div className="font-semibold text-slate-900">生命周期时间轴</div>
						</div>
						<Space size={6}>
							<Tag color={lifecycle.enabled === false ? "default" : "green"}>
								{lifecycle.enabled === false ? "已停用" : "已启用"}
							</Tag>
							<Tag color="orange">{classificationText(lifecycle.effectiveLevel)}</Tag>
						</Space>
					</div>
					<div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
						{LIFECYCLE_STAGE_ORDER.map((stageCode) => {
							const stage = lifecycleStageMap.get(stageCode);
							return (
								<div key={stageCode} className="min-w-0 rounded border border-slate-200 bg-white px-3 py-2">
									<div className="flex items-center justify-between gap-2">
										<span className="font-medium text-slate-900">{LIFECYCLE_STAGE_LABELS[stageCode]}</span>
										<Tag color={lifecycleStatusColor(stage?.status)}>{lifecycleStatusText(stage?.status)}</Tag>
									</div>
									<div className="mt-2 truncate text-xs text-slate-500" title={stage?.actor || ""}>
										{stage?.actor ? `操作人：${stage.actor}` : "暂无操作人"}
									</div>
									<div className="mt-1 text-xs text-slate-500">{formatTime(stage?.occurredAt)}</div>
								</div>
							);
						})}
					</div>
				</div>
			) : null}
			{policyError ? (
				<Alert
					type="error"
					showIcon
					message="生命周期处理策略读取失败，暂不能提交操作"
					action={<Button onClick={() => setPolicyReload((value) => value + 1)}>重试</Button>}
				/>
			) : null}
			<Tabs
				activeKey={activeTab}
				onChange={setActiveTab}
				items={[
					{
						key: "classification",
						label: "密级事实",
						children: fact ? (
							<div className="space-y-4">
								{fact.sealed ? null : (
									<Alert type="error" showIcon message="密级尚未封存，资产消费与生命周期动作应被阻断" />
								)}
								<Descriptions bordered size="small" column={2}>
									<Descriptions.Item label="来源声明">{classificationText(fact.declaredLevel)}</Descriptions.Item>
									<Descriptions.Item label="识别结果">{classificationText(fact.detectedLevel)}</Descriptions.Item>
									<Descriptions.Item label="人工下限">{classificationText(fact.manualFloor)}</Descriptions.Item>
									<Descriptions.Item label="有效密级">
										<Tag color={fact.effectiveLevel ? "orange" : "red"}>{classificationText(fact.effectiveLevel)}</Tag>
									</Descriptions.Item>
									<Descriptions.Item label="最高来源类型">
										{fact.highestSourceType || fact.originType
											? qualityLabel(fact.highestSourceType || fact.originType, "其他来源")
											: "-"}
									</Descriptions.Item>
									<Descriptions.Item label="传播状态">
										<Tag color={fact.propagationStatus === "PROPAGATED" ? "green" : "orange"}>
											{statusLabel(fact.propagationStatus, "-")}
										</Tag>
									</Descriptions.Item>
									<Descriptions.Item label="快照版本">v{fact.snapshotVersion ?? 0}</Descriptions.Item>
									<Descriptions.Item label="封存时间">{formatTime(fact.sealedAt)}</Descriptions.Item>
								</Descriptions>
								<div className="grid gap-3 md:grid-cols-3">
									<div className="rounded border border-slate-200 p-3">
										<div className="text-xs text-slate-500">上游资产</div>
										<div className="mt-1 text-lg font-semibold">
											{workspace?.classificationImpact?.upstreamDatasetIds?.length ?? 0}
										</div>
									</div>
									<div className="rounded border border-slate-200 p-3">
										<div className="text-xs text-slate-500">受影响下游</div>
										<div className="mt-1 text-lg font-semibold">
											{workspace?.classificationImpact?.downstreamDatasetIds?.length ?? 0}
										</div>
									</div>
									<div className="rounded border border-slate-200 p-3">
										<div className="text-xs text-slate-500">传播阻断</div>
										<div className="mt-1 text-lg font-semibold">
											{workspace?.classificationImpact?.blockers?.length ?? 0}
										</div>
									</div>
								</div>
								<CompactTable
									pagination={false}
									rowKey={(row, index) => `${row.snapshotVersion || 0}-${index}`}
									dataSource={fact.events || []}
									columns={[
										{ title: "时间", dataIndex: "occurredAt", render: formatTime },
										{
											title: "事件",
											dataIndex: "eventType",
											render: (value) => governanceEventLabel(value),
										},
										{ title: "候选密级", dataIndex: "candidateLevel", render: classificationText },
										{ title: "结果密级", dataIndex: "resultingLevel", render: classificationText },
										{
											title: "来源类型",
											dataIndex: "triggerType",
											render: (value) => qualityLabel(value, "其他来源"),
										},
										{ title: "版本", dataIndex: "snapshotVersion", render: (value) => `v${value ?? 0}` },
									]}
								/>
							</div>
						) : (
							<Alert type="info" showIcon message="当前资产尚无规范资产键，无法读取密级事实" />
						),
					},
					{
						key: "lifecycle",
						label: relaxed ? "处理记录与回收站" : "审批与回收站",
						children:
							datasetId && workspace?.lifecycle ? (
								<div className="space-y-4">
									<Descriptions bordered size="small" column={2}>
										<Descriptions.Item label="生命周期状态">
											{lifecycleStatusText(workspace.lifecycle.lifecycleStatus)}
										</Descriptions.Item>
										<Descriptions.Item label="当前密级">
											{classificationText(workspace.lifecycle.effectiveLevel)}
										</Descriptions.Item>
										<Descriptions.Item label="回收站状态">
											{workspace.lifecycle.trash?.status
												? lifecycleStatusText(workspace.lifecycle.trash.status)
												: "未进入回收站"}
										</Descriptions.Item>
										<Descriptions.Item label="保留至">
											{formatTime(workspace.lifecycle.trash?.retainUntil)}
										</Descriptions.Item>
									</Descriptions>
									<Space wrap>
										{availableActions.map((actionType) => (
											<Button
												key={actionType}
												danger={actionType === "PERMANENT_DESTROY"}
												loading={actingId === actionType}
												disabled={relaxed === null}
												onClick={() => void submitAction(actionType)}
											>
												{actionLabel(actionType)}
											</Button>
										))}
									</Space>
									<CompactTable<LifecycleActionView>
										rowKey="id"
										pagination={{ pageSize: 10 }}
										dataSource={workspace.actions || []}
										columns={[
											{
												title: "动作",
												dataIndex: "actionType",
												render: (value) => actionLabel(value) || governanceEventLabel(value, "治理操作"),
											},
											{
												title: "状态",
												dataIndex: "status",
												render: (value) => (
													<Tag>
														{relaxed && ["PENDING", "SECOND_APPROVAL_PENDING"].includes(value)
															? "待确认执行"
															: lifecycleStatusText(value)}
													</Tag>
												),
											},
											{ title: relaxed ? "发起人" : "申请人", dataIndex: "requester" },
											{
												title: "确认与执行记录",
												render: (_, row) => (
													<Space direction="vertical" size={0}>
														{row.firstApprovedBy ? (
															<span>
																{row.evidence?.approvalPolicy === "SELF_CONFIRMATION" ? "确认人" : "首次审批人"}：
																{row.firstApprovedBy}
															</span>
														) : null}
														{row.secondApprovedBy ? <span>第二审批人：{row.secondApprovedBy}</span> : null}
														{row.evidence?.confirmationActor &&
														row.evidence.confirmationActor !== row.firstApprovedBy ? (
															<span>本次确认人：{String(row.evidence.confirmationActor)}</span>
														) : null}
														{row.executedBy ? <span>执行人：{row.executedBy}</span> : null}
													</Space>
												),
											},
											{ title: "密级", dataIndex: "effectiveLevel", render: classificationText },
											{ title: "申请时间", dataIndex: "createdAt", render: formatTime },
											actionColumn<LifecycleActionView>(
												(row) => {
													const pending = ["PENDING", "SECOND_APPROVAL_PENDING"].includes(row.status);
													return [
														{
															key: "approve",
															label: relaxed ? "确认执行" : "批准",
															hidden: !pending || ["CREATE", "STORE"].includes(row.actionType),
															disabled: relaxed === null,
															loading: actingId === row.id,
															onClick: () => void decide(row, "approve"),
														},
														{
															key: "reject",
															label: relaxed ? "拒绝执行" : "驳回",
															hidden: !pending,
															disabled: relaxed === null,
															onClick: () => void decide(row, "reject"),
														},
														{
															key: "retry",
															label: "重试",
															danger: true,
															disabled: relaxed === null,
															hidden: !(row.actionType === "PERMANENT_DESTROY" && row.status === "FAILED"),
															onClick: () => void retryDestruction(row),
														},
													];
												},
												{ maxActions: 2, fixed: false },
											),
										]}
									/>
									<div>
										<div className="mb-2 font-semibold text-slate-900">生命周期事件</div>
										<CompactTable
											rowKey="eventId"
											pagination={{ pageSize: 10 }}
											dataSource={lifecycleEvents}
											columns={[
												{
													title: "阶段",
													dataIndex: "stage",
													render: (value) => LIFECYCLE_STAGE_LABELS[value] || "其他阶段",
												},
												{
													title: "事件",
													dataIndex: "eventType",
													render: (value) => governanceEventLabel(value),
												},
												{
													title: "状态",
													dataIndex: "status",
													render: (value) => (
														<Tag color={lifecycleStatusColor(value)}>{lifecycleStatusText(value)}</Tag>
													),
												},
												{ title: "密级", dataIndex: "effectiveLevel", render: classificationText },
												{ title: "操作人", dataIndex: "actor", render: (value) => value || "-" },
												{
													title: "来源",
													dataIndex: "requestSource",
													render: (value) => (value ? qualityLabel(value, "其他来源") : "-"),
												},
												{ title: "时间", dataIndex: "occurredAt", render: formatTime },
											]}
										/>
									</div>
									{destructionProofs.length > 0 ? (
										<div>
											<Alert
												className="mb-2"
												type="success"
												showIcon
												message={`已保留 ${destructionProofs.length} 份不可变销毁证明`}
											/>
											<CompactTable
												rowKey="id"
												pagination={false}
												dataSource={destructionProofs}
												expandable={{
													expandedRowRender: (proof) => (
														<div>
															<div className="mb-1 text-xs font-medium text-slate-700">销毁对象摘要</div>
															<pre className="max-h-48 overflow-auto whitespace-pre-wrap break-all rounded bg-slate-950 p-3 text-xs text-slate-100">
																{JSON.stringify(proof.objectManifest || {}, null, 2)}
															</pre>
														</div>
													),
												}}
												columns={[
													{ title: "尝试", dataIndex: "attemptNo", width: 70 },
													{ title: "适配器", dataIndex: "adapterCode", width: 130 },
													{
														title: "结果",
														dataIndex: "resultStatus",
														width: 110,
														render: (value) => (
															<Tag color={value === "SUCCEEDED" ? "green" : "red"}>{statusLabel(value, "-")}</Tag>
														),
													},
													{
														title: "第一审批人",
														dataIndex: "firstApprovedBy",
														width: 130,
														render: (value) => value || "-",
													},
													{
														title: "第二审批人",
														dataIndex: "secondApprovedBy",
														width: 130,
														render: (value) => value || "-",
													},
													{ title: "执行人", dataIndex: "executedBy", width: 120, render: (value) => value || "-" },
													{
														title: "外部源未触碰",
														dataIndex: "externalSourceTouched",
														width: 130,
														render: (value) => <Tag color={value ? "red" : "green"}>{value ? "否" : "是"}</Tag>,
													},
													{
														title: "证明校验和",
														dataIndex: "manifestChecksum",
														width: 210,
														render: (value) =>
															value ? (
																<Typography.Text copyable={{ text: String(value) }} className="font-mono text-xs">
																	{String(value).slice(0, 18)}…
																</Typography.Text>
															) : (
																"-"
															),
													},
													{ title: "执行时间", dataIndex: "executedAt", width: 170, render: formatTime },
												]}
											/>
										</div>
									) : null}
								</div>
							) : (
								<Alert type="info" showIcon message="当前资产尚未映射到 DTS 生命周期主体" />
							),
					},
					{
						key: "metrics",
						label: "生命周期监控",
						children: metrics ? (
							<div className="space-y-4">
								<CompactTable
									pagination={false}
									rowKey={(row) => `${row.lifecycleBucket}-${row.effectiveLevel}`}
									dataSource={metrics.current || []}
									columns={[
										{
											title: "阶段",
											dataIndex: "lifecycleBucket",
											render: (value) => LIFECYCLE_LABELS[value] || "其他阶段",
										},
										{ title: "密级", dataIndex: "effectiveLevel", render: classificationText },
										{ title: "资产数量", dataIndex: "assetCount" },
										{
											title: "已知字节数",
											dataIndex: "knownBytes",
											render: (value) => (value == null ? "未知" : Number(value).toLocaleString()),
										},
										{
											title: "已知行数",
											dataIndex: "knownRows",
											render: (value) => (value == null ? "未知" : Number(value).toLocaleString()),
										},
										{ title: "数据量未知资产", dataIndex: "unknownVolumeCount" },
									]}
								/>
								<CompactTable
									pagination={{ pageSize: 10 }}
									rowKey={(row, index) => `${row.day}-${row.stage}-${row.status}-${index}`}
									dataSource={metrics.trends || []}
									columns={[
										{ title: "日期", dataIndex: "day", render: formatTime },
										{
											title: "阶段",
											dataIndex: "stage",
											render: (value) => LIFECYCLE_STAGE_LABELS[value] || "其他阶段",
										},
										{
											title: "状态",
											dataIndex: "status",
											render: (value) => lifecycleStatusText(value),
										},
										{ title: "密级", dataIndex: "effectiveLevel", render: classificationText },
										{ title: "事件数", dataIndex: "eventCount" },
									]}
								/>
							</div>
						) : (
							<Alert type="info" showIcon message="当前账号无生命周期专项统计权限或统计尚未生成" />
						),
					},
					{
						key: "migration",
						label: "存量迁移",
						children: (
							<div className="space-y-4">
								<Space wrap>
									<Button
										type="primary"
										loading={actingId === "migration-dry-run"}
										onClick={() => void startMigrationDryRun()}
									>
										新建试跑
									</Button>
									<Button
										disabled={!migrationRun || migrationRun.status === "PAUSED"}
										loading={actingId === "migration-apply"}
										onClick={() => void operateMigration("apply")}
									>
										应用下一批
									</Button>
									<Button
										disabled={migrationRun?.status !== "APPLY_RUNNING"}
										onClick={() => void operateMigration("pause")}
									>
										暂停
									</Button>
									<Button disabled={migrationRun?.status !== "PAUSED"} onClick={() => void operateMigration("resume")}>
										恢复
									</Button>
									<Button disabled={!migrationRun} onClick={() => void operateMigration("reconcile")}>
										双读对账
									</Button>
									<Button
										danger
										disabled={!reconciliation?.readyToFreeze || migrationRun?.status !== "APPLY_COMPLETE"}
										onClick={() => void operateMigration("freeze")}
									>
										冻结旧降密入口
									</Button>
								</Space>
								{migrationRun ? (
									<Descriptions bordered size="small" column={3}>
										<Descriptions.Item label="状态">{statusLabel(migrationRun.status)}</Descriptions.Item>
										<Descriptions.Item label="总记录">{migrationRun.totalItems}</Descriptions.Item>
										<Descriptions.Item label="可自动迁移">{migrationRun.eligibleItems}</Descriptions.Item>
										<Descriptions.Item label="已应用">{migrationRun.appliedItems}</Descriptions.Item>
										<Descriptions.Item label="阻断">{migrationRun.blockedItems}</Descriptions.Item>
										<Descriptions.Item label="双读差异">{reconciliation?.mismatchItems ?? "-"}</Descriptions.Item>
										<Descriptions.Item label="游标">{migrationRun.cursorPosition}</Descriptions.Item>
										<Descriptions.Item label="批次">{migrationRun.batchSize}</Descriptions.Item>
										<Descriptions.Item label="报告校验和">
											<span className="font-mono text-xs">{migrationRun.reportChecksum || "-"}</span>
										</Descriptions.Item>
									</Descriptions>
								) : null}
								<CompactTable<ClassificationMigrationItem>
									rowKey="id"
									pagination={{ pageSize: 10 }}
									dataSource={migrationItems}
									columns={[
										{ title: "来源表", dataIndex: "sourceTable" },
										{ title: "旧密级", dataIndex: "legacyLevel", render: classificationText },
										{ title: "计算密级", dataIndex: "computedEffectiveLevel", render: classificationText },
										{
											title: "决策",
											dataIndex: "decision",
											render: (value) => (
												<Tag color={String(value).startsWith("BLOCKED_") ? "red" : "blue"}>
													{migrationDecisionLabel(value)}
												</Tag>
											),
										},
										{
											title: "应用状态",
											dataIndex: "applyStatus",
											render: (value) => statusLabel(value),
										},
										{ title: "原因", dataIndex: "decisionReason", ellipsis: true },
									]}
								/>
								<CompactTable<ClassificationWriteFreeze>
									pagination={false}
									rowKey="sourceTable"
									dataSource={writeFreezes}
									columns={[
										{ title: "旧写入口", dataIndex: "sourceTable" },
										{
											title: "冻结状态",
											dataIndex: "enabled",
											render: (value) => <Tag color={value ? "green" : "default"}>{value ? "只升不降" : "未冻结"}</Tag>,
										},
										{ title: "冻结人", dataIndex: "frozenBy" },
										{ title: "冻结时间", dataIndex: "frozenAt", render: formatTime },
									]}
								/>
							</div>
						),
					},
					{
						key: "issues",
						label: `治理通知${issues.length ? ` (${issues.length})` : ""}`,
						children: (
							<CompactTable<GovernanceIssueView>
								rowKey={(row, index) => `${row.issueType}-${row.occurredAt}-${index}`}
								pagination={{ pageSize: 10 }}
								dataSource={issues}
								columns={[
									{
										title: "问题类型",
										dataIndex: "issueType",
										render: (value) => governanceEventLabel(value, "治理问题"),
									},
									{
										title: "状态",
										dataIndex: "status",
										render: (value) => <Tag color="orange">{statusLabel(value)}</Tag>,
									},
									{ title: "资产引用", dataIndex: "redactedSubjectRef" },
									{
										title: "责任人/部门",
										render: (_, row) => row.responsibleOwner || row.responsibleDept || "平台治理管理员",
									},
									{ title: "错误摘要", dataIndex: "errorMessage", ellipsis: true },
									{ title: "发生时间", dataIndex: "occurredAt", render: formatTime },
									{
										title: "处理",
										render: (_, row) => (
											<Button size="small" onClick={() => row.repairRoute && router.push(row.repairRoute)}>
												定位修复
											</Button>
										),
									},
								]}
							/>
						),
					},
				]}
			/>
			</Card>
		</div>
	);
}
