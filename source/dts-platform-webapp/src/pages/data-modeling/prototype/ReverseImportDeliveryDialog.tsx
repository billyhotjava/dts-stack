import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import type { ImportDeliveryCandidate, ImportDeliveryView } from "@/api/modelImportDeliveryApi";
import { commandImportDelivery, getImportDelivery } from "@/api/modelImportDeliveryApi";
import { getModelSpec } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { classificationLabel, statusLabel } from "@/utils/customerDisplayLabels";
import { dataModelingPath } from "../navigation";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { Button, Modal, RequestState } from "./PrototypePrimitives";
import { exportImportDelivery } from "./ReverseImportDeliveryExport";
import { ReverseImportDeliveryReview } from "./ReverseImportDeliveryReview";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

function importStatusDisplay(status?: string | null): { label: string; tone: string } {
	const normalized = String(status || "")
		.trim()
		.toUpperCase();
	switch (normalized) {
		case "CREATED":
			return { label: "新增", tone: "success" };
		case "UPDATED":
			return { label: "已更新", tone: "info" };
		case "SKIPPED":
			return { label: "已跳过", tone: "neutral" };
		case "FAILED":
		case "BLOCKED":
			return { label: statusLabel(normalized), tone: "danger" };
		default:
			return { label: normalized ? statusLabel(normalized) : "待处理", tone: "neutral" };
	}
}

