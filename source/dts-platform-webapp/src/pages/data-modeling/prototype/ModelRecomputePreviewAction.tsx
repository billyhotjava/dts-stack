import { Alert, Modal, Space } from "antd";
import { useEffect, useState } from "react";
import { Link } from "react-router";
import {
	getModelRecomputePreview,
	type ModelRecomputePreview,
	type ModelRecomputePreviewRow,
} from "@/api/modelRunPlanApi";
import { getPlanExecutionWorkspace, type PlanExecutionBinding } from "@/api/modelSpecApi";
import { CompactTable, type CompactColumns } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { formatDateTime } from "@/utils/format";
import { Button, RequestState, Status } from "./PrototypePrimitives";
import { type ModelingRequestFailure, normalizeModelingRequestFailure } from "./services/planningProjectionService";

const ENVIRONMENT_LABELS: Record<string, string> = { dev: "开发环境", test: "测试环境", prod: "生产环境" };
const RESULT_LABELS = {
	RECOMPUTE_NEEDED: { label: "需要重算", tone: "warning" },
	INPUTS_MATCH: { label: "与上次成功运行输入一致", tone: "success" },
	NEEDS_EVIDENCE: { label: "待核对运行记录", tone: "neutral" },
} satisfies Record<ModelRecomputePreviewRow["status"], { label: string; tone: string }>;

const COLUMNS: CompactColumns<ModelRecomputePreviewRow> = [
	{ title: "模型", dataIndex: "name", width: 180 },
	{
		title: "重算判断",
		dataIndex: "status",
		width: 195,
		filters: Object.entries(RESULT_LABELS).map(([value, { label }]) => ({ text: label, value })),
		onFilter: (value, row) => row.status === value,
		render: (status: ModelRecomputePreviewRow["status"]) => {
			const { label, tone } = RESULT_LABELS[status];
			return <Status tone={tone}>{label}</Status>;
		},
	},
	{ title: "判断依据", dataIndex: "reason" },
	{
		title: "上次成功运行",
		dataIndex: "lastSucceededAt",
		width: 170,
		render: (value: string | null) => (value ? formatDateTime(value) : "—"),
	},
];

function TaskRecomputePreview({
	planId,
	bindingId,
	models,
}: {
	planId: string;
	bindingId: string;
	models: ModelSpecView[];
}) {
	const [preview, setPreview] = useState<ModelRecomputePreview>();
	const [failure, setFailure] = useState<ModelingRequestFailure>();
	const [attempt, setAttempt] = useState(0);
	useEffect(() => {
		let current = true;
		void getModelRecomputePreview(planId, bindingId).then(
			(result) => {
				if (current) setPreview(result);
			},
			(error: unknown) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "重算预览读取失败。"));
			},
		);
		return () => {
			current = false;
		};
	}, [planId, bindingId, attempt]);
	if (failure) {
		return (
			<RequestState
				kind={failure.kind === "permission" ? "permission" : "error"}
				title="无法读取重算预览"
				description={failure.message}
				onRetry={
					failure.kind === "permission"
						? undefined
						: () => {
								setFailure(undefined);
								setAttempt((value) => value + 1);
							}
				}
			/>
		);
	}
	if (!preview) return <RequestState kind="loading" title="正在读取重算预览" />;
	const inTask = new Set(preview.models.map(({ modelSpecId }) => modelSpecId));
	const outsideTask = models.filter(({ id }) => !inTask.has(id));
	return (
		<Space direction="vertical" style={{ width: "100%" }}>
			<p>
				{ENVIRONMENT_LABELS[preview.environment] || preview.environment} · {preview.executionTargetKey}
			</p>
			{outsideTask.length > 0 ? (
				<Alert
					type="warning"
					showIcon
					message={`本次勾选中不在该任务范围的模型（${outsideTask.length}）`}
					description={outsideTask.map(({ name }) => name).join("、")}
				/>
			) : null}
			<CompactTable
				columns={COLUMNS}
				dataSource={preview.models}
				rowKey="modelSpecId"
				scroll={{ x: 780 }}
				pagination={preview.models.length > 10 ? { pageSize: 10, showSizeChanger: false } : false}
				locale={{ emptyText: "该任务没有可预览的模型" }}
			/>
		</Space>
	);
}

