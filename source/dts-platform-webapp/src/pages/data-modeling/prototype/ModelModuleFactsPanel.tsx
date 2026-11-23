import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	getModelFactScopes,
	getModelModuleFacts,
	type ModelFact,
	type ModelFactScope,
	type ModelModuleFacts,
	type ModelRunFact,
} from "@/api/modelModuleFactsApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { Button } from "./PrototypePrimitives";
import { ModelOdsDraftEntry } from "./ModelOdsDraftEntry";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const time = (value?: string | null) => (value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—");
const modeLabel: Record<string, string> = {
	TRIAL: "隔离试算",
	INITIALIZE: "首次装载",
	INCREMENTAL: "增量更新",
	BACKFILL: "范围补数",
};
const rangeLabel = (run: ModelRunFact) =>
	run.outputRange
		? `${run.outputRange.field}：${run.outputRange.fromInclusive} 至 ${run.outputRange.toExclusive}（不含）`
		: run.mode === "INITIALIZE"
			? "首次装载，业务覆盖范围未确认"
			: "业务覆盖范围未知";
const factLabel = (fact: ModelFact<unknown>, empty: string) =>
	fact.referenceStatus === "UNAVAILABLE"
		? "暂时无法读取，请重新读取"
		: fact.referenceStatus === "UNKNOWN"
			? "历史目标身份不完整，需重新核验"
			: fact.value == null
				? empty
				: null;

/** Embedded in the existing build card. Facts remain separate; this panel never enables an operation by inventing readiness. */
export function ModelModuleFactsPanel({
	model,
	models,
	defaultOpen = false,
}: {
	model?: ModelSpecView;
	models?: ModelSpecView[];
	defaultOpen?: boolean;
}) {
	const candidates = useMemo(() => {
		const source = models?.length ? models : model ? [model] : [];
		return [...new Map(source.map((item) => [item.id, item])).values()];
	}, [model, models]);
	const [selectedModelId, setSelectedModelId] = useState<string>(() => candidates[0]?.id ?? "");
	const activeModel = candidates.find((item) => item.id === selectedModelId) ?? candidates[0];
	const activeModelId = activeModel?.id ?? "";
	const activeModelRevision = activeModel?.revision ?? 0;
	const activeModelChecksum = activeModel?.checksum ?? "";

	const [opened, setOpened] = useState(defaultOpen);
	const [scopes, setScopes] = useState<ModelFactScope[] | null>(null);
	const [selected, setSelected] = useState("0");
	const [facts, setFacts] = useState<ModelModuleFacts | null>(null);
	const [loading, setLoading] = useState(false),
		[scopeLoading, setScopeLoading] = useState(false);
	const [failure, setFailure] = useState(""),
		[scopeFailure, setScopeFailure] = useState("");
	const epoch = useRef(0),
		scopeEpoch = useRef(0);
	const loadScopes = useCallback(async () => {
		if (!activeModelId) return;
		const request = ++scopeEpoch.current;
		epoch.current++;
		setScopeLoading(true);
		setScopeFailure("");
		setScopes(null);
		setFacts(null);
		setFailure("");
		setLoading(false);
		setSelected("0");
		try {
			const result = await getModelFactScopes(activeModelId);
			if (request === scopeEpoch.current) {
				setScopes(result);
				setSelected("0");
			}
		} catch (error) {
			if (request === scopeEpoch.current) {
				setScopes(null);
				setFacts(null);
				setScopeFailure(normalizeModelingRequestFailure(error, "部署环境读取失败。").message);
			}
		} finally {
			if (request === scopeEpoch.current) setScopeLoading(false);
		}
	}, [activeModelId]);
	const load = useCallback(
		async (scope: ModelFactScope, beforeRunId?: string, beforeBindingId?: string) => {
			if (!activeModelId) return;
			const request = ++epoch.current;
			setLoading(true);
			setFailure("");
			setFacts(null);
			try {
				const result = await getModelModuleFacts(activeModelId, {
					...scope,
					revision: activeModelRevision,
					checksum: activeModelChecksum,
					beforeRunId,
					beforeBindingId,
					limit: 10,
				});
				if (request === epoch.current) setFacts(result);
			} catch (error) {
				if (request === epoch.current)
					setFailure(normalizeModelingRequestFailure(error, "模型状态记录读取失败。").message);
			} finally {
				if (request === epoch.current) setLoading(false);
			}
		},
		[activeModelId, activeModelRevision, activeModelChecksum],
	);
	useEffect(() => {
		if (opened && activeModelId) void loadScopes();
		return () => {
			scopeEpoch.current++;
			epoch.current++;
		};
	}, [opened, activeModelId, loadScopes]);
	const scope = scopes?.[Number(selected)];
	useEffect(() => {
		if (opened && scope) void load(scope);
		return () => {
			epoch.current++;
		};
	}, [opened, scope, load]);
	if (!activeModel) return null;
	const multiModel = candidates.length > 1;
	return (
		<details
			className="dmx-build-facts-disclosure"
			open={opened}
			onToggle={(event) => setOpened(event.currentTarget.open)}
		>
			<summary className="dmx-build-facts-disclosure__summary">
				{multiModel ? `各环节状态与版本记录（共 ${candidates.length} 个模型）` : "各环节状态与版本记录"}
			</summary>
			{opened ? (
				<div className="dmx-build-facts-disclosure__body">
					{multiModel || scope ? (
						<div className="dmx-build-facts-disclosure__toolbar">
							{multiModel ? (
								<label className="dmx-build-facts-disclosure__field">
									<span>查看模型</span>
									<select
										aria-label="查看模型"
										value={activeModel.id}
										onChange={(event) => setSelectedModelId(event.target.value)}
									>
										{candidates.map((item) => (
											<option key={item.id} value={item.id}>
												{item.name}（V{item.revision}）
											</option>
										))}
									</select>
								</label>
							) : null}
							{scope ? (
								<>
									<label className="dmx-build-facts-disclosure__field">
										<span>执行环境</span>
										<select value={selected} disabled={loading} onChange={(event) => setSelected(event.target.value)}>
											{scopes?.map((item, index) => (
												<option key={`${item.environment}:${item.executionTargetKey}`} value={index}>
													{item.environment} · {item.executionTargetKey}
												</option>
											))}
										</select>
									</label>
									<Button disabled={loading} onClick={() => void load(scope)}>
										重新读取记录
									</Button>
								</>
							) : null}
						</div>
					) : null}
					{scopeLoading ? (
						<p role="status">正在读取部署环境…</p>
					) : scopeFailure ? (
						<p role="alert">
							{scopeFailure} <Button onClick={() => void loadScopes()}>重新读取环境</Button>
						</p>
					) : scopes?.length === 0 ? (
						<p>尚无结构部署或加工任务记录。</p>
					) : null}
					{loading ? <p role="status">正在读取模型状态记录…</p> : failure ? <p role="alert">{failure}</p> : null}
					{facts ? (
						<>
							<dl>
								<dt>设计修订</dt>
								<dd>
									V{facts.scope.model.revision} · {facts.scope.model.checksum.slice(0, 12)}
								</dd>
								<dt>加工实现</dt>
								<dd>
									{factLabel(facts.implementation, "尚无对应加工实现") ||
										`V${facts.implementation.value?.reference.revision}`}
								</dd>
								<dt>物理结构</dt>
								<dd>
									{factLabel(facts.structure, "尚无结构观测记录") ||
										(facts.structure.value?.verified && facts.structure.value.relationExists
											? "结构已核验"
											: "结构未通过核验")}
									{facts.structure.value
										? ` · 对应设计 V${facts.structure.value.model.revision}${facts.structure.value.matchesRequestedDefinition ? "" : "，与所选设计不同"}`
										: ""}
								</dd>
								<dt>物理目标</dt>
								<dd>
									{facts.structure.value?.physicalTarget
										? `${facts.structure.value.physicalTarget.databaseName}.${facts.structure.value.physicalTarget.schemaName}.${facts.structure.value.physicalTarget.identifier}`
										: "身份未知"}
								</dd>
								<dt>最近成功的数据运行</dt>
								<dd>
									{factLabel(facts.lastCommittedRun, "尚无成功数据运行记录") ||
										`${time(facts.lastCommittedRun.value?.observedAt)} · ${rangeLabel(facts.lastCommittedRun.value!)}`}
								</dd>
							</dl>
							<ModelOdsDraftEntry
								model={activeModel}
								structure={facts.structure.value}
								environment={facts.scope.environment}
							/>
							<h4>加工任务</h4>
							{factLabel(facts.jobs, "尚无任务记录") || (
								<CompactTable
									pagination={false}
									autoSort={false}
									rowKey="bindingId"
									dataSource={facts.jobs.value?.content || []}
									columns={[
										{ title: "任务修订", key: "revision", render: (_, row) => `r${row.jobRevision}` },
										{ title: "部署状态", dataIndex: "deploymentStatus", render: (value: string) => statusLabel(value) },
										{
											title: "调度",
											key: "paused",
											render: (_, row) => (row.paused == null ? "未知" : row.paused ? "已暂停" : "已启用"),
										},
										{
											title: "加工版本",
											key: "implementation",
											render: (_, row) => (row.implementation ? `V${row.implementation.revision}` : "历史版本身份未知"),
										},
									]}
								/>
							)}
							{facts.jobs.value?.nextBeforeBindingId ? (
								<Button
									disabled={loading}
									onClick={() => void load(scope!, undefined, facts.jobs.value!.nextBeforeBindingId!)}
								>
									下一页任务
								</Button>
							) : null}
							<h4>数据运行记录</h4>
							{factLabel(facts.runs, "尚无运行记录") || (
								<CompactTable
									pagination={false}
									autoSort={false}
									rowKey="pipelineRunId"
									dataSource={facts.runs.value?.content || []}
									columns={[
										{ title: "开始时间", dataIndex: "createdAt", render: (value: string) => time(value) },
										{ title: "状态", dataIndex: "status", render: (value: string) => statusLabel(value) },
										{
											title: "运行方式",
											dataIndex: "mode",
											render: (value: string | null) => (value ? modeLabel[value] || value : "历史方式未知"),
										},
										{ title: "处理范围", key: "range", render: (_, row) => rangeLabel(row) },
									]}
								/>
							)}
							{facts.runs.value?.nextBeforeRunId ? (
								<Button disabled={loading} onClick={() => void load(scope!, facts.runs.value!.nextBeforeRunId!)}>
									下一页运行
								</Button>
							) : null}
							<p>记录读取时间：{time(facts.observedAt)}</p>
						</>
					) : null}
				</div>
			) : null}
		</details>
	);
}
