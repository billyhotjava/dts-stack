import { useEffect, useMemo, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
	Alert,
	Button,
	Card,
	Descriptions,
	Drawer,
	Empty,
	Form,
	Input,
	InputNumber,
	Modal,
	Popconfirm,
	Progress,
	Select,
	Space,
	Switch,
	Table,
	Tabs,
	Tag,
	Tooltip,
} from "antd";
import type { ColumnsType } from "antd/es/table";
import { Cpu, HardDrive, Plus, RefreshCw, Server, ShieldAlert, Wrench } from "lucide-react";
import { toast } from "sonner";
import { adminApi } from "@/admin/api/adminApi";
import type {
	ComputeAcceleratorView,
	ComputeDataDomain,
	ComputeNodeAdminView,
	ComputeNodeRole,
	ComputeNodeUpsertPayload,
	NotebookHubTestResult,
	NotebookProfileView,
	NotebookSessionAdminView,
} from "@/types/compute";

const ROLE_LABELS: Record<ComputeNodeRole, string> = {
	DCU_TRAINING: "加速卡训练",
	CPU_ANALYSIS: "CPU 分析",
	STORAGE: "存储节点",
};

const DOMAIN_LABELS: Record<ComputeDataDomain, string> = {
	DESIGN: "设计数据",
	TEST: "试验数据",
	OPERATION: "运行数据",
	SHARED: "共享",
};

const healthColor = (status?: string) => {
	switch (status) {
		case "ONLINE":
			return "green";
		case "DEGRADED":
			return "gold";
		case "OFFLINE":
			return "red";
		default:
			return "default";
	}
};

const adminStatusColor = (status?: string) => {
	switch (status) {
		case "ACTIVE":
			return "blue";
		case "MAINTENANCE":
			return "orange";
		case "RETIRED":
			return "default";
		default:
			return "default";
	}
};

const formatDateTime = (iso?: string | null) => {
	if (!iso) return "-";
	const d = new Date(iso);
	return Number.isNaN(d.getTime()) ? iso : d.toLocaleString("zh-CN", { hour12: false });
};

