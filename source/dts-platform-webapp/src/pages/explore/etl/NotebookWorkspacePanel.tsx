import {
	Alert,
	Badge,
	Button,
	Card,
	Descriptions,
	Form,
	Input,
	Modal,
	message,
	Popconfirm,
	Progress,
	Segmented,
	Select,
	Space,
	Spin,
	Steps,
	Table,
	Tag,
	Tooltip,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	archiveNotebookSession,
	type ComputeNodePublic,
	listMyNotebookSessions,
	listNotebookNodes,
	listNotebookProfiles,
	type NotebookProfile,
	type NotebookSession,
	type NotebookViewMode,
	startNotebookSession,
	stopNotebookSession,
	switchNotebookNode,
} from "@/api/notebook-workspace";
import { EmptyState } from "@/components/empty-state";
import { formatTime } from "@/utils/textUtils";

const AUTO_NODE = "__AUTO__";

const DOMAIN_TAG: Record<string, string> = {
	DESIGN: "设计",
	TEST: "试验",
	OPERATION: "运行",
	SHARED: "共享",
};

const SESSION_STATUS_COLOR: Record<string, string> = {
	RUNNING: "green",
	STARTING: "blue",
	STOPPING: "gold",
	PENDING_RELEASE: "orange",
	FAILED: "red",
	STOPPED: "default",
};

type StagePreviewMode = "READY" | "PREVIEW";

type Props = {
	onArchived?: () => void;
};