function buildStatusDisplay(status?: string | null): { label: string; tone: string } {
	const normalized = String(status || "")
		.trim()
		.toUpperCase();
	if (!normalized) return { label: "待构建", tone: "neutral" };
	if (["BUILT", "STRUCTURE_READY", "COMPLETED", "SUCCEEDED", "SUCCESS", "READY"].includes(normalized)) {
		return { label: statusLabel(normalized), tone: "success" };
	}
	if (["FAILED", "BUILD_FAILED", "STRUCTURE_FAILED", "BLOCKED", "ERROR"].includes(normalized)) {
		return { label: statusLabel(normalized), tone: "danger" };
	}
	if (["BUILDING", "RUNNING", "QUEUED", "IN_PROGRESS"].includes(normalized)) {
		return { label: statusLabel(normalized), tone: "info" };
	}
	return { label: statusLabel(normalized, normalized), tone: "warning" };
}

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
	const [buildModels, setBuildModels] = useState<ModelSpecView[]>([]);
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
	const invalidatePlan = () => setBuildModels([]);
	const selectModels = (ids: string[]) => {
		setSelected(ids);
		invalidatePlan();
	};
	const prepare = async () => {
		if (!view || !selected.length || selected.length > 100 || busy) return;
		const current = epoch.current;
		setBusy(true);
		setFailure("");
		try {
			const models = await Promise.all(selected.map((id) => getModelSpec(id)));
			if (current === epoch.current) setBuildModels(models);
		} catch (error) {
			if (current === epoch.current) setFailure(normalizeModelingRequestFailure(error, "模型读取失败。").message);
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
		const label = buildStatusDisplay(row.buildStatus).label;
		result[label] = (result[label] || 0) + 1;
		return result;
	}, {});
	return (
		<Modal
			title="导入批次进度与发布"
			onClose={onClose}
			wide
			footer={
				<Button disabled={busy} onClick={onClose}>
					关闭
				</Button>
			}
		>
			<div className="dmx-delivery-dialog">
				<div className="dmx-toolbar dmx-delivery-dialog__top">
					<div className="dmx-delivery-dialog__env-group">
						<label className="dmx-delivery-dialog__field">
							<span>目标环境</span>
							<input
								className="dmx-delivery-dialog__env-input"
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
						{view?.rows.length ? (
							<div className="dmx-delivery-dialog__summary" aria-label="批次模型统计">
								<span className="dmx-status dmx-status--info">{view.rows.length} 个模型</span>
								{Object.entries(counts).map(([label, count]) => (
									<span key={label} className="dmx-status">
										{label} {count}
									</span>
								))}
							</div>
						) : null}
					</div>
					<div className="dmx-delivery-dialog__top-actions">
						<Button disabled={busy || loading} onClick={() => void load()}>
							刷新进度
						</Button>
						<Button disabled={!filtered.length} onClick={() => exportImportDelivery(filtered)}>
							导出当前列表
						</Button>
					</div>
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
						<div className="dmx-toolbar dmx-delivery-dialog__filters">
							<div className="dmx-delivery-dialog__filter-selects">
								<label className="dmx-delivery-dialog__field">
									<span>分层</span>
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
								<label className="dmx-delivery-dialog__field">
									<span>数据域</span>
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
								<label className="dmx-delivery-dialog__field">
									<span>状态</span>
									<select
										value={filter}
										onChange={(event) => {
											setFilter(event.target.value);
											setPage(0);
										}}
									>
										<option value="">全部</option>
										<option value="FAILED">历史构建失败或被阻断</option>
										<option value="UNPUBLISHED">历史记录未发布</option>
										<option value="CHANGED">本次新增或更新</option>
									</select>
								</label>
							</div>
							<div className="dmx-delivery-dialog__select-actions">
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
								<Button disabled={!selected.length} onClick={() => selectModels([])}>
									清空选择
								</Button>
							</div>
						</div>
						<div className="dmx-table-scroll dmx-delivery-dialog__table-wrap">
							<table className="dmx-table dmx-delivery-table">
								<thead>
									<tr>
										<th className="is-center" style={{ width: 52 }}>
											选择
										</th>
										<th style={{ minWidth: 210 }}>模型</th>
										<th style={{ width: 76 }}>分层</th>
										<th style={{ minWidth: 140 }}>数据域</th>
										<th style={{ width: 92 }}>密级</th>
										<th style={{ width: 96 }}>导入</th>
										<th style={{ width: 120 }}>历史构建</th>
										<th style={{ width: 128 }}>历史发布</th>
									</tr>
								</thead>
								<tbody>
									{visible.map((row) => {
										const isRowSelected = Boolean(row.modelSpecId && selected.includes(row.modelSpecId));
										const importMeta = importStatusDisplay(row.importStatus);
										const buildMeta = buildStatusDisplay(row.buildStatus);
										const publishState = row.excluded
											? { label: "本批已剔除", tone: "danger" }
											: row.publishedRevision === row.currentRevision && row.publishedRevision
												? { label: "当前版本已发布", tone: "success" }
												: row.publishedRevision
													? { label: "历史版本已发布", tone: "warning" }
													: { label: "待发布", tone: "neutral" };
										const domainText = row.domainId
											? domainLabels.get(row.domainId) || "已停用或不可读取的数据域"
											: "未绑定";
										return (
											<tr key={row.uniqueId} className={isRowSelected ? "selected" : ""}>
												<td className="is-center">
													<input
														type="checkbox"
														aria-label={`选择 ${row.name || row.uniqueId}`}
														checked={isRowSelected}
														disabled={
															busy ||
															!canMaintain ||
															!row.modelSpecId ||
															!["CREATED", "UPDATED"].includes(row.importStatus)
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
												<td className="dmx-delivery-table__model-cell">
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
														<span>{row.uniqueId}</span>
													)}
												</td>
												<td>
													{row.layer ? (
														<span className="dmx-delivery-layer-badge" data-layer={row.layer}>
															{row.layer}
														</span>
													) : (
														<span className="dmx-table-muted">—</span>
													)}
												</td>
												<td>
													<span className="dmx-delivery-domain-text" title={domainText}>
														{domainText}
													</span>
												</td>
												<td>
													<span className="dmx-delivery-classification">
														{row.classification
															? classificationLabel(row.classification, row.classification)
															: "未确认"}
													</span>
												</td>
												<td>
													<span
														className={`dmx-status${importMeta.tone !== "neutral" ? ` dmx-status--${importMeta.tone}` : ""}`}
													>
														{importMeta.label}
													</span>
												</td>
												<td title={row.buildMessage || ""}>
													<span
														className={`dmx-status${buildMeta.tone !== "neutral" ? ` dmx-status--${buildMeta.tone}` : ""}`}
													>
														{buildMeta.label}
													</span>
													{row.builtRevision && row.builtRevision !== row.currentRevision ? (
														<small className="dmx-delivery-table__note">历史版本</small>
													) : null}
												</td>
												<td>
													<span
														className={`dmx-status${publishState.tone !== "neutral" ? ` dmx-status--${publishState.tone}` : ""}`}
													>
														{publishState.label}
													</span>
												</td>
											</tr>
										);
									})}
								</tbody>
							</table>
						</div>
						<div className="dmx-toolbar dmx-delivery-dialog__bottom">
							<div className="dmx-delivery-dialog__pager">
								<Button disabled={page === 0} onClick={() => setPage((value) => value - 1)}>
									上一页
								</Button>
								<span className="dmx-delivery-dialog__page-info">
									{page + 1} / {Math.max(1, Math.ceil(filtered.length / 50))} · 已选 <strong>{selected.length}</strong>{" "}
									个模型
								</span>
								<Button disabled={(page + 1) * 50 >= filtered.length} onClick={() => setPage((value) => value + 1)}>
									下一页
								</Button>
							</div>
							<Button
								primary
								disabled={!canMaintain || busy || !selected.length || selected.length > 100}
								onClick={() => void prepare()}
							>
								打开表结构构建
							</Button>
						</div>
						{selected.length > 100 ? (
							<p className="dmx-inline-error" role="alert">
								单次构建最多选择 100 个模型，请按分层或数据域缩小范围。
							</p>
						) : null}
						{buildModels.length ? (
							<ModelPublishDialog
								models={buildModels}
								step="verification"
								canMaintain={canMaintain}
								initialEnvironment={environment}
								onEnvironmentChange={setEnvironment}
								onChanged={() => void load(true)}
								onClose={invalidatePlan}
							/>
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
			</div>
		</Modal>
	);
}