export default function ComputeNodeManagementView() {
	const queryClient = useQueryClient();
	const [roleFilter, setRoleFilter] = useState<string>("ALL");
	const [domainFilter, setDomainFilter] = useState<string>("ALL");
	const [statusFilter, setStatusFilter] = useState<string>("ALL");

	const [nodeModalOpen, setNodeModalOpen] = useState(false);
	const [editingNode, setEditingNode] = useState<ComputeNodeAdminView | null>(null);
	const [detailNodeId, setDetailNodeId] = useState<string | null>(null);
	const [probingId, setProbingId] = useState<string | null>(null);
	const [savingNode, setSavingNode] = useState(false);
	const [nodeForm] = Form.useForm<ComputeNodeUpsertPayload>();

	const [profileModalOpen, setProfileModalOpen] = useState(false);
	const [editingProfile, setEditingProfile] = useState<NotebookProfileView | null>(null);
	const [savingProfile, setSavingProfile] = useState(false);
	const [profileForm] = Form.useForm<Partial<NotebookProfileView>>();

	const [hubForm] = Form.useForm<Record<string, any>>();
	const [hubSaving, setHubSaving] = useState(false);
	const [hubTesting, setHubTesting] = useState(false);
	const [hubTestResult, setHubTestResult] = useState<NotebookHubTestResult | null>(null);
	const [reconciling, setReconciling] = useState(false);

	const { data: nodes = [], isFetching: nodesLoading } = useQuery({
		queryKey: ["admin", "compute-nodes"],
		queryFn: () => adminApi.listComputeNodes(),
	});

	const { data: profiles = [], isFetching: profilesLoading } = useQuery({
		queryKey: ["admin", "notebook-profiles"],
		queryFn: () => adminApi.listNotebookProfiles(),
	});

	const { data: sessions = [], isFetching: sessionsLoading } = useQuery({
		queryKey: ["admin", "notebook-sessions"],
		queryFn: () => adminApi.listNotebookSessions(),
	});

	const { data: orphans = [] } = useQuery({
		queryKey: ["admin", "notebook-orphans"],
		queryFn: () => adminApi.listNotebookOrphans(),
	});

	const { data: hubConfig, isFetching: hubLoading } = useQuery({
		queryKey: ["admin", "notebook-hub"],
		queryFn: () => adminApi.getNotebookHubConfig(),
	});

	useEffect(() => {
		if (hubConfig) {
			hubForm.setFieldsValue({
				enabled: hubConfig.enabled,
				hubInternalUrl: hubConfig.hubInternalUrl ?? "http://dts-jupyterhub:8000",
				hubPublicBasePath: hubConfig.hubPublicBasePath ?? "/jupyter",
				apiToken: "",
				portRangeStart: hubConfig.portRangeStart ?? 30000,
				portRangeEnd: hubConfig.portRangeEnd ?? 30999,
				defaultIdleTimeoutMinutes: hubConfig.defaultIdleTimeoutMinutes ?? 120,
				dcuIdleTimeoutMinutes: hubConfig.dcuIdleTimeoutMinutes ?? 60,
				probeIntervalSeconds: hubConfig.probeIntervalSeconds ?? 30,
				probeFailureThreshold: hubConfig.probeFailureThreshold ?? 3,
				allowCrossDomainScheduling: hubConfig.allowCrossDomainScheduling ?? true,
			});
		}
	}, [hubConfig, hubForm]);

	const refreshAll = () => {
		queryClient.invalidateQueries({ queryKey: ["admin", "compute-nodes"] });
		queryClient.invalidateQueries({ queryKey: ["admin", "notebook-profiles"] });
		queryClient.invalidateQueries({ queryKey: ["admin", "notebook-sessions"] });
		queryClient.invalidateQueries({ queryKey: ["admin", "notebook-orphans"] });
	};

	const summary = useMemo(() => {
		const activeNodes = nodes.filter((n) => n.adminStatus !== "RETIRED");
		const onlineNodes = activeNodes.filter((n) => n.healthStatus === "ONLINE" || n.healthStatus === "DEGRADED").length;
		const totalCores = activeNodes.reduce((acc, n) => acc + (n.cpuCoresTotal || 0), 0);
		const totalMemoryGb = activeNodes.reduce((acc, n) => acc + (n.memoryTotalGb || 0), 0);
		const totalDcu = activeNodes.reduce((acc, n) => acc + (n.totalDcuCount || 0), 0);
		const freeDcu = activeNodes.reduce((acc, n) => acc + (n.freeDcuCount || 0), 0);
		const activeSessionCount = sessions.filter((s) => ["STARTING", "RUNNING", "PENDING_RELEASE"].includes(s.status)).length;
		return { onlineNodes, totalNodes: activeNodes.length, totalCores, totalMemoryGb, totalDcu, freeDcu, activeSessionCount };
	}, [nodes, sessions]);

	const filteredNodes = useMemo(() => {
		return nodes.filter((n) => {
			if (roleFilter !== "ALL" && n.nodeRole !== roleFilter) return false;
			if (domainFilter !== "ALL" && n.dataDomain !== domainFilter) return false;
			if (statusFilter === "ONLINE" && n.healthStatus !== "ONLINE") return false;
			if (statusFilter === "MAINTENANCE" && n.adminStatus !== "MAINTENANCE") return false;
			if (statusFilter === "OFFLINE" && n.healthStatus !== "OFFLINE") return false;
			if (statusFilter === "RETIRED" && n.adminStatus !== "RETIRED") return false;
			return true;
		});
	}, [nodes, roleFilter, domainFilter, statusFilter]);

	const detailNode = useMemo(() => nodes.find((n) => n.id === detailNodeId) ?? null, [nodes, detailNodeId]);

	const openCreateNode = () => {
		setEditingNode(null);
		nodeForm.resetFields();
		nodeForm.setFieldsValue({
			nodeRole: "DCU_TRAINING",
			dataDomain: "SHARED",
			arch: "x86_64",
			expectedDcuCount: 0,
			sharedMountPath: "/mnt/dts-shared",
		});
		setNodeModalOpen(true);
	};

	const openEditNode = (node: ComputeNodeAdminView) => {
		setEditingNode(node);
		nodeForm.setFieldsValue({
			nodeCode: node.nodeCode,
			displayName: node.displayName,
			nodeRole: node.nodeRole,
			dataDomain: node.dataDomain,
			arch: node.arch,
			mgmtIp: node.mgmtIp ?? undefined,
			dataIp100g: node.dataIp100g ?? undefined,
			bmcAddress: node.bmcAddress ?? undefined,
			cpuModel: node.cpuModel ?? undefined,
			cpuSockets: node.cpuSockets ?? undefined,
			cpuCoresTotal: node.cpuCoresTotal ?? undefined,
			memoryTotalGb: node.memoryTotalGb ?? undefined,
			expectedDcuCount: node.expectedDcuCount ?? 0,
			expectedDcuModel: node.expectedDcuModel ?? undefined,
			localStorageDesc: node.localStorageDesc ?? undefined,
			networkDesc: node.networkDesc ?? undefined,
			osVersion: node.osVersion ?? undefined,
			driverVersion: node.driverVersion ?? undefined,
			dtkVersion: node.dtkVersion ?? undefined,
			dockerVersion: node.dockerVersion ?? undefined,
			sharedMountPath: node.sharedMountPath ?? undefined,
			agentUrl: node.agentUrl ?? undefined,
			agentToken: "",
			remark: node.remark ?? undefined,
		});
		setNodeModalOpen(true);
	};

	const handleSaveNode = async () => {
		try {
			const values = await nodeForm.validateFields();
			setSavingNode(true);
			if (editingNode) {
				await adminApi.updateComputeNode(editingNode.id, values);
				toast.success("节点档案已更新");
			} else {
				await adminApi.createComputeNode(values);
				toast.success("节点已登记");
			}
			setNodeModalOpen(false);
			refreshAll();
		} catch (error: any) {
			if (!error?.errorFields) {
				toast.error(error?.message || "保存节点失败");
			}
		} finally {
			setSavingNode(false);
		}
	};

	const handleProbeNode = async (node: ComputeNodeAdminView) => {
		setProbingId(node.id);
		try {
			const updated = await adminApi.probeComputeNode(node.id);
			if (updated.healthStatus === "ONLINE") {
				toast.success(`探活成功：${updated.displayName} 已在线`);
			} else if (updated.healthStatus === "DEGRADED") {
				toast.warning(`探活完成（降级）：${updated.lastProbeError || updated.displayName}`);
			} else {
				toast.error(`探活未通过（${updated.healthStatus}）：${updated.lastProbeError || "请检查节点 Agent 配置"}`);
			}
			refreshAll();
		} catch (error: any) {
			toast.error(error?.message || "探活失败");
		} finally {
			setProbingId(null);
		}
	};

	const handleToggleMaintenance = async (node: ComputeNodeAdminView) => {
		const nextMaintenance = node.adminStatus !== "MAINTENANCE";
		try {
			await adminApi.setComputeNodeMaintenance(node.id, { maintenance: nextMaintenance });
			toast.success(nextMaintenance ? "节点已进入维护模式（禁止新会话调度）" : "节点已退出维护模式");
			refreshAll();
		} catch (error: any) {
			toast.error(error?.message || "切换维护状态失败");
		}
	};

	const handleRetireNode = async (node: ComputeNodeAdminView) => {
		try {
			await adminApi.retireComputeNode(node.id);
			toast.success("节点已退役");
			refreshAll();
		} catch (error: any) {
			toast.error(error?.message || "退役节点失败");
		}
	};

	const handleForceStopSession = async (sessionId: string) => {
		try {
			await adminApi.forceStopNotebookSession(sessionId);
			toast.success("会话已强制停止并释放卡位");
			refreshAll();
		} catch (error: any) {
			toast.error(error?.message || "强制停止失败");
		}
	};

	const handleReconcile = async () => {
		setReconciling(true);
		try {
			await adminApi.reconcileNotebooks();
			toast.success("对账完成");
			refreshAll();
		} catch (error: any) {
			toast.error(error?.message || "对账失败");
		} finally {
			setReconciling(false);
		}
	};

	const openCreateProfile = () => {
		setEditingProfile(null);
		profileForm.resetFields();
		profileForm.setFieldsValue({
			category: "DCU_SINGLE",
			imageRef: "dts-jupyter-dcu:1.0.0",
			cpuLimit: 16,
			memoryLimitGb: 64,
			shmSizeGb: 32,
			dcuCount: 1,
			debugCapabilities: false,
			idleTimeoutMinutes: 60,
			enabled: true,
			sortOrder: 60,
		});
		setProfileModalOpen(true);
	};

	const openEditProfile = (profile: NotebookProfileView) => {
		setEditingProfile(profile);
		profileForm.setFieldsValue(profile);
		setProfileModalOpen(true);
	};

	const handleSaveProfile = async () => {
		try {
			const values = await profileForm.validateFields();
			setSavingProfile(true);
			if (editingProfile) {
				await adminApi.updateNotebookProfile(editingProfile.id, values);
				toast.success("规格已更新");
			} else {
				await adminApi.createNotebookProfile(values);
				toast.success("规格已创建");
			}
			setProfileModalOpen(false);
			refreshAll();
		} catch (error: any) {
			if (!error?.errorFields) {
				toast.error(error?.message || "保存规格失败");
			}
		} finally {
			setSavingProfile(false);
		}
	};

	const handleSaveHubConfig = async () => {
		try {
			const values = await hubForm.validateFields();
			setHubSaving(true);
			await adminApi.updateNotebookHubConfig(values);
			toast.success("JupyterHub 接入设置已保存");
			queryClient.invalidateQueries({ queryKey: ["admin", "notebook-hub"] });
		} catch (error: any) {
			if (!error?.errorFields) {
				toast.error(error?.message || "保存接入设置失败");
			}
		} finally {
			setHubSaving(false);
		}
	};

	const handleTestHubConfig = async () => {
		try {
			const values = await hubForm.validateFields();
			setHubTesting(true);
			const result = await adminApi.testNotebookHubConfig(values);
			setHubTestResult(result);
			if (result.success) {
				toast.success(result.message);
			} else {
				toast.error(result.message);
			}
		} catch (error: any) {
			if (!error?.errorFields) {
				setHubTestResult({ success: false, message: error?.message || "测试连接失败", elapsedMs: 0 });
				toast.error(error?.message || "测试连接失败");
			}
		} finally {
			setHubTesting(false);
		}
	};

	const nodeColumns: ColumnsType<ComputeNodeAdminView> = [
		{
			title: "节点",
			key: "node",
			render: (_, r) => (
				<div>
					<div className="font-medium">{r.displayName}</div>
					<div className="text-xs text-muted-foreground">
						{r.nodeCode} · {r.dataIp100g || r.mgmtIp || "未填 IP"}
					</div>
				</div>
			),
		},
		{
			title: "角色 / 数据域",
			key: "role",
			render: (_, r) => (
				<Space size={4} wrap>
					<Tag color={r.nodeRole === "DCU_TRAINING" ? "purple" : r.nodeRole === "STORAGE" ? "cyan" : "blue"}>
						{ROLE_LABELS[r.nodeRole] ?? r.nodeRole}
					</Tag>
					<Tag>{DOMAIN_LABELS[r.dataDomain] ?? r.dataDomain}</Tag>
				</Space>
			),
		},
		{
			title: "硬件配置",
			key: "hardware",
			render: (_, r) => (
				<div className="text-xs">
					<div>
						{r.cpuModel || "CPU 未知"}
						{r.cpuSockets ? ` × ${r.cpuSockets}` : ""}
						{r.cpuCoresTotal ? ` (${r.cpuCoresTotal}C)` : ""} · {r.memoryTotalGb ? `${r.memoryTotalGb} GB` : "-"}
					</div>
					<div className="text-muted-foreground">
						{r.nodeRole === "STORAGE"
							? r.localStorageDesc || "分布式存储"
							: r.totalDcuCount || r.expectedDcuCount
								? `${r.expectedDcuModel || r.accelerators.find((a) => a.model)?.model || "加速卡"} × ${r.totalDcuCount || r.expectedDcuCount} 卡`
								: "仅 CPU 计算"}
					</div>
				</div>
			),
		},
		{
			title: "加速卡 空闲 / 总卡",
			key: "dcu",
			render: (_, r) =>
				r.nodeRole === "STORAGE" ? (
					<span className="text-xs text-muted-foreground">-</span>
				) : (
					<Space size={6}>
						<Tag color={r.freeDcuCount > 0 ? "green" : "default"}>
							空闲 {r.freeDcuCount} / {r.totalDcuCount}
						</Tag>
						{r.allocatedDcuCount > 0 ? <span className="text-xs text-muted-foreground">占用 {r.allocatedDcuCount}</span> : null}
					</Space>
				),
		},
		{
			title: "状态",
			key: "status",
			render: (_, r) => (
				<Space size={4} wrap>
					<Tag color={adminStatusColor(r.adminStatus)}>{r.adminStatus}</Tag>
					{r.lastProbeError ? (
						<Tooltip title={r.lastProbeError}>
							<Tag color={healthColor(r.healthStatus)}>{r.healthStatus}</Tag>
						</Tooltip>
					) : (
						<Tag color={healthColor(r.healthStatus)}>{r.healthStatus}</Tag>
					)}
					{r.schedulable ? <Tag color="success">可调度</Tag> : null}
				</Space>
			),
		},
		{
			title: "操作",
			key: "actions",
			width: 280,
			render: (_, r) => (
				<Space size={4} wrap>
					<Button size="small" onClick={() => setDetailNodeId(r.id)}>
						详情/监控
					</Button>
					<Button size="small" loading={probingId === r.id} onClick={() => void handleProbeNode(r)}>
						探活
					</Button>
					<Button size="small" disabled={r.adminStatus === "RETIRED"} onClick={() => openEditNode(r)}>
						编辑
					</Button>
					{r.adminStatus !== "RETIRED" ? (
						<Button size="small" onClick={() => void handleToggleMaintenance(r)}>
							{r.adminStatus === "MAINTENANCE" ? "退出维护" : "维护"}
						</Button>
					) : null}
				</Space>
			),
		},
	];

	const profileColumns: ColumnsType<NotebookProfileView> = [
		{ title: "编码", dataIndex: "profileCode", key: "profileCode", width: 120 },
		{ title: "规格名称", dataIndex: "displayName", key: "displayName" },
		{ title: "镜像", dataIndex: "imageRef", key: "imageRef" },
		{
			title: "资源配额",
			key: "quota",
			render: (_, r) => `${r.cpuLimit}C / ${r.memoryLimitGb}G / shm ${r.shmSizeGb}G / ${r.dcuCount} 卡`,
		},
		{ title: "空闲回收(分)", dataIndex: "idleTimeoutMinutes", key: "idleTimeoutMinutes", width: 120 },
		{
			title: "状态",
			dataIndex: "enabled",
			key: "enabled",
			width: 90,
			render: (v) => <Tag color={v ? "green" : "default"}>{v ? "启用" : "停用"}</Tag>,
		},
		{
			title: "操作",
			key: "actions",
			width: 100,
			render: (_, r) => (
				<Button size="small" onClick={() => openEditProfile(r)}>
					编辑
				</Button>
			),
		},
	];

	const sessionColumns: ColumnsType<NotebookSessionAdminView> = [
		{ title: "用户", dataIndex: "username", key: "username", width: 130 },
		{ title: "承载节点", dataIndex: "nodeDisplayName", key: "nodeDisplayName" },
		{ title: "规格", dataIndex: "profileDisplayName", key: "profileDisplayName" },
		{
			title: "分配卡号",
			key: "dcu",
			render: (_, r) => (r.dcuIndices?.length ? r.dcuIndices.map((i) => <Tag key={i}>卡 #{i}</Tag>) : <Tag>CPU</Tag>),
		},
		{
			title: "状态",
			dataIndex: "status",
			key: "status",
			render: (s) => (
				<Tag color={s === "RUNNING" ? "green" : s === "PENDING_RELEASE" ? "orange" : s === "FAILED" ? "red" : "default"}>
					{s}
				</Tag>
			),
		},
		{ title: "启动时间", dataIndex: "startedAt", key: "startedAt", render: (v) => formatDateTime(v) },
		{
			title: "操作",
			key: "actions",
			width: 110,
			render: (_, r) =>
				["STARTING", "RUNNING", "PENDING_RELEASE"].includes(r.status) ? (
					<Popconfirm title="确认强制停止该会话并释放卡位？" onConfirm={() => void handleForceStopSession(r.id)}>
						<Button size="small" danger>
							强停释放
						</Button>
					</Popconfirm>
				) : (
					"-"
				),
		},
	];

	const renderAcceleratorCard = (acc: ComputeAcceleratorView) => {
		const vramPct =
			acc.vramTotalMb && acc.vramUsedMb != null ? Math.min(100, Math.round((acc.vramUsedMb / acc.vramTotalMb) * 100)) : 0;
		return (
			<Card key={acc.id} size="small" className="border">
				<div className="flex items-center justify-between">
					<span className="font-semibold">加速卡 #{acc.deviceIndex}</span>
					<Space size={4}>
						<Tag color={acc.healthStatus === "HEALTHY" ? "green" : acc.healthStatus === "FAULT" ? "red" : "default"}>
							{acc.healthStatus}
						</Tag>
						<Tag color={acc.allocated ? "purple" : "cyan"}>{acc.allocated ? `已分配 (${acc.allocatedUsername || "-"})` : "空闲"}</Tag>
					</Space>
				</div>
				<div className="mt-1 text-xs text-muted-foreground">
					{acc.model || "型号待探活"} · {acc.cardDevice || "设备待探活"} / {acc.renderDevice || "-"}
				</div>
				<div className="mt-2">
					<div className="flex justify-between text-xs">
						<span>显存</span>
						<span>
							{acc.vramUsedMb != null ? `${acc.vramUsedMb} MiB` : "-"} / {acc.vramTotalMb != null ? `${acc.vramTotalMb} MiB` : "-"}
						</span>
					</div>
					<Progress percent={vramPct} size="small" showInfo={false} />
				</div>
				<div className="mt-1 flex justify-between text-xs text-muted-foreground">
					<span>利用率: {acc.utilizationPct != null ? `${acc.utilizationPct}%` : "-"}</span>
					<span>温度: {acc.temperatureC != null ? `${acc.temperatureC}℃` : "-"}</span>
					<span>功耗: {acc.powerWatts != null ? `${acc.powerWatts}W` : "-"}</span>
				</div>
			</Card>
		);
	};

	return (
		<div className="space-y-4" data-testid="admin-compute-nodes-page">
			<div className="flex flex-wrap items-center justify-between gap-3">
				<div>
					<h1 className="text-xl font-semibold">计算节点管理</h1>
					<p className="text-sm text-muted-foreground">
						统一维护计算训练节点、CPU 分析节点与存储节点硬件档案，监控加速卡实时状态并管理 JupyterHub 接入。
					</p>
				</div>
				<Space>
					<Button icon={<RefreshCw className="h-4 w-4" />} onClick={refreshAll}>
						刷新
					</Button>
					<Button type="primary" icon={<Plus className="h-4 w-4" />} onClick={openCreateNode}>
						登记节点
					</Button>
				</Space>
			</div>

			<div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-5">
				<Card size="small">
					<div className="flex items-center gap-2 text-xs text-muted-foreground">
						<Server className="h-4 w-4" /> 在线 / 在服节点
					</div>
					<div className="mt-1 text-2xl font-semibold">
						{summary.onlineNodes} / {summary.totalNodes}
					</div>
				</Card>
				<Card size="small">
					<div className="flex items-center gap-2 text-xs text-muted-foreground">
						<Cpu className="h-4 w-4" /> 集群总核数
					</div>
					<div className="mt-1 text-2xl font-semibold">{summary.totalCores} C</div>
				</Card>
				<Card size="small">
					<div className="flex items-center gap-2 text-xs text-muted-foreground">
						<HardDrive className="h-4 w-4" /> 集群总内存
					</div>
					<div className="mt-1 text-2xl font-semibold">{summary.totalMemoryGb} GB</div>
				</Card>
				<Card size="small">
					<div className="text-xs text-muted-foreground">加速卡 空闲 / 总卡数</div>
					<div className="mt-1 text-2xl font-semibold text-emerald-600">
						{summary.freeDcu} / {summary.totalDcu}
					</div>
				</Card>
				<Card size="small">
					<div className="text-xs text-muted-foreground">活跃工作台会话</div>
					<div className="mt-1 text-2xl font-semibold">{summary.activeSessionCount}</div>
				</Card>
			</div>

			<Tabs
				defaultActiveKey="nodes"
				items={[
					{
						key: "nodes",
						label: "计算与存储节点",
						children: (
							<Card>
								<div className="mb-4 flex flex-wrap items-center gap-3">
									<Select
										style={{ width: 160 }}
										value={roleFilter}
										onChange={setRoleFilter}
										options={[
											{ label: "全部角色", value: "ALL" },
											{ label: "加速卡训练", value: "DCU_TRAINING" },
											{ label: "CPU 分析", value: "CPU_ANALYSIS" },
											{ label: "存储节点", value: "STORAGE" },
										]}
									/>
									<Select
										style={{ width: 140 }}
										value={domainFilter}
										onChange={setDomainFilter}
										options={[
											{ label: "全部数据域", value: "ALL" },
											{ label: "设计数据", value: "DESIGN" },
											{ label: "试验数据", value: "TEST" },
											{ label: "运行数据", value: "OPERATION" },
											{ label: "共享", value: "SHARED" },
										]}
									/>
									<Select
										style={{ width: 140 }}
										value={statusFilter}
										onChange={setStatusFilter}
										options={[
											{ label: "全部状态", value: "ALL" },
											{ label: "在线", value: "ONLINE" },
											{ label: "维护中", value: "MAINTENANCE" },
											{ label: "离线", value: "OFFLINE" },
											{ label: "已退役", value: "RETIRED" },
										]}
									/>
								</div>
								<Table
									rowKey="id"
									loading={nodesLoading}
									columns={nodeColumns}
									dataSource={filteredNodes}
									pagination={false}
									locale={{ emptyText: <Empty description="暂未登记计算或存储节点" /> }}
								/>
							</Card>
						),
					},
					{
						key: "profiles",
						label: "工作台规格模板",
						children: (
							<Card
								extra={
									<Button type="primary" size="small" onClick={openCreateProfile}>
										新增规格
									</Button>
								}
							>
								<Table
									rowKey="id"
									loading={profilesLoading}
									columns={profileColumns}
									dataSource={profiles}
									pagination={false}
								/>
							</Card>
						),
					},
					{
						key: "sessions",
						label: `活跃会话与对账 (${summary.activeSessionCount})`,
						children: (
							<div className="space-y-4">
								{orphans.length > 0 ? (
									<Alert
										type="warning"
										showIcon
										icon={<ShieldAlert className="h-4 w-4" />}
										message={`检测到 ${orphans.length} 个孤儿容器（无对应活跃会话记录），请在对应宿主机核查并清理`}
										description={orphans.map((o) => `${o.nodeCode}:${o.containerName}`).join("，")}
									/>
								) : null}
								<Card
									extra={
										<Button size="small" loading={reconciling} onClick={() => void handleReconcile()}>
											立即对账
										</Button>
									}
								>
									<Table
										rowKey="id"
										loading={sessionsLoading}
										columns={sessionColumns}
										dataSource={sessions}
										pagination={{ pageSize: 10 }}
									/>
								</Card>
							</div>
						),
					},
					{
						key: "hub",
						label: "接入设置",
						children: (
							<Card title="JupyterHub 调度与端口接入设置">
								<Alert
									className="mb-4"
									type="info"
									showIcon
									message="此配置由平台直接持久化（不走数据集成设置），API Token 仅写入加密保存，页面不回显明文。"
								/>
								<Form form={hubForm} layout="vertical" disabled={hubLoading} className="max-w-3xl">
									<div className="grid gap-x-5 md:grid-cols-2">
										<Form.Item label="启用交互式工作台" name="enabled" valuePropName="checked">
											<Switch />
										</Form.Item>
										<Form.Item label="允许跨数据域自动调度" name="allowCrossDomainScheduling" valuePropName="checked">
											<Switch />
										</Form.Item>
										<Form.Item
											label="JupyterHub 内部地址"
											name="hubInternalUrl"
											rules={[{ required: true, message: "请填写 JupyterHub 内部地址" }]}
										>
											<Input placeholder="http://dts-jupyterhub:8000" />
										</Form.Item>
										<Form.Item label="网关公共路径前缀" name="hubPublicBasePath">
											<Input placeholder="/jupyter" />
										</Form.Item>
										<Form.Item
											label={`JupyterHub API Token${hubConfig?.apiTokenConfigured ? "（已配置，留空保持不变）" : ""}`}
											name="apiToken"
										>
											<Input.Password placeholder="输入新 Token 以更新（只写不回显）" />
										</Form.Item>
										<div className="grid grid-cols-2 gap-3">
											<Form.Item label="端口段起始" name="portRangeStart">
												<InputNumber min={1024} max={65535} className="w-full" />
											</Form.Item>
											<Form.Item label="端口段结束" name="portRangeEnd">
												<InputNumber min={1024} max={65535} className="w-full" />
											</Form.Item>
										</div>
										<Form.Item label="CPU 默认空闲回收 (分钟)" name="defaultIdleTimeoutMinutes">
											<InputNumber min={5} max={1440} className="w-full" />
										</Form.Item>
										<Form.Item label="DCU 默认空闲回收 (分钟)" name="dcuIdleTimeoutMinutes">
											<InputNumber min={5} max={1440} className="w-full" />
										</Form.Item>
										<Form.Item label="指标采集周期 (秒)" name="probeIntervalSeconds">
											<InputNumber min={5} max={300} className="w-full" />
										</Form.Item>
										<Form.Item label="连续探活失败离线阈值" name="probeFailureThreshold">
											<InputNumber min={1} max={10} className="w-full" />
										</Form.Item>
									</div>
									{hubTestResult ? (
										<Alert
											className="mb-4"
											showIcon
											type={hubTestResult.success ? "success" : "error"}
											message={hubTestResult.message}
											description={`耗时 ${hubTestResult.elapsedMs}ms${hubTestResult.hubVersion ? ` · 版本 ${hubTestResult.hubVersion}` : ""}`}
										/>
									) : null}
									<Space>
										<Button loading={hubTesting} onClick={() => void handleTestHubConfig()}>
											测试连接
										</Button>
										<Button type="primary" loading={hubSaving} onClick={() => void handleSaveHubConfig()}>
											保存配置
										</Button>
									</Space>
								</Form>
							</Card>
						),
					},
				]}
			/>

			<Modal
				title={editingNode ? `编辑节点 · ${editingNode.nodeCode}` : "登记计算/存储节点"}
				open={nodeModalOpen}
				onCancel={() => setNodeModalOpen(false)}
				onOk={() => void handleSaveNode()}
				confirmLoading={savingNode}
				width={860}
			>
				<Form form={nodeForm} layout="vertical">
					<div className="grid gap-x-4 md:grid-cols-3">
						<Form.Item label="节点编码" name="nodeCode" rules={[{ required: true, message: "请输入节点编码" }]}>
							<Input placeholder="例如：train-node-01" disabled={Boolean(editingNode)} />
						</Form.Item>
						<Form.Item label="节点名称" name="displayName" rules={[{ required: true, message: "请输入节点名称" }]}>
							<Input placeholder="例如：训练节点-1" />
						</Form.Item>
						<Form.Item label="节点角色" name="nodeRole" rules={[{ required: true }]}>
							<Select
								options={[
									{ label: "加速卡训练", value: "DCU_TRAINING" },
									{ label: "CPU 分析", value: "CPU_ANALYSIS" },
									{ label: "存储节点", value: "STORAGE" },
								]}
							/>
						</Form.Item>
						<Form.Item label="数据域" name="dataDomain" rules={[{ required: true }]}>
							<Select
								options={[
									{ label: "设计数据 (DESIGN)", value: "DESIGN" },
									{ label: "试验数据 (TEST)", value: "TEST" },
									{ label: "运行数据 (OPERATION)", value: "OPERATION" },
									{ label: "共享 (SHARED)", value: "SHARED" },
								]}
							/>
						</Form.Item>
						<Form.Item label="CPU 架构" name="arch" rules={[{ required: true }]}>
							<Select
								options={[
									{ label: "x86_64", value: "x86_64" },
									{ label: "arm64", value: "arm64" },
								]}
							/>
						</Form.Item>
						<Form.Item label="管理网 IP" name="mgmtIp">
							<Input placeholder="10.0.0.11" />
						</Form.Item>
						<Form.Item label="高速数据网 IP" name="dataIp100g">
							<Input placeholder="10.100.0.11" />
						</Form.Item>
						<Form.Item label="BMC 管理地址" name="bmcAddress">
							<Input placeholder="10.0.1.11（仅登记）" />
						</Form.Item>
						<Form.Item label="共享存储挂载路径" name="sharedMountPath">
							<Input placeholder="/mnt/dts-shared" />
						</Form.Item>
						<Form.Item label="CPU 型号" name="cpuModel">
							<Input placeholder="探活自动获取或手工填写" />
						</Form.Item>
						<Form.Item label="CPU 路数" name="cpuSockets">
							<InputNumber min={1} max={8} className="w-full" />
						</Form.Item>
						<Form.Item label="CPU 总核数" name="cpuCoresTotal">
							<InputNumber min={1} max={1024} className="w-full" />
						</Form.Item>
						<Form.Item label="内存总量 (GB)" name="memoryTotalGb">
							<InputNumber min={1} max={8192} className="w-full" />
						</Form.Item>
						<Form.Item label="登记加速卡数" name="expectedDcuCount">
							<InputNumber min={0} max={16} className="w-full" />
						</Form.Item>
						<Form.Item label="登记加速卡型号" name="expectedDcuModel">
							<Input placeholder="探活自动获取或手工填写" />
						</Form.Item>
						<Form.Item label="操作系统" name="osVersion">
							<Input placeholder="例如：Kylin V10 / OpenEuler / Ubuntu" />
						</Form.Item>
						<Form.Item label="加速卡驱动版本" name="driverVersion">
							<Input placeholder="探活自动获取或手工填写" />
						</Form.Item>
						<Form.Item label="加速卡运行时 / 工具包版本" name="dtkVersion">
							<Input placeholder="例如：DTK / CUDA / CANN 版本" />
						</Form.Item>
					</div>
					<Alert
						className="mb-4"
						type="info"
						showIcon
						message="填写节点 Agent 地址与 Token 后，点击“探活”将自动采集 CPU、内存、系统、磁盘、网卡、Docker 版本及加速卡信息（无需开启 Docker 2376 或配置 mTLS 证书）"
						description={
							<span className="font-mono text-xs">
								宿主机启动示例：DTS_NODE_AGENT_TOKEN=&lt;Token&gt; python3 builds/dts-node-agent/agent.py
							</span>
						}
					/>
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item label="本地存储配置" name="localStorageDesc">
							<Input placeholder="探活自动获取或手工填写（如 NVMe / SATA 配置）" />
						</Form.Item>
						<Form.Item label="网络配置" name="networkDesc">
							<Input placeholder="探活自动获取或手工填写（如 100G / 10G 网卡）" />
						</Form.Item>
						<Form.Item label="节点 Agent 地址" name="agentUrl">
							<Input placeholder="http://10.100.0.11:9108（存储节点留空）" />
						</Form.Item>
						<Form.Item
							label={`节点 Agent 访问 Token${editingNode?.agentTokenConfigured ? "（已加密保存，留空保持不变）" : "（只写不回显）"}`}
							name="agentToken"
						>
							<Input.Password placeholder="输入与目标节点 DTS_NODE_AGENT_TOKEN 一致的密钥" />
						</Form.Item>
					</div>
					<Form.Item label="备注" name="remark">
						<Input.TextArea rows={2} />
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				title={editingProfile ? `编辑规格 · ${editingProfile.profileCode}` : "新增工作台规格"}
				open={profileModalOpen}
				onCancel={() => setProfileModalOpen(false)}
				onOk={() => void handleSaveProfile()}
				confirmLoading={savingProfile}
				width={680}
			>
				<Form form={profileForm} layout="vertical">
					<div className="grid gap-x-4 md:grid-cols-2">
						<Form.Item label="规格编码" name="profileCode" rules={[{ required: true }]}>
							<Input disabled={Boolean(editingProfile)} placeholder="dcu-2" />
						</Form.Item>
						<Form.Item label="显示名称" name="displayName" rules={[{ required: true }]}>
							<Input placeholder="例如：双卡训练规格 (2 卡)" />
						</Form.Item>
						<Form.Item label="类别" name="category" rules={[{ required: true }]}>
							<Select
								options={[
									{ label: "CPU 轻量 (CPU_LITE)", value: "CPU_LITE" },
									{ label: "单卡 (DCU_SINGLE)", value: "DCU_SINGLE" },
									{ label: "多卡 (DCU_MULTI)", value: "DCU_MULTI" },
									{ label: "整机 (DCU_FULL)", value: "DCU_FULL" },
								]}
							/>
						</Form.Item>
						<Form.Item label="容器镜像 (匹配 imgversion.conf)" name="imageRef" rules={[{ required: true }]}>
							<Input placeholder="dts-jupyter-dcu:1.0.0" />
						</Form.Item>
						<Form.Item label="CPU 核数上限" name="cpuLimit">
							<InputNumber min={1} max={256} className="w-full" />
						</Form.Item>
						<Form.Item label="内存上限 (GB)" name="memoryLimitGb">
							<InputNumber min={1} max={768} className="w-full" />
						</Form.Item>
						<Form.Item label="共享内存 /dev/shm (GB)" name="shmSizeGb">
							<InputNumber min={1} max={256} className="w-full" />
						</Form.Item>
						<Form.Item label="加速卡数 (0～8)" name="dcuCount">
							<InputNumber min={0} max={8} className="w-full" />
						</Form.Item>
						<Form.Item label="空闲回收 (分钟)" name="idleTimeoutMinutes">
							<InputNumber min={5} max={1440} className="w-full" />
						</Form.Item>
						<Form.Item label="排序权重" name="sortOrder">
							<InputNumber min={0} max={999} className="w-full" />
						</Form.Item>
						<Form.Item label="启用调试能力 (SYS_PTRACE)" name="debugCapabilities" valuePropName="checked">
							<Switch />
						</Form.Item>
						<Form.Item label="启用" name="enabled" valuePropName="checked">
							<Switch />
						</Form.Item>
					</div>
				</Form>
			</Modal>

			<Drawer
				title={detailNode ? `节点详情 · ${detailNode.displayName}` : "节点详情"}
				open={Boolean(detailNode)}
				onClose={() => setDetailNodeId(null)}
				width={860}
				extra={
					detailNode ? (
						<Space>
							<Button size="small" loading={probingId === detailNode.id} onClick={() => void handleProbeNode(detailNode)}>
								一键探活
							</Button>
							{detailNode.adminStatus !== "RETIRED" ? (
								<Button size="small" icon={<Wrench className="h-3.5 w-3.5" />} onClick={() => void handleToggleMaintenance(detailNode)}>
									{detailNode.adminStatus === "MAINTENANCE" ? "退出维护" : "进入维护"}
								</Button>
							) : null}
							{detailNode.adminStatus !== "RETIRED" ? (
								<Popconfirm title="退役不可逆，确认该节点无未释放分配并退役？" onConfirm={() => void handleRetireNode(detailNode)}>
									<Button size="small" danger>
										退役节点
									</Button>
								</Popconfirm>
							) : null}
						</Space>
					) : null
				}
			>
				{detailNode ? (
					<div className="space-y-5">
						{detailNode.lastProbeError ? (
							<Alert type="warning" showIcon message="最近探活告警" description={detailNode.lastProbeError} />
						) : null}
						<Descriptions bordered size="small" column={2}>
							<Descriptions.Item label="节点编码">{detailNode.nodeCode}</Descriptions.Item>
							<Descriptions.Item label="角色 / 数据域">
								{ROLE_LABELS[detailNode.nodeRole]} / {DOMAIN_LABELS[detailNode.dataDomain]}
							</Descriptions.Item>
							<Descriptions.Item label="管理态 / 健康态">
								<Tag color={adminStatusColor(detailNode.adminStatus)}>{detailNode.adminStatus}</Tag>
								<Tag color={healthColor(detailNode.healthStatus)}>{detailNode.healthStatus}</Tag>
							</Descriptions.Item>
							<Descriptions.Item label="管理网 / 100G 数据网">
								{detailNode.mgmtIp || "-"} / {detailNode.dataIp100g || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="CPU">
								{detailNode.cpuModel || "-"} × {detailNode.cpuSockets ?? "-"}（{detailNode.cpuCoresTotal ?? "-"} 核 / {detailNode.arch}）
							</Descriptions.Item>
							<Descriptions.Item label="内存">{detailNode.memoryTotalGb ? `${detailNode.memoryTotalGb} GB` : "-"}</Descriptions.Item>
							<Descriptions.Item label="系统 / Docker">
								{detailNode.osVersion || "-"} / {detailNode.dockerVersion || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="驱动 / DTK">
								{detailNode.driverVersion || "-"} / {detailNode.dtkVersion || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="节点 Agent" span={2}>
								{detailNode.agentUrl || "未配置（手工档案）"}{" "}
								{detailNode.agentTokenConfigured ? <Tag color="green">Token 已加密保存</Tag> : null}
							</Descriptions.Item>
							<Descriptions.Item label="共享存储挂载" span={2}>
								{detailNode.sharedMountPath || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="本地存储" span={2}>
								{detailNode.localStorageDesc || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="网络硬件" span={2}>
								{detailNode.networkDesc || "-"}
							</Descriptions.Item>
							<Descriptions.Item label="最近探活">{formatDateTime(detailNode.lastProbeAt)}</Descriptions.Item>
							<Descriptions.Item label="最近成功">{formatDateTime(detailNode.lastProbeOkAt)}</Descriptions.Item>
						</Descriptions>

						{detailNode.nodeRole === "DCU_TRAINING" || detailNode.accelerators.length > 0 ? (
							<div>
								<div className="mb-2 flex items-center justify-between">
									<h3 className="font-semibold">
										加速卡状态矩阵（空闲 {detailNode.freeDcuCount} / 健康 {detailNode.healthyDcuCount} / 总计{" "}
										{detailNode.totalDcuCount}）
									</h3>
									<Tooltip title="显存、利用率、温度与功耗由节点 Agent 实时采集并短时缓存">
										<span className="text-xs text-muted-foreground">
											指标采集：{formatDateTime(detailNode.metricsCollectedAt)}
											{detailNode.metricsStale ? <Tag color="gold" className="ml-2">指标已过期</Tag> : null}
										</span>
									</Tooltip>
								</div>
								{detailNode.accelerators.length > 0 ? (
									<div className="grid gap-3 md:grid-cols-2">{detailNode.accelerators.map(renderAcceleratorCard)}</div>
								) : (
									<Empty description="暂无加速卡记录，请先配置卡数或执行探活" />
								)}
							</div>
						) : null}
					</div>
				) : null}
			</Drawer>
		</div>
	);
}
