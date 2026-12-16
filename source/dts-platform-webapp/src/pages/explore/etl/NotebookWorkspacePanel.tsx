import {
	Alert,
	Badge,
	Button,
	Card,
	Form,
	Input,
	Modal,
	message,
	Popconfirm,
	Segmented,
	Select,
	Space,
	Spin,
	Tag,
} from "antd";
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

type Props = {
	onArchived?: () => void;
};

export default function NotebookWorkspacePanel({ onArchived }: Props) {
	const [nodes, setNodes] = useState<ComputeNodePublic[]>([]);
	const [profiles, setProfiles] = useState<NotebookProfile[]>([]);
	const [sessions, setSessions] = useState<NotebookSession[]>([]);
	const [loading, setLoading] = useState(false);

	const [selectedNodeId, setSelectedNodeId] = useState<string>(AUTO_NODE);
	const [selectedProfileId, setSelectedProfileId] = useState<string | undefined>(undefined);
	const [viewMode, setViewMode] = useState<NotebookViewMode>("LAB");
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
		} catch {
			// handled by global interceptor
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

	const activeIframeUrl = useMemo(() => {
		if (!activeSession || activeSession.status !== "RUNNING") return null;
		if (viewMode === "NOTEBOOK") {
			return activeSession.notebookUrl || (activeSession.hubUrl ? `${activeSession.hubUrl}/tree` : null);
		}
		return activeSession.labUrl || (activeSession.hubUrl ? `${activeSession.hubUrl}/lab` : null);
	}, [activeSession, viewMode]);

	const formatNodeOptionLabel = (n: ComputeNodePublic, requiredDcu: number) => {
		const cpuPart = `${n.cpuModel || "Hygon"} / ${n.memoryTotalGb ?? "-"}G`;
		const dcuPart =
			n.totalDcuCount > 0
				? `${n.dcuModel || "BW100"} 空闲 ${n.freeDcuCount}/${n.totalDcuCount} 卡`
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

	const handleStop = async () => {
		if (!activeSession) return;
		setStopping(true);
		try {
			const session = await stopNotebookSession(activeSession.id);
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
								disabled={!selectedProfileId || nodes.length === 0}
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
									<Button
										size="small"
										data-testid="notebook-open-new-tab-btn"
										onClick={() => window.open(activeIframeUrl, "_blank", "noopener,noreferrer")}
									>
										新窗口全屏打开
									</Button>
								) : null}
								<Popconfirm
									title="停止工作台将释放当前 CPU / BW100 卡位，请确认已保存 Notebook 文件。"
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
							<Tag color="green">已分配卡：{activeSession.dcuIndices.map((i) => `BW100 #${i}`).join(", ")}</Tag>
						) : (
							<Tag>CPU 模式（0 卡）</Tag>
						)}
						{activeSession.idleTimeoutMinutes ? (
							<span className="text-text-secondary">闲置 {activeSession.idleTimeoutMinutes} 分钟自动回收</span>
						) : null}
						{activeSession.startedAt ? (
							<span className="text-text-tertiary">启动于 {formatTime(activeSession.startedAt)}</span>
						) : null}
					</div>
				) : null}
			</Card>

			{switchingNode ? (
				<Alert
					type="info"
					showIcon
					message={`正在准备目标节点 ${pendingStart?.nodeDisplayName || pendingStart?.nodeCode}，原工作区仍可使用，请保存文件。`}
				/>
			) : null}
			{failedSession ? (
				<Alert type="error" showIcon message={failedSession.errorMessage || "目标工作台启动失败"} />
			) : null}
			{pendingRelease ? (
				<Alert type="warning" showIcon message={pendingRelease.errorMessage || "等待节点确认资源释放，卡位暂时保留"} />
			) : null}
			{!activeSession ? (
				<Card title="可用海光计算节点与算力摘要">
					{nodes.length === 0 ? (
						<EmptyState title="暂无可调度的计算节点（请由系统管理员在管理端「计算节点管理」登记并完成探活）" compact />
					) : (
						<div className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
							{nodes.map((node) => (
								<Card key={node.id} size="small" className="border border-slate-200/80">
									<div className="flex items-center justify-between">
										<span className="font-semibold">{node.displayName}</span>
										<Tag color={node.healthStatus === "ONLINE" ? "green" : "gold"}>{node.healthStatus}</Tag>
									</div>
									<div className="mt-1 text-xs text-text-secondary">
										{node.nodeCode} · {DOMAIN_TAG[node.dataDomain] || node.dataDomain}域 · {node.arch}
									</div>
									<div className="mt-2 space-y-1 text-xs">
										<div>
											CPU / 内存：{node.cpuModel || "Hygon"} ({node.cpuCoresTotal ?? "-"}C) /{" "}
											{node.memoryTotalGb ?? "-"} GB
										</div>
										<div>
											加速卡：
											{node.totalDcuCount > 0 ? (
												<Tag color={node.freeDcuCount > 0 ? "green" : "red"}>
													{node.dcuModel || "BW100"} 空闲 {node.freeDcuCount} / {node.totalDcuCount} 卡
												</Tag>
											) : (
												<Tag>仅 CPU 规格</Tag>
											)}
										</div>
										<div className="text-text-tertiary">当前活跃会话：{node.activeSessionCount}</div>
									</div>
								</Card>
							))}
						</div>
					)}
				</Card>
			) : activeSession.status === "STARTING" ? (
				<Card>
					<div className="flex flex-col items-center justify-center gap-3 py-16">
						<Spin size="large" />
						<div className="text-base font-medium">正在调度容器并挂载全闪共享工作区...</div>
						<div className="text-xs text-text-secondary">
							承载节点：{activeSession.nodeDisplayName || activeSession.nodeCode} · 规格：
							{activeSession.profileDisplayName || activeSession.profileCode}
						</div>
					</div>
				</Card>
			) : activeIframeUrl ? (
				<Card styles={{ body: { padding: 0 } }} className="overflow-hidden">
					<iframe
						data-testid="notebook-workspace-iframe"
						src={activeIframeUrl}
						title={`dts-jupyter-${viewMode}`}
						className="w-full border-0"
						style={{ height: "72vh", minHeight: 560 }}
					/>
				</Card>
			) : (
				<EmptyState title="工作台地址尚未就绪，请点击刷新状态" compact />
			)}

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