export default function NotebookWorkspacePanel({ onArchived }: Props) {
	const [nodes, setNodes] = useState<ComputeNodePublic[]>([]);
	const [profiles, setProfiles] = useState<NotebookProfile[]>([]);
	const [sessions, setSessions] = useState<NotebookSession[]>([]);
	const [loading, setLoading] = useState(false);
	const [loadError, setLoadError] = useState<string | null>(null);

	const [selectedNodeId, setSelectedNodeId] = useState<string>(AUTO_NODE);
	const [selectedProfileId, setSelectedProfileId] = useState<string | undefined>(undefined);
	const [viewMode, setViewMode] = useState<NotebookViewMode>("LAB");
	const [stageMode, setStageMode] = useState<StagePreviewMode>("READY");
	const [expanded, setExpanded] = useState(false);
	const [iframeReloadKey, setIframeReloadKey] = useState(0);
	const [iframeLoading, setIframeLoading] = useState(false);

	const [starting, setStarting] = useState(false);
	const [stopping, setStopping] = useState(false);

	const [switchModalOpen, setSwitchModalOpen] = useState(false);
	const [switchTargetNodeId, setSwitchTargetNodeId] = useState<string | undefined>(undefined);
	const [switchTargetProfileId, setSwitchTargetProfileId] = useState<string | undefined>(undefined);
	const [switching, setSwitching] = useState(false);
	const [switchError, setSwitchError] = useState<string | null>(null);

	const [archiveModalOpen, setArchiveModalOpen] = useState(false);
	const [archiving, setArchiving] = useState(false);
	const [archiveForm] = Form.useForm<{
		notebookPath: string;
		scriptName?: string;
		description?: string;
		changeSummary?: string;
	}>();

	const pollRef = useRef<number | null>(null);

	const stopPolling = useCallback(() => {
		if (pollRef.current != null) {
			window.clearInterval(pollRef.current);
			pollRef.current = null;
		}
	}, []);

	useEffect(() => () => stopPolling(), [stopPolling]);

	const loadAll = useCallback(async () => {
		setLoading(true);
		setLoadError(null);
		try {
			const [nodeList, profileList, sessionList] = await Promise.all([
				listNotebookNodes(),
				listNotebookProfiles(),
				listMyNotebookSessions(),
			]);
			setNodes(nodeList || []);
			setProfiles(profileList || []);
			setSessions(sessionList || []);
			if (profileList && profileList.length > 0) {
				setSelectedProfileId((prev) => prev ?? profileList[0].id);
			}
		} catch (error: any) {
			const msg =
				error?.response?.data?.message ||
				error?.message ||
				"无法加载工作台节点或会话信息，请确认后端平台服务已更新并运行";
			setLoadError(String(msg));
		} finally {
			setLoading(false);
		}
	}, []);

	useEffect(() => {
		void loadAll();
	}, [loadAll]);

	const activeSession = useMemo(
		() => sessions.find((s) => s.status === "RUNNING") ?? sessions.find((s) => s.status === "STARTING") ?? null,
		[sessions],
	);

	const pendingStart = sessions.find((session) => session.status === "STARTING");
	const pendingRelease = sessions.find((session) => session.status === "PENDING_RELEASE");
	const switchingNode = Boolean(
		pendingStart?.switchFromSessionId && activeSession?.id === pendingStart.switchFromSessionId,
	);
	const failedSession = sessions[0]?.status === "FAILED" ? sessions[0] : null;
	const shouldPoll = Boolean(pendingStart);

	useEffect(() => {
		if (shouldPoll) {
			if (pollRef.current == null) {
				pollRef.current = window.setInterval(() => {
					void listMyNotebookSessions()
						.then((list) => {
							setSessions(list || []);
							const stillStarting = (list || []).some((s) => s.status === "STARTING");
							if (!stillStarting) {
								stopPolling();
								void listNotebookNodes().then((nl) => setNodes(nl || []));
							}
						})
						.catch(() => {
							stopPolling();
							message.error("工作台状态更新失败，请刷新状态");
						});
				}, 2000);
			}
		} else {
			stopPolling();
		}
	}, [shouldPoll, stopPolling]);

	const selectedProfile = useMemo(
		() => profiles.find((p) => p.id === selectedProfileId) ?? null,
		[profiles, selectedProfileId],
	);

	const selectedNode = useMemo(
		() => (selectedNodeId === AUTO_NODE ? null : nodes.find((n) => n.id === selectedNodeId) ?? null),
		[nodes, selectedNodeId],
	);

	const activeIframeUrl = useMemo(() => {
		if (!activeSession || activeSession.status !== "RUNNING") return null;
		if (viewMode === "NOTEBOOK") {
			return activeSession.notebookUrl || (activeSession.hubUrl ? `${activeSession.hubUrl}/tree` : null);
		}
		return activeSession.labUrl || (activeSession.hubUrl ? `${activeSession.hubUrl}/lab` : null);
	}, [activeSession, viewMode]);

	useEffect(() => {
		if (activeIframeUrl) {
			setIframeLoading(true);
		} else {
			setIframeLoading(false);
		}
	}, [activeIframeUrl, iframeReloadKey]);

	const formatNodeOptionLabel = (n: ComputeNodePublic, requiredDcu: number) => {
		const cpuPart = `${n.cpuModel || "CPU"} / ${n.memoryTotalGb ?? "-"}G`;
		const dcuPart =
			n.totalDcuCount > 0
				? `${n.dcuModel || "加速卡"} 空闲 ${n.freeDcuCount}/${n.totalDcuCount} 卡`
				: "CPU 规格（不占卡）";
		const insufficient = requiredDcu > 0 && n.freeDcuCount < requiredDcu;
		return `${n.displayName} [${DOMAIN_TAG[n.dataDomain] || n.dataDomain}] · ${cpuPart} · ${dcuPart}${
			insufficient ? "（余卡不足）" : ""
		}`;
	};

	const handleStart = async () => {
		if (!selectedProfileId) {
			message.error("请先选择算力规格");
			return;
		}
		setStarting(true);
		try {
			const created = await startNotebookSession({
				nodeId: selectedNodeId === AUTO_NODE ? undefined : selectedNodeId,
				profileId: selectedProfileId,
				viewMode,
			});
			if (created.status === "RUNNING") {
				message.success(`工作台已启动，承载节点：${created.nodeDisplayName || created.nodeCode || "-"}`);
			} else {
				message.info("正在启动工作台，请等待节点就绪");
			}
			await loadAll();
		} catch (error: any) {
			message.error(error?.message || "启动工作台失败");
		} finally {
			setStarting(false);
		}
	};

	const handleStop = async (sessionId?: string) => {
		const targetId = sessionId ?? activeSession?.id;
		if (!targetId) return;
		setStopping(true);
		try {
			const session = await stopNotebookSession(targetId);
			if (session.status === "STOPPED") {
				message.success("工作台已停止并释放资源");
			} else {
				message.warning(session.errorMessage || "正在等待节点确认资源释放");
			}
			await loadAll();
		} catch (error: any) {
			message.error(error?.message || "停止工作台失败");
		} finally {
			setStopping(false);
		}
	};

	const openSwitchModal = () => {
		if (!activeSession) return;
		setSwitchError(null);
		setSwitchTargetProfileId(activeSession.profileId);
		const firstOther = nodes.find((n) => n.id !== activeSession.nodeId) ?? nodes[0];
		setSwitchTargetNodeId(firstOther?.id);
		setSwitchModalOpen(true);
	};

	const handleConfirmSwitch = async () => {
		if (!activeSession || !switchTargetNodeId) {
			message.error("请选择目标承载节点");
			return;
		}
		setSwitching(true);
		setSwitchError(null);
		try {
			const nextSession = await switchNotebookNode(activeSession.id, {
				nodeId: switchTargetNodeId,
				profileId: switchTargetProfileId,
				viewMode,
			});
			if (nextSession.status === "RUNNING") {
				message.success(`已切换至承载节点：${nextSession.nodeDisplayName || nextSession.nodeCode}`);
			} else {
				message.info("正在准备目标节点，原工作区仍可使用");
			}
			setSwitchModalOpen(false);
			await loadAll();
		} catch (error: any) {
			const msg = error?.message || "切换承载节点失败，已保留原会话";
			setSwitchError(msg);
			message.error(msg);
		} finally {
			setSwitching(false);
		}
	};

	const openArchiveModal = () => {
		if (!activeSession || activeSession.status !== "RUNNING") return;
		archiveForm.resetFields();
		archiveForm.setFieldsValue({ notebookPath: "work/wind_eda.ipynb" });
		setArchiveModalOpen(true);
	};

	const handleConfirmArchive = async () => {
		if (!activeSession) return;
		try {
			const values = await archiveForm.validateFields();
			setArchiving(true);
			const saved = await archiveNotebookSession(activeSession.id, values);
			message.success(`已归档为脚本资产：${saved.name} (v${saved.latestVersionNo})`);
			setArchiveModalOpen(false);
			onArchived?.();
		} catch (error: any) {
			if (!error?.errorFields) {
				message.error(error?.message || "归档 Notebook 失败");
			}
		} finally {
			setArchiving(false);
		}
	};

	const requiredDcuForStart = selectedProfile?.dcuCount ?? 0;
	const switchTargetProfile = profiles.find((p) => p.id === switchTargetProfileId) ?? null;
	const requiredDcuForSwitch = switchTargetProfile?.dcuCount ?? 0;

	const startDisabledReason = useMemo(() => {
		if (loadError) return "后端工作台接口暂不可用，请先排查上方连接告警";
		if (nodes.length === 0) return "暂无可调度的在线计算节点，请联系系统管理员在管理端「计算节点管理」登记并探活";
		if (!selectedProfileId) return "请先选择算力规格";
		if (selectedNode && requiredDcuForStart > 0 && selectedNode.freeDcuCount < requiredDcuForStart) {
			return `节点 ${selectedNode.displayName} 空闲卡不足（需 ${requiredDcuForStart} 张，空闲 ${selectedNode.freeDcuCount} 张）`;
		}
		return null;
	}, [loadError, nodes.length, requiredDcuForStart, selectedNode, selectedProfileId]);

	const sessionColumns: ColumnsType<NotebookSession> = [
		{
			title: "会话标识",
			dataIndex: "serverName",
			key: "serverName",
			width: 150,
			render: (v: string, row) => (
				<div>
					<div className="font-mono text-xs">{v}</div>
					<div className="text-[11px] text-text-tertiary">{row.viewMode === "NOTEBOOK" ? "Notebook 7" : "JupyterLab 4"}</div>
				</div>
			),
		},
		{
			title: "承载节点",
			key: "node",
			render: (_, r) => r.nodeDisplayName || r.nodeCode || "-",
		},
		{
			title: "算力规格 / 卡位",
			key: "profile",
			render: (_, r) => (
				<Space size={4} wrap>
					<span>{r.profileDisplayName || r.profileCode || "-"}</span>
					{r.dcuIndices?.length ? (
						r.dcuIndices.map((idx) => (
							<Tag key={idx} color="purple">
								卡 #{idx}
							</Tag>
						))
					) : (
						<Tag>CPU</Tag>
					)}
				</Space>
			),
		},
		{
			title: "状态",
			dataIndex: "status",
			key: "status",
			width: 120,
			render: (s: string) => <Tag color={SESSION_STATUS_COLOR[s] || "default"}>{s}</Tag>,
		},
		{
			title: "启动 / 停止时间",
			key: "time",
			width: 220,
			render: (_, r) => (
				<div className="text-xs text-text-secondary">
					<div>启：{formatTime(r.startedAt)}</div>
					{r.stoppedAt ? <div>停：{formatTime(r.stoppedAt)}</div> : null}
				</div>
			),
		},
		{
			title: "说明",
			key: "error",
			ellipsis: true,
			render: (_, r) =>
				r.errorMessage ? (
					<Tooltip title={r.errorMessage}>
						<span className="text-xs text-red-600">{r.errorCode ? `[${r.errorCode}] ` : ""}{r.errorMessage}</span>
					</Tooltip>
				) : (
					<span className="text-xs text-text-tertiary">-</span>
				),
		},
		{
			title: "操作",
			key: "actions",
			width: 120,
			render: (_, r) =>
				r.status === "RUNNING" || r.status === "STARTING" || r.status === "PENDING_RELEASE" ? (
					<Popconfirm title="确认停止该会话并释放资源？" onConfirm={() => void handleStop(r.id)}>
						<Button size="small" danger loading={stopping}>
							停止
						</Button>
					</Popconfirm>
				) : (
					"-"
				),
		},
	];

	const renderStaticLayoutPreview = () => {
		const isLab = viewMode === "LAB";
		const targetNodeText = selectedNode
			? `${selectedNode.displayName} (${selectedNode.nodeCode})`
			: nodes[0]
				? `自动择优（当前候选：${nodes[0].displayName}）`
				: "计算节点（待管理端登记）";
		const kernelLabel =
			(selectedProfile?.dcuCount ?? 0) > 0
				? `Python 3.11 (PyTorch · ${selectedProfile?.dcuCount} 卡加速)`
				: "Python 3.11 (CPU 科学计算栈)";

		return (
			<div className="space-y-3" data-testid="notebook-layout-preview">
				<Alert
					type="info"
					showIcon
					message="静态界面预览（示例数据，非真实 Jupyter 内核执行）"
					description="此处仅展示启动后内嵌在平台中的 JupyterLab 4 / Notebook 7 工作区结构与控件排布。点击上方「启动工作台」且后端与节点就绪后，将切换为真实同源交互式运行环境。"
				/>
				<div className="overflow-hidden rounded-lg border border-slate-300 bg-white shadow-sm">
					<div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 bg-slate-100 px-3 py-2 text-xs">
						<div className="flex items-center gap-2">
							<span className="inline-block h-2.5 w-2.5 rounded-full bg-amber-400" />
							<span className="font-semibold text-slate-700">
								{isLab ? "JupyterLab 4 · 多标签 IDE 视图" : "Jupyter Notebook 7 · 单文档视图"}
							</span>
							<Tag color="blue" className="m-0">
								{isLab ? "/jupyter/user/<user>/<server>/lab" : "/jupyter/user/<user>/<server>/tree"}
							</Tag>
						</div>
						<div className="flex items-center gap-2 text-slate-500">
							<span>内核：{kernelLabel}</span>
							<span>|</span>
							<span>节点：{targetNodeText}</span>
						</div>
					</div>

					<div className={`grid ${isLab ? "md:grid-cols-[220px_1fr]" : "grid-cols-1"} min-h-[380px]`}>
						{isLab ? (
							<div className="border-r border-slate-200 bg-slate-50 p-3 text-xs">
								<div className="mb-2 font-semibold text-slate-600">文件浏览器 (/home/jovyan)</div>
								<div className="space-y-1.5 font-mono text-slate-700">
									<div className="rounded bg-blue-50 px-2 py-1 font-medium text-blue-700">📁 work/ (共享读写)</div>
									<div className="pl-4 text-slate-800">📓 wind_eda.ipynb</div>
									<div className="pl-4 text-slate-600">📓 surrogate_train.ipynb</div>
									<div className="pl-4 text-slate-600">🐍 feature_utils.py</div>
									<div className="mt-2 rounded bg-slate-100 px-2 py-1 font-medium text-slate-600">📁 datasets/ (只读样本)</div>
									<div className="pl-4 text-slate-500">📄 res_case_f01.parquet</div>
									<div className="pl-4 text-slate-500">📄 scada_sample.csv</div>
								</div>
							</div>
						) : null}

						<div className="flex flex-col justify-between p-4">
							<div className="space-y-3">
								<div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 pb-2 text-xs">
									<div className="flex items-center gap-2">
										<Tag color="geekblue">work/wind_eda.ipynb</Tag>
										<span className="text-slate-500">已保存至全闪共享目录（切节点自动保留）</span>
									</div>
									<Space size={6}>
										<Tag>▶ Run</Tag>
										<Tag>■ Interrupt</Tag>
										<Tag>↻ Restart</Tag>
										<Tag>Code</Tag>
									</Space>
								</div>

								<div className="rounded border border-slate-200 bg-slate-950 p-3 font-mono text-xs leading-5 text-slate-100">
									<div className="mb-1 text-slate-400"># In [1]: 读取样本并校验加速卡环境（示例）</div>
									<div>import torch, pandas as pd</div>
									<div>import dts_env</div>
									<div>print("workspace:", dts_env.workspace_dir())</div>
									<div>print("accelerator_available:", torch.cuda.is_available(), "count:", torch.cuda.device_count())</div>
								</div>

								<div className="rounded border border-emerald-200 bg-emerald-50/60 p-3 font-mono text-xs leading-5 text-slate-800">
									<div className="mb-1 text-emerald-700">Out [1]:（静态示例输出）</div>
									<div>workspace: /home/jovyan/work</div>
									<div>
										accelerator_available: {(selectedProfile?.dcuCount ?? 0) > 0 ? "True" : "False (CPU 规格)"} · count:{" "}
										{selectedProfile?.dcuCount ?? 0}
									</div>
								</div>
							</div>

							<div className="mt-4 flex flex-wrap items-center justify-between border-t border-slate-200 pt-2 text-[11px] text-slate-500">
								<span>工作目录：/mnt/dts-shared/jupyter/users/&lt;username&gt; → /home/jovyan/work</span>
								<span>
									配额：{selectedProfile?.cpuLimit ?? 4}C / {selectedProfile?.memoryLimitGb ?? 16}GB / shm{" "}
									{selectedProfile?.shmSizeGb ?? 8}GB
								</span>
							</div>
						</div>
					</div>
				</div>
			</div>
		);
	};

	const viewportHeight = expanded ? "82vh" : "68vh";

	return (
		<div className="space-y-4" data-testid="notebook-workspace-panel">
			<Card size="small">
				<div className="flex flex-wrap items-center justify-between gap-3">
					<Space wrap>
						<Select
							data-testid="notebook-profile-select"
							style={{ width: 250 }}
							placeholder="选择算力规格"
							value={selectedProfileId}
							onChange={setSelectedProfileId}
							disabled={Boolean(activeSession)}
							options={profiles.map((p) => ({
								label: `${p.displayName} (${p.cpuLimit}C/${p.memoryLimitGb}G)`,
								value: p.id,
							}))}
						/>
						<Select
							data-testid="notebook-node-select"
							style={{ width: 380 }}
							value={selectedNodeId}
							onChange={setSelectedNodeId}
							disabled={Boolean(activeSession)}
							options={[
								{ label: "自动选择最空闲节点（按余卡与负载）", value: AUTO_NODE },
								...nodes.map((n) => ({
									label: formatNodeOptionLabel(n, requiredDcuForStart),
									value: n.id,
									disabled: requiredDcuForStart > 0 && n.freeDcuCount < requiredDcuForStart,
								})),
							]}
						/>
						<Segmented
							data-testid="notebook-view-mode"
							value={viewMode}
							onChange={(v) => setViewMode(v as NotebookViewMode)}
							options={[
								{ label: "JupyterLab", value: "LAB" },
								{ label: "Notebook", value: "NOTEBOOK" },
							]}
						/>
					</Space>

					<Space wrap>
						<Button size="small" onClick={() => void loadAll()} loading={loading}>
							刷新状态
						</Button>
						{!activeSession ? (
							<Button
								type="primary"
								size="small"
								data-testid="notebook-start-btn"
								loading={starting}
								onClick={() => void handleStart()}
								disabled={Boolean(startDisabledReason)}
							>
								启动工作台
							</Button>
						) : (
							<>
								<Button
									size="small"
									data-testid="notebook-switch-btn"
									onClick={openSwitchModal}
									disabled={activeSession.status !== "RUNNING" || switchingNode}
								>
									切换承载节点
								</Button>
								<Button
									size="small"
									data-testid="notebook-archive-btn"
									onClick={openArchiveModal}
									disabled={activeSession.status !== "RUNNING"}
								>
									归档到我的脚本
								</Button>
								{activeIframeUrl ? (
									<>
										<Button size="small" onClick={() => setIframeReloadKey((k) => k + 1)}>
											重载画布
										</Button>
										<Button size="small" onClick={() => setExpanded((v) => !v)}>
											{expanded ? "还原高度" : "放大画布"}
										</Button>
										<Button
											size="small"
											data-testid="notebook-open-new-tab-btn"
											onClick={() => window.open(activeIframeUrl, "_blank", "noopener,noreferrer")}
										>
											新窗口全屏打开
										</Button>
									</>
								) : null}
								<Popconfirm
									title="停止工作台将释放当前 CPU / 加速卡资源，请确认已保存 Notebook 文件。"
									onConfirm={() => void handleStop()}
								>
									<Button
										size="small"
										danger
										disabled={switchingNode}
										loading={stopping}
										data-testid="notebook-stop-btn"
									>
										停止释放资源
									</Button>
								</Popconfirm>
							</>
						)}
					</Space>
				</div>

				{activeSession ? (
					<div className="mt-3 flex flex-wrap items-center gap-2 border-t pt-3 text-xs">
						<Badge status={activeSession.status === "RUNNING" ? "success" : "processing"} text={activeSession.status} />
						<Tag color="blue">承载节点：{activeSession.nodeDisplayName || activeSession.nodeCode}</Tag>
						<Tag color="purple">规格：{activeSession.profileDisplayName || activeSession.profileCode}</Tag>
						{activeSession.dcuIndices?.length ? (
							<Tag color="green">已分配卡：{activeSession.dcuIndices.map((i) => `卡 #${i}`).join(", ")}</Tag>
						) : (
							<Tag>CPU 模式（0 卡）</Tag>
						)}
						{activeSession.nodePort ? <Tag>端口：{activeSession.nodePort}</Tag> : null}
						{activeSession.idleTimeoutMinutes ? (
							<span className="text-text-secondary">闲置 {activeSession.idleTimeoutMinutes} 分钟自动回收</span>
						) : null}
						{activeSession.startedAt ? (
							<span className="text-text-tertiary">启动于 {formatTime(activeSession.startedAt)}</span>
						) : null}
					</div>
				) : null}
			</Card>

			{loadError ? (
				<Alert
					type="error"
					showIcon
					message="交互式工作台后端接口未就绪或请求失败"
					description={loadError}
					action={
						<Button size="small" onClick={() => void loadAll()}>
							重试
						</Button>
					}
				/>
			) : null}
			{switchingNode ? (
				<Alert
					type="info"
					showIcon
					message={`正在准备目标节点 ${pendingStart?.nodeDisplayName || pendingStart?.nodeCode}，原工作区仍可使用，请保存文件。`}
				/>
			) : null}
			{failedSession ? (
				<Alert
					type="error"
					showIcon
					message={failedSession.errorMessage || "目标工作台启动失败"}
					description={failedSession.errorCode ? `错误码：${failedSession.errorCode}` : undefined}
				/>
			) : null}
			{pendingRelease ? (
				<Alert type="warning" showIcon message={pendingRelease.errorMessage || "等待节点确认资源释放，卡位暂时保留"} />
			) : null}

			{activeSession && activeSession.status === "RUNNING" && activeIframeUrl ? (
				<Card
					size="small"
					title={
						<Space size={8}>
							<Badge status="processing" color="#16a34a" />
							<span>{viewMode === "NOTEBOOK" ? "Jupyter Notebook 7 运行界面" : "JupyterLab 4 运行界面"}</span>
							<Tag className="font-mono text-xs">{activeIframeUrl}</Tag>
						</Space>
					}
					extra={
						<Space size={8} className="text-xs text-text-secondary">
							<span>共享目录：/home/jovyan/work</span>
							<Button type="link" size="small" onClick={() => window.open(activeIframeUrl, "_blank", "noopener,noreferrer")}>
								如遇拦截点此新窗口打开
							</Button>
						</Space>
					}
					styles={{ body: { padding: 0 } }}
					className="overflow-hidden"
				>
					<div className="relative w-full bg-slate-50" style={{ height: viewportHeight, minHeight: 560 }}>
						{iframeLoading ? (
							<div className="pointer-events-none absolute inset-0 z-10 flex flex-col items-center justify-center gap-2 bg-white/80">
								<Spin size="large" />
								<div className="text-xs text-text-secondary">正在加载 {viewMode === "NOTEBOOK" ? "Jupyter Notebook" : "JupyterLab"} 运行界面...</div>
							</div>
						) : null}
						<iframe
							key={`${activeSession.id}-${viewMode}-${iframeReloadKey}`}
							data-testid="notebook-workspace-iframe"
							src={activeIframeUrl}
							title={`dts-jupyter-${viewMode}`}
							className="h-full w-full border-0"
							onLoad={() => setIframeLoading(false)}
							onError={() => setIframeLoading(false)}
						/>
					</div>
				</Card>
			) : activeSession && activeSession.status === "STARTING" ? (
				<Card title="工作台容器调度中" data-testid="notebook-starting-stage">
					<div className="mx-auto max-w-3xl space-y-6 py-8">
						<Steps
							current={1}
							size="small"
							items={[
								{ title: "平台锁定节点与卡位", description: activeSession.nodeDisplayName || activeSession.nodeCode || "已分配" },
								{ title: "拉起计算节点容器", description: activeSession.profileDisplayName || activeSession.profileCode || "启动中" },
								{ title: "挂载共享工作区", description: "/home/jovyan/work" },
								{ title: "运行界面就绪", description: viewMode === "NOTEBOOK" ? "Notebook 7" : "JupyterLab 4" },
							]}
						/>
						<div className="flex flex-col items-center justify-center gap-3 py-6">
							<Spin size="large" />
							<div className="text-base font-medium">正在调度容器并建立同源 WebSocket 通道...</div>
							<div className="text-xs text-text-secondary">
								承载节点：{activeSession.nodeDisplayName || activeSession.nodeCode} · 规格：
								{activeSession.profileDisplayName || activeSession.profileCode}
								{activeSession.nodePort ? ` · 端口 ${activeSession.nodePort}` : ""}
							</div>
						</div>
					</div>
				</Card>
			) : (
				<div className="grid gap-4 xl:grid-cols-[400px_1fr]" data-testid="notebook-ready-workbench">
					<div className="space-y-4">
						<Card
							size="small"
							title={`可用计算节点 (${nodes.length})`}
							extra={
								selectedNodeId !== AUTO_NODE ? (
									<Button type="link" size="small" onClick={() => setSelectedNodeId(AUTO_NODE)}>
										改为自动择优
									</Button>
								) : (
									<Tag color="blue">自动择优</Tag>
								)
							}
						>
							{nodes.length === 0 ? (
								<div className="space-y-3">
									<EmptyState title="暂无可调度的计算节点" compact />
									<Alert
										type="warning"
										showIcon
										message="开启真实运行界面需完成 3 项前置准备"
										description={
											<ol className="m-0 list-decimal space-y-1 pl-4 text-xs">
												<li>确认本地或部署环境的 `dts-platform` 已加载最新后端与表迁移；</li>
												<li>由系统管理员在管理端「系统管理 → 计算节点管理」登记计算节点并探活上线；</li>
												<li>启动 `dts-jupyterhub` 服务并在「接入设置」中完成连通性测试。</li>
											</ol>
										}
									/>
								</div>
							) : (
								<div className="space-y-2.5">
									{nodes.map((node) => {
										const insufficient = requiredDcuForStart > 0 && node.freeDcuCount < requiredDcuForStart;
										const isSelected = selectedNodeId === node.id;
										const freePct =
											node.totalDcuCount > 0 ? Math.round((node.freeDcuCount / node.totalDcuCount) * 100) : 100;
										return (
											<div
												key={node.id}
												role="button"
												tabIndex={insufficient ? -1 : 0}
												onClick={() => {
													if (!insufficient) {
														setSelectedNodeId(node.id);
													}
												}}
												onKeyDown={(e) => {
													if (!insufficient && (e.key === "Enter" || e.key === " ")) {
														setSelectedNodeId(node.id);
													}
												}}
												className={`rounded-lg border p-3 transition ${
													insufficient
														? "cursor-not-allowed border-slate-200 bg-slate-50 opacity-65"
														: isSelected
															? "cursor-pointer border-blue-500 bg-blue-50/40 ring-1 ring-blue-500/30"
															: "cursor-pointer border-slate-200 hover:border-blue-300"
												}`}
											>
												<div className="flex items-center justify-between gap-2">
													<span className="font-semibold text-sm">{node.displayName}</span>
													<Space size={4}>
														{isSelected ? <Tag color="blue">已选承载</Tag> : null}
														<Tag color={node.healthStatus === "ONLINE" ? "green" : "gold"}>{node.healthStatus}</Tag>
													</Space>
												</div>
												<div className="mt-1 text-xs text-text-secondary">
													{node.nodeCode} · {DOMAIN_TAG[node.dataDomain] || node.dataDomain}域 · {node.arch}
												</div>
												<div className="mt-2 text-xs text-slate-700">
													CPU / 内存：{node.cpuModel || "CPU"} ({node.cpuCoresTotal ?? "-"}C) /{" "}
													{node.memoryTotalGb ?? "-"} GB
												</div>
												<div className="mt-1.5">
													{node.totalDcuCount > 0 ? (
														<div className="space-y-1">
															<div className="flex items-center justify-between text-xs">
																<span>{node.dcuModel || "GPU / 加速卡"}</span>
																<Tag color={insufficient ? "red" : node.freeDcuCount > 0 ? "green" : "default"} className="m-0">
																	空闲 {node.freeDcuCount} / {node.totalDcuCount} 卡
																</Tag>
															</div>
															<Progress percent={freePct} size="small" showInfo={false} status={insufficient ? "exception" : "active"} />
														</div>
													) : (
														<Tag>仅 CPU 规格（不占卡）</Tag>
													)}
												</div>
												<div className="mt-1 text-[11px] text-text-tertiary">当前活跃会话：{node.activeSessionCount}</div>
											</div>
										);
									})}
								</div>
							)}
						</Card>

						<Card size="small" title="已选算力规格详情">
							{selectedProfile ? (
								<Descriptions size="small" column={2} bordered>
									<Descriptions.Item label="规格名称" span={2}>
										{selectedProfile.displayName}
									</Descriptions.Item>
									<Descriptions.Item label="CPU 上限">{selectedProfile.cpuLimit} 核</Descriptions.Item>
									<Descriptions.Item label="内存上限">{selectedProfile.memoryLimitGb} GB</Descriptions.Item>
									<Descriptions.Item label="共享内存">{selectedProfile.shmSizeGb} GB</Descriptions.Item>
									<Descriptions.Item label="加速卡数">{selectedProfile.dcuCount} 卡</Descriptions.Item>
									<Descriptions.Item label="镜像版本" span={2}>
										<span className="font-mono text-xs">{selectedProfile.imageRef}</span>
									</Descriptions.Item>
									<Descriptions.Item label="空闲回收" span={2}>
										闲置 {selectedProfile.idleTimeoutMinutes} 分钟自动释放
									</Descriptions.Item>
								</Descriptions>
							) : (
								<EmptyState title="暂无可用算力规格" compact />
							)}
						</Card>
					</div>

					<Card
						size="small"
						title="交互式工作台运行视口"
						extra={
							<Segmented
								size="small"
								data-testid="notebook-stage-mode"
								value={stageMode}
								onChange={(v) => setStageMode(v as StagePreviewMode)}
								options={[
									{ label: "启动就绪视图", value: "READY" },
									{ label: "界面布局预览 (静态示例)", value: "PREVIEW" },
								]}
							/>
						}
					>
						{stageMode === "PREVIEW" ? (
							renderStaticLayoutPreview()
						) : (
							<div className="flex min-h-[440px] flex-col justify-between rounded-lg border border-dashed border-slate-300 bg-slate-50/70 p-6">
								<div className="space-y-4">
									<div className="flex flex-wrap items-center justify-between gap-2">
										<div>
											<div className="text-lg font-semibold text-slate-800">
												{viewMode === "NOTEBOOK" ? "Jupyter Notebook 7 · 单文档交互工作台" : "JupyterLab 4 · 多标签数据科学 IDE"}
											</div>
											<div className="mt-1 text-xs text-text-secondary">
												启动后将在本视口内嵌呈现完整交互运行界面，支持在线编写与分步执行 Python / PyTorch / 时序分析、实时画图，并在不同计算节点间无缝切换。
											</div>
										</div>
										<Tag color="blue">{viewMode === "NOTEBOOK" ? "/tree 模式" : "/lab 模式"}</Tag>
									</div>

									<Descriptions size="small" column={2} bordered className="bg-white">
										<Descriptions.Item label="目标承载节点">
											{selectedNode ? `${selectedNode.displayName} (${selectedNode.nodeCode})` : "自动选择最空闲节点"}
										</Descriptions.Item>
										<Descriptions.Item label="算力规格">
											{selectedProfile ? selectedProfile.displayName : "未选择"}
										</Descriptions.Item>
										<Descriptions.Item label="个人共享工作区">/home/jovyan/work（切节点保留）</Descriptions.Item>
										<Descriptions.Item label="只读样本目录">/home/jovyan/datasets</Descriptions.Item>
									</Descriptions>

									{startDisabledReason ? (
										<Alert type="warning" showIcon message={startDisabledReason} />
									) : (
										<Alert
											type="success"
											showIcon
											message="目标节点与算力规格已就绪，点击下方按钮立即拉起工作台运行界面。"
										/>
									)}
								</div>

								<div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t border-slate-200 pt-4">
									<Button onClick={() => setStageMode("PREVIEW")} data-testid="notebook-open-preview-btn">
										查看运行界面布局预览（静态示例）
									</Button>
									<Button
										type="primary"
										size="middle"
										loading={starting}
										disabled={Boolean(startDisabledReason)}
										onClick={() => void handleStart()}
									>
										立即启动 {viewMode === "NOTEBOOK" ? "Jupyter Notebook" : "JupyterLab"}
									</Button>
								</div>
							</div>
						)}
					</Card>
				</div>
			)}

			<Card size="small" title={`我的工作台会话历史 (${sessions.length})`}>
				{sessions.length > 0 ? (
					<Table<NotebookSession>
						rowKey="id"
						size="small"
						loading={loading}
						columns={sessionColumns}
						dataSource={sessions}
						pagination={{ pageSize: 5 }}
					/>
				) : (
					<EmptyState title="暂无工作台会话记录" compact />
				)}
			</Card>

			<Modal
				title="切换承载节点"
				open={switchModalOpen}
				onCancel={() => setSwitchModalOpen(false)}
				onOk={() => void handleConfirmSwitch()}
				confirmLoading={switching}
				width={600}
			>
				<div className="space-y-4">
					<Alert
						type="warning"
						showIcon
						message="切换前请先在工作台中按 Ctrl+S 保存已修改的文件"
						description="切换期间系统会先在目标节点拉起新容器并验证就绪，再释放原节点会话。全闪共享存储 /home/jovyan/work 内已保存的文件会自动保留，但内核内存状态将重置。若目标启动失败，原会话将继续保持可用。"
					/>
					{switchError ? <Alert type="error" showIcon message={switchError} /> : null}
					<div>
						<div className="mb-1 text-sm font-medium">目标算力规格</div>
						<Select
							className="w-full"
							value={switchTargetProfileId}
							onChange={setSwitchTargetProfileId}
							options={profiles.map((p) => ({
								label: `${p.displayName} (${p.cpuLimit}C/${p.memoryLimitGb}G / ${p.dcuCount} 卡)`,
								value: p.id,
							}))}
						/>
					</div>
					<div>
						<div className="mb-1 text-sm font-medium">目标承载节点</div>
						<Select
							className="w-full"
							value={switchTargetNodeId}
							onChange={setSwitchTargetNodeId}
							options={nodes.map((n) => ({
								label: formatNodeOptionLabel(n, requiredDcuForSwitch),
								value: n.id,
								disabled: requiredDcuForSwitch > 0 && n.freeDcuCount < requiredDcuForSwitch,
							}))}
						/>
					</div>
				</div>
			</Modal>

			<Modal
				title="归档 Notebook 到「我的脚本」"
				open={archiveModalOpen}
				onCancel={() => setArchiveModalOpen(false)}
				onOk={() => void handleConfirmArchive()}
				confirmLoading={archiving}
				width={560}
			>
				<Alert
					className="mb-4"
					type="info"
					showIcon
					message="归档前请先在 Jupyter 中保存 .ipynb 文件，系统将读取当前运行工作区中的已保存内容生成受管版本。"
				/>
				<Form form={archiveForm} layout="vertical">
					<Form.Item
						label="工作区内 .ipynb 路径"
						name="notebookPath"
						rules={[{ required: true, message: "请输入 .ipynb 路径，例如 work/wind_eda.ipynb" }]}
					>
						<Input placeholder="work/wind_eda.ipynb" />
					</Form.Item>
					<Form.Item label="归档脚本名称（留空默认取文件名）" name="scriptName">
						<Input placeholder="wind_eda.ipynb" />
					</Form.Item>
					<Form.Item label="用途说明" name="description">
						<Input placeholder="风电叶片载荷代理模型探索分析" />
					</Form.Item>
					<Form.Item label="版本变更说明" name="changeSummary">
						<Input placeholder="首版特征探索与曲线核对" />
					</Form.Item>
				</Form>
			</Modal>
		</div>
	);
}
