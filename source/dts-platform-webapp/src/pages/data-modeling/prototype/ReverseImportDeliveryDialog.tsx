import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import type { ImportDeliveryCandidate, ImportDeliveryView } from "@/api/modelImportDeliveryApi";
import { commandImportDelivery, getImportDelivery, startImportDeliveryBuild } from "@/api/modelImportDeliveryApi";
import {
	type MaterializationPlanPreview,
	type MaterializationPlanStrategy,
	previewMaterializationPlan,
} from "@/api/modelSpecApi";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { dataModelingPath } from "../navigation";
import { ModelBuildPlanPreview } from "./ModelBuildPlanPreview";
import { Button, Modal, RequestState } from "./PrototypePrimitives";
import { exportImportDelivery } from "./ReverseImportDeliveryExport";
import { ReverseImportDeliveryReview } from "./ReverseImportDeliveryReview";
import { compileSelectedModels } from "./services/compileSelectedModels";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ReverseImportDeliveryDialog({
	runId,
	onClose,
	canMaintain,
	domains: domainOptions,
}: {
	runId: string;
	onClose: () => void;
	canMaintain: boolean;
	domains: { domainId: string; name?: string | null; code?: string | null }[];
}) {
	const [view, setView] = useState<ImportDeliveryView | null>(null);
	const [environment, setEnvironment] = useState("dev");
	const [failure, setFailure] = useState("");
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState(false);
	const [layer, setLayer] = useState("");
	const [domain, setDomain] = useState("");
	const [filter, setFilter] = useState("");
	const [selected, setSelected] = useState<string[]>([]);
	const [page, setPage] = useState(0);
	const [strategy, setStrategy] = useState<MaterializationPlanStrategy>("WITH_MISSING_UPSTREAMS");
	const [plan, setPlan] = useState<MaterializationPlanPreview | null>(null);
	const [planIds, setPlanIds] = useState<string[]>([]);
	const [planState, setPlanState] = useState("idle");
	const [planFailure, setPlanFailure] = useState("");
	const epoch = useRef(0);
	const commandKeys = useRef(new Map<string, string>());
	const load = useCallback(
		async (silent = false) => {
			const current = ++epoch.current;
			if (!silent) setLoading(true);
			try {
				const next = await getImportDelivery(runId, environment);
				if (current !== epoch.current) return;
				setView(next);
				setFailure("");
			} catch (error) {
				if (current === epoch.current) setFailure(normalizeModelingRequestFailure(error, "批次进度读取失败。").message);
			} finally {
				if (current === epoch.current) setLoading(false);
			}
		},
		[runId, environment],
	);
	useEffect(() => {
		void load();
		return () => {
			++epoch.current;
		};
	}, [load]);
	const inFlight = view?.candidates.some((candidate) =>
		["BUILDING", "QUALITY_RUNNING", "PUBLISHING"].includes(candidate.status),
	);
	useEffect(() => {
		if (!inFlight || busy) return;
		let disposed = false;
		let timer: ReturnType<typeof setTimeout>;
		const poll = async () => {
			await load(true);
			if (!disposed) timer = setTimeout(() => void poll(), 5000);
		};
		timer = setTimeout(() => void poll(), 5000);
		return () => {
			disposed = true;
			clearTimeout(timer);
		};
	}, [inFlight, busy, load]);
	const filtered = useMemo(
		() =>
			(view?.rows || []).filter(
				(row) =>
					(!layer || row.layer === layer) &&
					(!domain || row.domainId === domain) &&
					(!filter ||
						(filter === "FAILED"
							? ["FAILED", "BLOCKED"].includes(row.buildStatus || "")
							: filter === "UNPUBLISHED"
								? row.currentRevision !== row.publishedRevision
								: ["CREATED", "UPDATED"].includes(row.importStatus))),
			),
		[view, layer, domain, filter],
	);
	const visible = filtered.slice(page * 50, (page + 1) * 50);
	const domains = Array.from(
		new Set((view?.rows || []).map((row) => row.domainId).filter((id): id is string => Boolean(id))),
	);
	const domainLabels = useMemo(
		() =>
			new Map(
				domainOptions.map((domain) => [domain.domainId, domain.name || domain.code || "已停用或不可读取的数据域"]),
			),
		[domainOptions],
	);
	const invalidatePlan = () => {
		setPlan(null);
		setPlanIds([]);
		setPlanState("idle");
	};
	const selectModels = (ids: string[]) => {
		setSelected(ids);
		invalidatePlan();
	};
	const prepare = async () => {
		if (!view || !selected.length || selected.length > 500 || busy) return;
		setBusy(true);
		setPlanState("loading");
		setPlanFailure("");
		try {
			const initial = await previewMaterializationPlan(view.planId, {
				environment,
				requestedModelSpecIds: selected,
				strategy,
			});
			const required = initial.orderedEntries
				.filter((entry) => entry.action === "BUILD")
				.map((entry) => entry.modelSpecId);
			await compileSelectedModels([], required.length ? required : selected);
			const next = await previewMaterializationPlan(view.planId, {
				environment,
				requestedModelSpecIds: selected,
				strategy,
			});
			setPlan(next);
			setPlanIds([...selected]);
			setPlanState(next.canStart ? "ready" : "blocked");
		} catch (error) {
			setPlan(null);
			setPlanState("error");
			setPlanFailure(normalizeModelingRequestFailure(error, "构建计划准备失败。").message);
		} finally {
			setBusy(false);
		}
	};
	const start = async () => {
		if (!plan?.canStart || busy) return;
		setBusy(true);
		setFailure("");
		const identity = `build:${plan.planChecksum}:${planIds.join(",")}`;
		const key = commandKeys.current.get(identity) || crypto.randomUUID();
		commandKeys.current.set(identity, key);
		try {
			await startImportDeliveryBuild(runId, planIds, plan, key, "按导入批次构建已确认范围");
			invalidatePlan();
			await load(true);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "批次构建启动失败。").message);
			await load(true);
		} finally {
			setBusy(false);
		}
	};
	const command = async (candidate: ImportDeliveryCandidate, action: string, reason: string, excluded: string[]) => {
		setBusy(true);
		setFailure("");
		const identity = `${candidate.id}:${candidate.version}:${action}:${reason}:${[...excluded].sort().join(",")}`;
		const key = commandKeys.current.get(identity) || crypto.randomUUID();
		commandKeys.current.set(identity, key);
		try {
			await commandImportDelivery(runId, candidate, action, key, reason, excluded);
			await load(true);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "批次操作失败。").message);
			await load(true);
		} finally {
			setBusy(false);
		}
	};
	const counts = (view?.rows || []).reduce<Record<string, number>>((result, row) => {
		const key = row.buildStatus || "待构建";
		result[key] = (result[key] || 0) + 1;
		return result;
	}, {});
	return (
		<Modal
			title="导入批次进度与发布审核"
			onClose={onClose}
			wide
			footer={
				<Button disabled={busy} onClick={onClose}>
					关闭
				</Button>
			}
		>
			<div className="dmx-toolbar">
				<label>
					目标环境
					<input
						maxLength={64}
						value={environment}
						disabled={busy}
						onChange={(event) => {
							setEnvironment(event.target.value);
							selectModels([]);
							setView(null);
						}}
					/>
				</label>
				<Button disabled={busy || loading} onClick={() => void load()}>
					刷新进度
				</Button>
				<Button disabled={!filtered.length} onClick={() => exportImportDelivery(filtered)}>
					导出当前列表
				</Button>
			</div>
			{failure ? (
				<RequestState kind="error" title="批次操作未完成" description={failure} onRetry={() => void load()} />
			) : null}
			{loading && !view ? (
				<RequestState kind="loading" title="读取批次进度" description="正在核对导入、构建与发布记录。" />
			) : null}
			{view && !view.rows.length ? (
				<RequestState kind="empty" title="暂无可展示模型" description="本次导入尚未产生可读取的模型结果。" />
			) : null}
			{view?.rows.length ? (
				<>
					<p>
						{view.rows.length} 个模型；
						{Object.entries(counts)
							.map(([key, count]) => `${statusLabel(key)} ${count}`)
							.join("，")}
					</p>
					<div className="dmx-toolbar">
						<label>
							分层
							<select
								value={layer}
								onChange={(event) => {
									setLayer(event.target.value);
									setPage(0);
								}}
							>
								<option value="">全部</option>
								{Array.from(new Set(view.rows.map((row) => row.layer).filter(Boolean))).map((value) => (
									<option key={value} value={value}>
										{value}
									</option>
								))}
							</select>
						</label>
						<label>
							数据域
							<select
								value={domain}
								onChange={(event) => {
									setDomain(event.target.value);
									setPage(0);
								}}
							>
								<option value="">全部</option>
								{domains.map((value) => (
									<option key={value} value={value}>
										{domainLabels.get(value) || "已停用或不可读取的数据域"}
									</option>
								))}
							</select>
						</label>
						<label>
							状态
							<select
								value={filter}
								onChange={(event) => {
									setFilter(event.target.value);
									setPage(0);
								}}
							>
								<option value="">全部</option>
								<option value="FAILED">构建失败或被阻断</option>
								<option value="UNPUBLISHED">当前版本未发布</option>
								<option value="CHANGED">本次新增或更新</option>
							</select>
						</label>
						<Button
							disabled={busy || !canMaintain}
							onClick={() =>
								selectModels(
									Array.from(
										new Set(
											filtered
												.filter((row) => ["CREATED", "UPDATED"].includes(row.importStatus))
												.map((row) => row.modelSpecId)
												.filter((id): id is string => Boolean(id)),
										),
									),
								)
							}
						>
							选择筛选结果
						</Button>
						<Button onClick={() => selectModels([])}>清空选择</Button>
					</div>
					<div className="dmx-table-scroll">
						<table className="dmx-table">
							<thead>
								<tr>
									<th>选择</th>
									<th>模型</th>
									<th>分层 / 数据域</th>
									<th>密级</th>
									<th>导入</th>
									<th>构建</th>
									<th>发布</th>
								</tr>
							</thead>
							<tbody>
								{visible.map((row) => (
									<tr key={row.uniqueId}>
										<td>
											<input
												type="checkbox"
												aria-label={`选择 ${row.name || row.uniqueId}`}
												checked={Boolean(row.modelSpecId && selected.includes(row.modelSpecId))}
												disabled={
													busy || !canMaintain || !row.modelSpecId || !["CREATED", "UPDATED"].includes(row.importStatus)
												}
												onChange={(event) => {
													const id = row.modelSpecId;
													if (id)
														selectModels(
															event.target.checked ? [...selected, id] : selected.filter((value) => value !== id),
														);
												}}
											/>
										</td>
										<td>
											{row.modelSpecId ? (
												<Link
													to={
														dataModelingPath("dimensions", "workbench") +
														"?modelSpecId=" +
														encodeURIComponent(row.modelSpecId)
													}
												>
													{row.name || row.uniqueId}
												</Link>
											) : (
												row.uniqueId
											)}
										</td>
										<td>
											{row.layer || "—"} /{" "}
											{row.domainId ? domainLabels.get(row.domainId) || "已停用或不可读取的数据域" : "未绑定"}
										</td>
										<td>{row.classification ? statusLabel(row.classification) : "未确认"}</td>
										<td>{statusLabel(row.importStatus)}</td>
										<td title={row.buildMessage || ""}>
											{row.buildStatus ? statusLabel(row.buildStatus) : "待构建"}
											{row.builtRevision && row.builtRevision !== row.currentRevision ? "（历史版本）" : ""}
										</td>
										<td>
											{row.excluded
												? "本批已剔除"
												: row.publishedRevision === row.currentRevision && row.publishedRevision
													? "当前版本已发布"
													: row.publishedRevision
														? "历史版本已发布"
														: "待发布"}
										</td>
									</tr>
								))}
							</tbody>
						</table>
					</div>
					<div className="dmx-toolbar">
						<Button disabled={page === 0} onClick={() => setPage((value) => value - 1)}>
							上一页
						</Button>
						<span>
							{page + 1} / {Math.max(1, Math.ceil(filtered.length / 50))} · 已选 {selected.length} 个模型
						</span>
						<Button disabled={(page + 1) * 50 >= filtered.length} onClick={() => setPage((value) => value + 1)}>
							下一页
						</Button>
						<Button
							disabled={!canMaintain || busy || !selected.length || selected.length > 500}
							onClick={() => void prepare()}
						>
							准备依赖构建计划
						</Button>
					</div>
					{selected.length > 500 ? <p role="alert">单次构建最多选择 500 个模型，请按分层或数据域缩小范围。</p> : null}
					{plan || planState !== "idle" ? (
						<ModelBuildPlanPreview
                            canMaintain={canMaintain}
                            onPrepareStructures={selectModels}
							strategy={strategy}
							setStrategy={(value) => {
								setStrategy(value);
								invalidatePlan();
							}}
							currentOnlyAvailable
							planState={planState}
							busy={busy}
							refreshMaterializationPlan={prepare}
							planFailure={planFailure}
							materializationPlan={plan}
						/>
					) : null}
					{plan?.canStart ? (
						<Button primary disabled={busy || !canMaintain} onClick={() => void start()}>
							确认构建计划并启动
						</Button>
					) : null}
				</>
			) : null}
			{view?.candidates.map((candidate) => (
				<ReverseImportDeliveryReview
					key={`${candidate.id}:${candidate.version}`}
					candidate={candidate}
					busy={busy}
					onCommand={(action, reason, excluded) => command(candidate, action, reason, excluded)}
				/>
			))}
		</Modal>
	);
}