function ModelRecomputePreviewDialog({
	planId,
	models,
	onClose,
}: {
	planId: string;
	models: ModelSpecView[];
	onClose: () => void;
}) {
	const [bindings, setBindings] = useState<PlanExecutionBinding[]>();
	const [bindingId, setBindingId] = useState("");
	const [failure, setFailure] = useState<ModelingRequestFailure>();
	const [attempt, setAttempt] = useState(0);
	useEffect(() => {
		let current = true;
		void getPlanExecutionWorkspace(planId).then(
			(workspace) => {
				if (!current) return;
				const deployed = workspace.bindings.filter(
					(binding) =>
						binding.deploymentStatus === "ACTIVE" && binding.desiredDeploymentChecksum === binding.deployedChecksum,
				);
				setBindings(deployed);
				if (deployed.length === 1) setBindingId(deployed[0].id);
			},
			(error: unknown) => {
				if (current) setFailure(normalizeModelingRequestFailure(error, "加工任务读取失败。"));
			},
		);
		return () => {
			current = false;
		};
	}, [planId, attempt]);
	const schedule = `/ops/instances?${new URLSearchParams({ tab: "schedule", planId })}`;
	return (
		<Modal open onCancel={onClose} title="重算预览" width={920} footer={<Link to={schedule}>前往调度计划</Link>}>
			<p>预览按已部署的加工任务核对。</p>
			{failure ? (
				<RequestState
					kind={failure.kind === "permission" ? "permission" : "error"}
					title="无法读取加工任务"
					description={failure.message}
					onRetry={
						failure.kind === "permission"
							? undefined
							: () => {
									setFailure(undefined);
									setAttempt((value) => value + 1);
								}
					}
				/>
			) : !bindings ? (
				<RequestState kind="loading" title="正在读取加工任务" />
			) : bindings.length === 0 ? (
				<RequestState kind="empty" title="该规划暂无已部署的加工任务" description="可前往调度计划部署已构建的模型。" />
			) : (
				<Space direction="vertical" style={{ width: "100%" }}>
					<label style={{ display: "grid", gap: 6 }}>
						加工任务
						<select value={bindingId} onChange={(event) => setBindingId(event.target.value)} style={{ width: "100%" }}>
							{bindings.length > 1 ? <option value="">请选择加工任务</option> : null}
							{bindings.map((binding) => (
								<option key={binding.id} value={binding.id}>
									{ENVIRONMENT_LABELS[binding.environment] || binding.environment} · 任务 r{binding.jobRevision} ·{" "}
									{binding.modelCount} 个模型 · 编号尾号 {binding.id.slice(-8)}
								</option>
							))}
						</select>
					</label>
					{bindingId ? (
						<TaskRecomputePreview key={bindingId} planId={planId} bindingId={bindingId} models={models} />
					) : null}
				</Space>
			)}
		</Modal>
	);
}

export function ModelRecomputePreviewAction({ models, disabled }: { models: ModelSpecView[]; disabled: boolean }) {
	const [selection, setSelection] = useState<{ planId: string; models: ModelSpecView[] }>();
	const planId = models[0]?.planId;
	const canPreview = planId && models.some((model) => model.modelType !== "SOURCE" || model.layer !== "ODS");
	return (
		<>
			<Button
				disabled={disabled || !canPreview}
				onClick={() => {
					if (planId) setSelection({ planId, models });
				}}
			>
				重算预览
			</Button>
			{selection ? <ModelRecomputePreviewDialog {...selection} onClose={() => setSelection(undefined)} /> : null}
		</>
	);
}
