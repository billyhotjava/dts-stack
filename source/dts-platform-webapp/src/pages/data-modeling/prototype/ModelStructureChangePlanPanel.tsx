import { useEffect, useRef, useState } from "react";
import { previewModelStructureChanges, type ModelStructureChangePlan } from "@/api/modelStructureChangePlanApi";
import { CompactTable } from "@/components/table";
import { Button } from "./PrototypePrimitives";
import { ModelStructureOwnershipAction } from "./ModelStructureOwnershipAction";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const actions: Record<string, string> = {
	CREATE: "目标不存在，可规划新建",
	ALIGNED: "结构一致，保留现有表",
	REVIEW_OWNERSHIP: "需先核对现有表归属",
	SHADOW_MIGRATION_REQUIRED: "需迁移到新目标，原表保留",
};
const changes: Record<string, string> = {
	RELATION_KIND: "存储形式变化",
	ADD_COLUMN: "新增字段",
	REMOVE_COLUMN: "移除字段",
	CHANGE_TYPE: "字段类型变化",
	REVIEW_NULLABILITY: "核对空值约束",
};
const required: Record<string, string> = {
	DATA_RANGE: "数据范围",
	INPUT_BATCHES: "输入批次",
	RESOURCE_BUDGET: "计算预算",
	VALIDATION_RULES: "数据校验规则",
	WRITER_COORDINATION: "停写与写入协调",
	SWITCH_APPROVAL: "目标切换确认",
};
const phases: Record<string, string> = {
	CREATE_SHADOW_STRUCTURE: "创建新目标结构",
	PLAN_BOUNDED_BACKFILL: "按明确范围补数",
	VERIFY_DATA_AND_KEYS: "核对数据与主键",
	QUIESCE_WRITERS: "暂停原目标写入",
	SWITCH_BOUND_REFERENCES: "切换任务和下游引用",
	KEEP_ORIGINAL_TARGET: "保留原目标供回退",
};

export function ModelStructureChangePlanPanel({
	planId,
	environment,
	target,
	publicationId,
	implementationRevision,
	implementationChecksum,
}: {
	planId: string;
	environment: string;
	target: string;
	publicationId: string;
	implementationRevision: number;
	implementationChecksum: string;
}) {
	const [plan, setPlan] = useState<ModelStructureChangePlan | null>(null);
	const [confirmationId, setConfirmationId] = useState<string | null>(null);
	const [loading, setLoading] = useState(false),
		[failure, setFailure] = useState("");
	const epoch = useRef(0);
	useEffect(() => {
		epoch.current++;
		setPlan(null);
		setFailure("");
		setLoading(false);
		setConfirmationId(null);
		return () => {
			epoch.current++;
		};
	}, [planId, environment, target, publicationId, implementationRevision, implementationChecksum]);
	const requestData = {
		environment,
		executionTargetKey: target,
		selections: [{ publicationId, implementationRevision, implementationChecksum }],
	};
	const preview = async () => {
		const request = ++epoch.current;
		setLoading(true);
		setPlan(null);
		setFailure("");
		try {
			const result = await previewModelStructureChanges(planId, requestData);
			if (request === epoch.current) setPlan(result);
		} catch (error) {
			if (request === epoch.current)
				setFailure(normalizeModelingRequestFailure(error, "结构差异计划读取失败。").message);
		} finally {
			if (request === epoch.current) setLoading(false);
		}
	};
	return (
		<div>
			<Button disabled={loading} onClick={() => void preview()}>
				{loading ? "正在核对结构…" : "预览已发布版本的结构差异"}
			</Button>
			{failure ? <p role="alert">{failure}</p> : null}
			{confirmationId ? <p role="status">归属确认已记录：{confirmationId}。可重新读取各环节状态记录。</p> : null}
			{plan?.entries.map((entry) => (
				<section key={entry.definition.modelSpecId} aria-label="结构差异计划">
					<p>
						{actions[entry.action]} · 目标 {entry.target.databaseName}.{entry.target.schemaName}.
						{entry.target.identifier}
					</p>
					<p>
						设计 r{entry.definition.revision} · 加工 r{entry.implementationRevision} · 结构由数据建模维护
					</p>
					{entry.changes.length ? (
						<CompactTable
							rowKey={(row) => `${row.kind}:${row.field}`}
							dataSource={entry.changes}
							pagination={{ defaultPageSize: 10 }}
							columns={[
								{ title: "变更", dataIndex: "kind", render: (value: string) => changes[value] || "需人工核对" },
								{ title: "字段", dataIndex: "field" },
								{ title: "当前结构", dataIndex: "beforeType", render: (value: string | null) => value ?? "无" },
								{ title: "目标结构", dataIndex: "afterType", render: (value: string | null) => value ?? "无" },
							]}
						/>
					) : null}
					{entry.action === "REVIEW_OWNERSHIP" ? (
						<p role="status">该物理表的身份尚不能与历史结构记录对应，请先核对维护责任。</p>
					) : null}
					{entry.ownershipConfirmationId ? <p>历史归属确认记录：{entry.ownershipConfirmationId}</p> : null}
					{entry.canConfirmOwnership ? (
						<ModelStructureOwnershipAction
							key={`${plan.checksum}:${entry.definition.modelSpecId}`}
							plan={plan}
							entry={entry}
							request={requestData}
							onConfirmed={(id) => {
								setConfirmationId(id);
								void preview();
							}}
						/>
					) : null}
					{entry.retainedJobs.length ? (
						<details>
							<summary>保留的原任务版本（{entry.retainedJobs.length}）</summary>
							<CompactTable
								rowKey="bindingId"
								dataSource={entry.retainedJobs}
								pagination={{ defaultPageSize: 10 }}
								columns={[
									{ title: "任务标识", dataIndex: "bindingId" },
									{ title: "绑定版本", dataIndex: "bindingVersion" },
									{ title: "作业修订", dataIndex: "jobRevision" },
									{
										title: "部署校验值",
										dataIndex: "deployedChecksum",
										render: (value: string | null) => value?.slice(0, 12) ?? "未知",
									},
									{
										title: "暂停事实",
										dataIndex: "paused",
										render: (value: boolean | null) => (value == null ? "未知" : value ? "已暂停" : "未暂停"),
									},
								]}
							/>
						</details>
					) : (
						<p>当前环境未查到关联任务。</p>
					)}
					{entry.migration ? (
						<>
							<p>建议新目标：{entry.migration.proposedShadowIdentifier}。当前操作只生成差异计划。</p>
							<ol>
								{entry.migration.phases.map((phase) => (
									<li key={phase}>{phases[phase] || "待核对步骤"}</li>
								))}
							</ol>
							<p>
								执行前待明确：{entry.migration.requiredInputs.map((item) => required[item] || "待核对条件").join("、")}
								。
							</p>
							<p>原目标与原任务版本保留。部署回退与业务数据恢复分别办理。</p>
						</>
					) : null}
					<p>计划有效至 {new Date(plan.expiresAt).toLocaleString("zh-CN", { hour12: false })}</p>
				</section>
			))}
		</div>
	);
}
