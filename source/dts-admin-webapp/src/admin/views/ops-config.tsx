import { useState } from "react";
import { useQuery, useQueryClient, useMutation } from "@tanstack/react-query";
import { adminApi } from "@/admin/api/adminApi";
import {
	KeycloakUserService,
	type RealmSecurityPolicy,
	type RealmSecurityPolicyBaseline,
	type UpdateRealmSecurityPolicyPayload,
} from "@/api/services/keycloakService";
import type { DeptCodeUnificationReport, OpsConfigItem } from "@/admin/types";
import { Card, CardContent } from "@/ui/card";
import { Button, Modal } from "antd";
import { Input } from "@/ui/input";
import { Switch } from "@/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import { Badge } from "@/ui/badge";
import { Label } from "@/ui/label";
import { toast } from "sonner";
import { Settings, ToggleLeft, Shield, Database, Plug, RefreshCw, Lock, Pencil, Check, X, RotateCcw, ChevronDown, ChevronRight, FileSearch } from "lucide-react";

interface OpsConfigCategory {
	key: string;
	label: string;
	items: OpsConfigItem[];
}

interface OpsConfigGroup {
	groupKey: string;
	groupLabel: string;
	groupOrder: number;
	items: OpsConfigItem[];
}

const CATEGORY_ICONS: Record<string, React.ReactNode> = {
	FEATURE_TOGGLE: <ToggleLeft className="h-4 w-4" />,
	SECURITY: <Shield className="h-4 w-4" />,
	DATABASE: <Database className="h-4 w-4" />,
	INTEGRATION: <Plug className="h-4 w-4" />,
	SYSTEM: <Settings className="h-4 w-4" />,
};

const SCOPE_LABELS: Record<string, string> = {
	RUNTIME: "运行期",
	RUNTIME_RESTART: "重启生效",
	BOOTSTRAP: "启动期",
};

const DEFAULT_KEYCLOAK_SECURITY_BASELINE: Required<RealmSecurityPolicyBaseline> = {
	passwordPolicy:
		"length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername",
	bruteForceProtected: true,
	permanentLockout: false,
	failureFactor: 5,
	waitIncrementSeconds: 900,
	maxFailureWaitSeconds: 1800,
	maxDeltaTimeSeconds: 43200,
};

interface RealmSecurityPolicyFormState {
	passwordPolicy: string;
	bruteForceProtected: boolean;
	permanentLockout: boolean;
	failureFactor: string;
	waitIncrementSeconds: string;
	maxFailureWaitSeconds: string;
	maxDeltaTimeSeconds: string;
}

function formatSecondsDuration(seconds: unknown): string {
	const num = Number(seconds);
	if (!Number.isFinite(num) || num <= 0) {
		return "--";
	}
	if (num >= 3600 && num % 3600 === 0) {
		return `${num} 秒（${num / 3600} 小时）`;
	}
	if (num >= 60) {
		return `${num} 秒（${Math.round(num / 60)} 分钟）`;
	}
	return `${num} 秒`;
}

function parseIntegerInRange(raw: string, min: number, max: number): number | null {
	const trimmed = raw.trim();
	if (!/^\d+$/.test(trimmed)) {
		return null;
	}
	const value = Number(trimmed);
	if (!Number.isSafeInteger(value) || value < min || value > max) {
		return null;
	}
	return value;
}

function extractErrorMessage(error: unknown, fallback: string): string {
	const anyError = error as any;
	return anyError?.response?.data?.message || anyError?.message || fallback;
}

function buildGroups(items: OpsConfigItem[]): OpsConfigGroup[] {
	const groups = new Map<string, OpsConfigGroup>();
	for (const item of items) {
		const groupKey = item.groupKey || "ungrouped";
		const groupLabel = item.groupLabel || "未分组";
		const groupOrder = item.groupOrder ?? 999;
		if (!groups.has(groupKey)) {
			groups.set(groupKey, { groupKey, groupLabel, groupOrder, items: [] });
		}
		groups.get(groupKey)?.items.push(item);
	}
	return Array.from(groups.values())
		.map((group) => ({
			...group,
			items: group.items.sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0)),
		}))
		.sort((a, b) => a.groupOrder - b.groupOrder);
}

export default function OpsConfigView() {
	const queryClient = useQueryClient();
	const [activeTab, setActiveTab] = useState("FEATURE_TOGGLE");
	const [deptPanelOpen, setDeptPanelOpen] = useState(false);
	const [policyModalOpen, setPolicyModalOpen] = useState(false);
	const [policyForm, setPolicyForm] = useState<RealmSecurityPolicyFormState>({
		passwordPolicy: DEFAULT_KEYCLOAK_SECURITY_BASELINE.passwordPolicy,
		bruteForceProtected: DEFAULT_KEYCLOAK_SECURITY_BASELINE.bruteForceProtected,
		permanentLockout: DEFAULT_KEYCLOAK_SECURITY_BASELINE.permanentLockout,
		failureFactor: String(DEFAULT_KEYCLOAK_SECURITY_BASELINE.failureFactor),
		waitIncrementSeconds: String(DEFAULT_KEYCLOAK_SECURITY_BASELINE.waitIncrementSeconds),
		maxFailureWaitSeconds: String(DEFAULT_KEYCLOAK_SECURITY_BASELINE.maxFailureWaitSeconds),
		maxDeltaTimeSeconds: String(DEFAULT_KEYCLOAK_SECURITY_BASELINE.maxDeltaTimeSeconds),
	});

	const { data, isLoading, refetch } = useQuery({
		queryKey: ["admin", "ops-configs"],
		queryFn: adminApi.getOpsConfigs,
	});

	const {
		data: deptReport,
		isFetching: deptReportLoading,
		refetch: refetchDeptReport,
	} = useQuery<DeptCodeUnificationReport>({
		queryKey: ["admin", "dept-code-unification-report"],
		queryFn: adminApi.getDeptCodeUnificationReport,
		enabled: deptPanelOpen,
	});

	const { data: realmSecurityPolicy, isFetching: realmPolicyLoading } = useQuery<RealmSecurityPolicy>({
		queryKey: ["admin", "keycloak-realm-security-policy"],
		queryFn: () =>
			KeycloakUserService.getRealmSecurityPolicy().catch(
				() =>
					({
						readbackVerified: false,
						compliant: false,
						nonCompliantReasons: ["未能从 Keycloak 读取到真实 Realm 策略"],
					}) as RealmSecurityPolicy,
			),
		enabled: activeTab === "SECURITY",
	});

	const updateRealmPolicyMutation = useMutation({
		mutationFn: (payload: UpdateRealmSecurityPolicyPayload) =>
			KeycloakUserService.updateRealmSecurityPolicy(payload),
		onSuccess: (updated) => {
			if (updated && typeof updated === "object") {
				queryClient.setQueryData(["admin", "keycloak-realm-security-policy"], updated);
			}
			queryClient.invalidateQueries({ queryKey: ["admin", "keycloak-realm-security-policy"] });
			if (updated?.readbackVerified === true && updated?.compliant === true) {
				toast.success("Keycloak Realm 安全策略已更新并符合协议基线");
				setPolicyModalOpen(false);
			} else if (updated?.readbackVerified === true) {
				const reasons = Array.isArray(updated?.nonCompliantReasons)
					? updated.nonCompliantReasons.filter((item): item is string => typeof item === "string" && item.trim().length > 0)
					: [];
				toast.warning(
					reasons.length > 0
						? `Keycloak Realm 安全策略已写入，但仍不符合协议基线：${reasons[0]}`
						: "Keycloak Realm 安全策略已写入，但仍不符合协议基线",
				);
				setPolicyModalOpen(false);
			} else {
				toast.error("策略已提交，但未能从 Keycloak 读回核实，请刷新确认运行态配置");
			}
		},
		onError: (error) => {
			toast.error(extractErrorMessage(error, "更新 Keycloak Realm 安全策略失败"));
		},
	});

	const effectiveBaseline: Required<RealmSecurityPolicyBaseline> = {
		passwordPolicy:
			realmSecurityPolicy?.baselinePolicy?.passwordPolicy || DEFAULT_KEYCLOAK_SECURITY_BASELINE.passwordPolicy,
		bruteForceProtected:
			realmSecurityPolicy?.baselinePolicy?.bruteForceProtected ?? DEFAULT_KEYCLOAK_SECURITY_BASELINE.bruteForceProtected,
		permanentLockout:
			realmSecurityPolicy?.baselinePolicy?.permanentLockout ?? DEFAULT_KEYCLOAK_SECURITY_BASELINE.permanentLockout,
		failureFactor:
			realmSecurityPolicy?.baselinePolicy?.failureFactor ?? DEFAULT_KEYCLOAK_SECURITY_BASELINE.failureFactor,
		waitIncrementSeconds:
			realmSecurityPolicy?.baselinePolicy?.waitIncrementSeconds ?? DEFAULT_KEYCLOAK_SECURITY_BASELINE.waitIncrementSeconds,
		maxFailureWaitSeconds:
			realmSecurityPolicy?.baselinePolicy?.maxFailureWaitSeconds ??
			DEFAULT_KEYCLOAK_SECURITY_BASELINE.maxFailureWaitSeconds,
		maxDeltaTimeSeconds:
			realmSecurityPolicy?.baselinePolicy?.maxDeltaTimeSeconds ?? DEFAULT_KEYCLOAK_SECURITY_BASELINE.maxDeltaTimeSeconds,
	};

	const isRealmPolicyReadbackVerified = realmSecurityPolicy?.readbackVerified === true;
	const isRealmPolicyReadbackFailed = realmSecurityPolicy?.readbackVerified === false;
	const hasRealmPolicy = Boolean(isRealmPolicyReadbackVerified && realmSecurityPolicy?.realm);
	const isRealmPolicyCompliant = Boolean(isRealmPolicyReadbackVerified && realmSecurityPolicy?.compliant === true);
	const realmPolicyNonCompliantReasons = Array.isArray(realmSecurityPolicy?.nonCompliantReasons)
		? realmSecurityPolicy.nonCompliantReasons.filter(
				(reason): reason is string => typeof reason === "string" && reason.trim().length > 0,
			)
		: [];

	const handleApplyBaselinePolicy = () => {
		Modal.confirm({
			title: "确认一键应用协议安全基线？",
			content: (
				<div className="space-y-2 text-xs">
					<p>将把当前 Keycloak Realm 的口令复杂度与防爆破锁定参数更新为 D-06 协议基线：</p>
					<ul className="list-disc pl-4 space-y-1 text-muted-foreground">
						<li>口令规则：{effectiveBaseline.passwordPolicy}</li>
						<li>
							防爆破保护：启用，连续失败 {effectiveBaseline.failureFactor} 次锁定，临时锁定（不永久锁死）
						</li>
						<li>
							锁定窗口：递增 {Math.round(effectiveBaseline.waitIncrementSeconds / 60)} 分钟 / 上限{" "}
							{Math.round(effectiveBaseline.maxFailureWaitSeconds / 60)} 分钟 / 计数窗口{" "}
							{Math.round(effectiveBaseline.maxDeltaTimeSeconds / 3600)} 小时
						</li>
					</ul>
					<p className="text-amber-700 font-medium">
						注意：修改口令策略仅影响后续新设/改密，不强制踢出当前已登录会话。
					</p>
				</div>
			),
			okText: "确认应用",
			cancelText: "取消",
			onOk: () => updateRealmPolicyMutation.mutateAsync({ useBaseline: true }).catch(() => undefined),
		});
	};

	const handleOpenCustomPolicyModal = () => {
		setPolicyForm({
			passwordPolicy:
				typeof realmSecurityPolicy?.passwordPolicy === "string"
					? realmSecurityPolicy.passwordPolicy
					: effectiveBaseline.passwordPolicy,
			bruteForceProtected:
				typeof realmSecurityPolicy?.bruteForceProtected === "boolean"
					? realmSecurityPolicy.bruteForceProtected
					: effectiveBaseline.bruteForceProtected,
			permanentLockout:
				typeof realmSecurityPolicy?.permanentLockout === "boolean"
					? realmSecurityPolicy.permanentLockout
					: effectiveBaseline.permanentLockout,
			failureFactor: String(realmSecurityPolicy?.failureFactor ?? effectiveBaseline.failureFactor),
			waitIncrementSeconds: String(realmSecurityPolicy?.waitIncrementSeconds ?? effectiveBaseline.waitIncrementSeconds),
			maxFailureWaitSeconds: String(
				realmSecurityPolicy?.maxFailureWaitSeconds ?? effectiveBaseline.maxFailureWaitSeconds,
			),
			maxDeltaTimeSeconds: String(realmSecurityPolicy?.maxDeltaTimeSeconds ?? effectiveBaseline.maxDeltaTimeSeconds),
		});
		setPolicyModalOpen(true);
	};

	const handleFillBaselineInForm = () => {
		setPolicyForm({
			passwordPolicy: effectiveBaseline.passwordPolicy,
			bruteForceProtected: effectiveBaseline.bruteForceProtected,
			permanentLockout: effectiveBaseline.permanentLockout,
			failureFactor: String(effectiveBaseline.failureFactor),
			waitIncrementSeconds: String(effectiveBaseline.waitIncrementSeconds),
			maxFailureWaitSeconds: String(effectiveBaseline.maxFailureWaitSeconds),
			maxDeltaTimeSeconds: String(effectiveBaseline.maxDeltaTimeSeconds),
		});
	};

	const handleSubmitCustomPolicy = () => {
		const failureFactor = parseIntegerInRange(policyForm.failureFactor, 1, 20);
		if (failureFactor === null) {
			toast.error("最大连续失败次数必须为 1 到 20 之间的整数");
			return;
		}
		const waitIncrementSeconds = parseIntegerInRange(policyForm.waitIncrementSeconds, 60, 86400);
		if (waitIncrementSeconds === null) {
			toast.error("锁定递增等待时长必须为 60 到 86400 秒之间的整数");
			return;
		}
		const maxFailureWaitSeconds = parseIntegerInRange(policyForm.maxFailureWaitSeconds, 60, 86400);
		if (maxFailureWaitSeconds === null) {
			toast.error("最大锁定等待时长必须为 60 到 86400 秒之间的整数");
			return;
		}
		const maxDeltaTimeSeconds = parseIntegerInRange(policyForm.maxDeltaTimeSeconds, 60, 86400);
		if (maxDeltaTimeSeconds === null) {
			toast.error("失败计数窗口必须为 60 到 86400 秒之间的整数");
			return;
		}
		const payload: UpdateRealmSecurityPolicyPayload = {
			passwordPolicy: policyForm.passwordPolicy.trim(),
			bruteForceProtected: policyForm.bruteForceProtected,
			permanentLockout: policyForm.permanentLockout,
			failureFactor,
			waitIncrementSeconds,
			maxFailureWaitSeconds,
			maxDeltaTimeSeconds,
		};
		Modal.confirm({
			title: "确认保存自定义安全策略？",
			content: (
				<div className="space-y-2 text-xs">
					<p>确认将自定义口令与防爆破策略写入当前 Keycloak Realm？</p>
					<p className="text-amber-700 font-medium">
						注意：修改口令策略仅影响后续新设/改密，不强制踢出当前已登录会话。
					</p>
				</div>
			),
			okText: "确认保存",
			cancelText: "取消",
			onOk: () => updateRealmPolicyMutation.mutateAsync(payload).catch(() => undefined),
		});
	};

	const categories: OpsConfigCategory[] = data?.categories || [];
	const total = data?.total || 0;

	const toggleMutation = useMutation({
		mutationFn: ({ key, enabled }: { key: string; enabled: boolean }) =>
			adminApi.toggleFeature(key, enabled),
		onSuccess: (_, variables) => {
			toast.success(variables.enabled ? "功能已启用" : "功能已禁用");
			queryClient.invalidateQueries({ queryKey: ["admin", "ops-configs"] });
		},
		onError: (error) => {
			toast.error(extractErrorMessage(error, "操作失败，请稍后再试"));
		},
	});

	const updateMutation = useMutation({
		mutationFn: ({ key, value }: { key: string; value: string; restartRequired?: boolean }) =>
			adminApi.updateOpsConfig(key, value),
		onSuccess: (_, variables) => {
			if (variables?.restartRequired) {
				toast.success("配置已保存，需重启相关服务后生效");
			} else {
				toast.success("配置已保存");
			}
			queryClient.invalidateQueries({ queryKey: ["admin", "ops-configs"] });
		},
		onError: (error) => {
			toast.error(extractErrorMessage(error, "保存失败，请稍后再试"));
		},
	});

	const handleToggle = (item: OpsConfigItem) => {
		if (!item.editable) {
			toast.error("该配置项不可编辑");
			return;
		}
		if (item.scope === "BOOTSTRAP") {
			toast.error("该配置项属于启动期参数，请在 .env/compose 中维护");
			return;
		}
		if (item.restartRequired) {
			const ok = window.confirm("该配置切换后需重启相关服务才能生效，确认继续？");
			if (!ok) return;
		}
		const currentValue = item.value === "true";
		toggleMutation.mutate({ key: item.key, enabled: !currentValue });
	};

	const handleUpdate = (item: OpsConfigItem, newValue: string) => {
		if (!item.editable) {
			toast.error("该配置项不可编辑");
			return;
		}
		if (item.scope === "BOOTSTRAP") {
			toast.error("该配置项属于启动期参数，请在 .env/compose 中维护");
			return;
		}
		if (item.restartRequired) {
			const ok = window.confirm("该配置修改后需重启相关服务才能生效，确认继续？");
			if (!ok) return;
		}
		updateMutation.mutate({ key: item.key, value: newValue, restartRequired: item.restartRequired === true });
	};

	const formatValue = (item: OpsConfigItem): string => {
		if (item.sensitive) {
			return "••••••••";
		}
		if (item.dataType === "BOOLEAN") {
			return item.value === "true" ? "启用" : "禁用";
		}
		if (item.dataType === "JSON") {
			try {
				return JSON.stringify(JSON.parse(item.value), null, 2);
			} catch {
				return item.value || "--";
			}
		}
		return item.value || "--";
	};

	if (isLoading) {
		return (
			<div className="flex items-center justify-center h-64">
				<RefreshCw className="h-6 w-6 animate-spin text-muted-foreground" />
			</div>
		);
	}

	return (
		<div className="space-y-6">
			{/* Header */}
			<div className="flex items-center justify-between">
				<div>
					<h1 className="text-2xl font-semibold">运维配置</h1>
					<p className="text-muted-foreground mt-1">
						共 {total} 项配置，敏感信息已脱敏显示
					</p>
				</div>
				<Button type="default" size="small" onClick={() => refetch()}>
					<RefreshCw className="h-4 w-4 mr-2" />
					刷新
				</Button>
			</div>

			{/* Dept Code Unification Read-Only Status & Conflict Preview Card (V225-F5 / S3) */}
			<Card>
				<CardContent className="py-4">
					<div className="flex flex-wrap items-center justify-between gap-2">
						<div className="flex items-center gap-2">
							<Button
								type="text"
								size="small"
								onClick={() => setDeptPanelOpen((prev) => !prev)}
							>
								{deptPanelOpen ? <ChevronDown className="h-4 w-4" /> : <ChevronRight className="h-4 w-4" />}
							</Button>
							<FileSearch className="h-4 w-4 text-primary" />
							<span className="font-semibold">全平台统一部门编码状态（DEPT_CODE_UNIFIED）</span>
							<Badge
								variant={
									deptReport?.unificationMode === "COMPLETE"
										? "default"
										: deptReport?.unificationMode === "MIGRATING"
											? "outline"
											: "secondary"
								}
							>
								{deptReport?.unificationMode || "点击预览查看"}
							</Badge>
							{deptReport?.lastBatchId && (
								<span className="text-xs text-muted-foreground font-mono">
									最近批次: {deptReport.lastBatchId}
								</span>
							)}
						</div>
						<Button
							type="default"
							size="small"
							loading={deptReportLoading}
							onClick={() => {
								if (!deptPanelOpen) {
									setDeptPanelOpen(true);
								} else {
									refetchDeptReport();
								}
							}}
						>
							<FileSearch className="h-4 w-4 mr-1" />
							预览只读冲突报告
						</Button>
					</div>

					{deptPanelOpen && (
						<div className="mt-4 space-y-3 border-t pt-3">
							{deptReportLoading && !deptReport && (
								<div className="text-sm text-muted-foreground">正在只读扫描组织与账号部门编码...</div>
							)}
							{deptReport && (
								<>
									<div className="grid grid-cols-2 md:grid-cols-5 gap-2 text-xs">
										<div className="rounded border p-2">
											<div className="text-muted-foreground">组织 / 账号总数</div>
											<div className="mt-1 font-semibold text-sm">
												{deptReport.summary.totalOrganizations} / {deptReport.summary.totalUsers}
											</div>
										</div>
										<div className="rounded border p-2">
											<div className="text-muted-foreground">阻断冲突</div>
											<div className={`mt-1 font-semibold text-sm ${deptReport.summary.blockingConflicts > 0 ? "text-red-600" : "text-green-600"}`}>
												{deptReport.summary.blockingConflicts}
											</div>
										</div>
										<div className="rounded border p-2">
											<div className="text-muted-foreground">缺码 / 重复组织</div>
											<div className="mt-1 font-semibold text-sm">
												{deptReport.summary.missingOrgDeptCodes} / {deptReport.summary.duplicateOrgDeptCodes}
											</div>
										</div>
										<div className="rounded border p-2">
											<div className="text-muted-foreground">ID 重号 / 待转旧 ID</div>
											<div className="mt-1 font-semibold text-sm">
												{deptReport.summary.numericIdCollisions} / {deptReport.summary.convertibleLegacyUserDepts}
											</div>
										</div>
										<div className="rounded border p-2">
											<div className="text-muted-foreground">院停用但 DTS 启用</div>
											<div className="mt-1 font-semibold text-sm">
												{deptReport.summary.mdmDisabledDtsEnabledUsers}
											</div>
										</div>
									</div>

									{deptReport.conflicts && deptReport.conflicts.length > 0 ? (
										<div className="max-h-60 overflow-auto rounded border">
											<table className="w-full text-xs">
												<thead className="bg-muted text-left">
													<tr>
														<th className="p-2">级别</th>
														<th className="p-2">类别</th>
														<th className="p-2">表 / 主键</th>
														<th className="p-2">当前值</th>
														<th className="p-2">说明</th>
													</tr>
												</thead>
												<tbody>
													{deptReport.conflicts.slice(0, 50).map((item, idx) => (
														<tr key={`${item.tableName}-${item.rowPk}-${item.category}-${idx}`} className="border-t">
															<td className="p-2">
																<Badge variant={item.severity === "BLOCKING" ? "destructive" : "secondary"}>
																	{item.severity}
																</Badge>
															</td>
															<td className="p-2 font-mono">{item.category}</td>
															<td className="p-2 font-mono">
																{item.tableName}#{item.rowPk}
															</td>
															<td className="p-2 font-mono">{item.currentValue || "--"}</td>
															<td className="p-2">{item.reason}</td>
														</tr>
													))}
												</tbody>
											</table>
										</div>
									) : (
										<div className="text-sm text-green-700">
											只读盘点完成：当前未发现部门编码冲突或待转换旧 ID。
										</div>
									)}
									<div className="text-xs text-muted-foreground">
										只读预览不会修改任何数据；正式迁移、按行回退与切换 COMPLETE 请通过运维脚本{" "}
										<code className="font-mono">bin/dts-dept-code-unify.sh</code> 在维护窗口执行。
									</div>
								</>
							)}
						</div>
					)}
				</CardContent>
			</Card>

			{/* Category Tabs */}
			<Tabs value={activeTab} onValueChange={setActiveTab}>
				<TabsList className="grid w-full grid-cols-5">
					{categories.map((cat) => (
						<TabsTrigger key={cat.key} value={cat.key} className="flex items-center gap-2">
							{CATEGORY_ICONS[cat.key]}
							<span className="hidden sm:inline">{cat.label}</span>
							<Badge variant="secondary" className="ml-1">
								{cat.items.length}
							</Badge>
						</TabsTrigger>
					))}
				</TabsList>

				{categories.map((cat) => (
					<TabsContent key={cat.key} value={cat.key} className="mt-6">
						<div className="grid gap-4">
							{cat.key === "SECURITY" && (
								<Card>
									<CardContent className="py-4 space-y-4">
										<div className="flex flex-wrap items-center justify-between gap-2">
											<div className="flex flex-wrap items-center gap-2">
												<Shield className="h-4 w-4 text-primary" />
												<h3 className="font-semibold">身份认证口令与登录失败保护策略（Keycloak Realm）</h3>
												{realmSecurityPolicy?.realm && (
													<Badge variant="outline">{realmSecurityPolicy.realm}</Badge>
												)}
												{realmPolicyLoading && !realmSecurityPolicy ? (
													<Badge variant="secondary">读取中</Badge>
												) : isRealmPolicyReadbackFailed ? (
													<Badge variant="warning">读回校验失败/未核实</Badge>
												) : !hasRealmPolicy ? (
													<Badge variant="secondary">{realmPolicyLoading ? "读取中" : "待确认"}</Badge>
												) : isRealmPolicyCompliant ? (
													<Badge variant="success">已合规</Badge>
												) : (
													<Badge variant="destructive">未加固</Badge>
												)}
												{hasRealmPolicy && (
													<Badge variant={realmSecurityPolicy?.bruteForceProtected === true ? "default" : "warning"}>
														{realmSecurityPolicy?.bruteForceProtected === true ? "防爆破已启用" : "防爆破未启用"}
													</Badge>
												)}
											</div>
											<div className="flex flex-wrap items-center gap-2">
												<Button
													type="primary"
													size="small"
													loading={updateRealmPolicyMutation.isPending}
													onClick={handleApplyBaselinePolicy}
												>
													一键应用协议基线
												</Button>
												<Button
													type="default"
													size="small"
													disabled={updateRealmPolicyMutation.isPending}
													onClick={handleOpenCustomPolicyModal}
												>
													自定义策略
												</Button>
											</div>
										</div>
										{isRealmPolicyReadbackFailed && (
											<div className="rounded border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-800 space-y-1">
												<div className="font-medium">
													读回校验失败/未核实：未能从 Keycloak 读取到真实 Realm 策略，当前状态不可视为合规。
												</div>
												{realmPolicyNonCompliantReasons.length > 0 && (
													<ul className="list-disc pl-4 space-y-0.5">
														{realmPolicyNonCompliantReasons.map((reason, idx) => (
															<li key={`kc-readback-reason-${idx}`}>{reason}</li>
														))}
													</ul>
												)}
											</div>
										)}
										{hasRealmPolicy && !isRealmPolicyCompliant && realmPolicyNonCompliantReasons.length > 0 && (
											<div className="rounded border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-800 space-y-1">
												<div className="font-medium">
													未满足协议基线的检查项（共 {realmPolicyNonCompliantReasons.length} 项）：
												</div>
												<ul className="list-disc pl-4 space-y-0.5">
													{realmPolicyNonCompliantReasons.map((reason, idx) => (
														<li key={`kc-policy-reason-${idx}`}>{reason}</li>
													))}
												</ul>
											</div>
										)}
										<div className="grid grid-cols-1 md:grid-cols-3 gap-3 text-sm">
											<div className="rounded border p-3 space-y-2">
												<div className="text-xs text-muted-foreground">口令复杂度策略（当前生效）</div>
												<div className="font-mono text-xs break-all">
													{hasRealmPolicy
														? realmSecurityPolicy?.passwordPolicy || "未配置（空策略，存在弱口令风险）"
														: "未读取到策略（请检查 Keycloak 连通性）"}
												</div>
												<div className="border-t pt-2">
													<div className="text-xs text-muted-foreground">协议基线要求</div>
													<div className="mt-1 font-mono text-xs text-muted-foreground break-all">
														{effectiveBaseline.passwordPolicy}
													</div>
												</div>
											</div>
											<div className="rounded border p-3 space-y-2">
												<div className="text-xs text-muted-foreground">防爆破保护与失败阈值（当前生效）</div>
												<div className="space-y-1 text-xs">
													<div>
														防爆破开关：
														<span
															className={`font-semibold ${
																hasRealmPolicy && realmSecurityPolicy?.bruteForceProtected === true
																	? "text-green-600"
																	: "text-red-600"
															}`}
														>
															{hasRealmPolicy
																? realmSecurityPolicy?.bruteForceProtected === true
																	? "已启用"
																	: realmSecurityPolicy?.bruteForceProtected === false
																		? "未启用"
																		: "未配置"
																: "--"}
														</span>
													</div>
													<div>
														最大连续失败次数：
														<span className="font-semibold">
															{hasRealmPolicy ? (realmSecurityPolicy?.failureFactor ?? "--") : "--"} 次
														</span>
													</div>
													<div>
														永久锁定：
														<span className="font-semibold">
															{hasRealmPolicy
																? typeof realmSecurityPolicy?.permanentLockout === "boolean"
																	? realmSecurityPolicy.permanentLockout
																		? "是"
																		: "否（临时锁定）"
																	: "未配置"
																: "--"}
														</span>
													</div>
												</div>
												<div className="border-t pt-2 text-xs text-muted-foreground">
													协议基线：启用防爆破，连续失败 &le; {effectiveBaseline.failureFactor} 次触发临时锁定
												</div>
											</div>
											<div className="rounded border p-3 space-y-2">
												<div className="text-xs text-muted-foreground">锁定等待与计数窗口（当前生效）</div>
												<div className="space-y-1 text-xs">
													<div>
														递增锁定等待：
														<span className="font-semibold">
															{formatSecondsDuration(realmSecurityPolicy?.waitIncrementSeconds)}
														</span>
													</div>
													<div>
														最大锁定等待：
														<span className="font-semibold">
															{formatSecondsDuration(realmSecurityPolicy?.maxFailureWaitSeconds)}
														</span>
													</div>
													<div>
														失败计数窗口：
														<span className="font-semibold">
															{formatSecondsDuration(realmSecurityPolicy?.maxDeltaTimeSeconds)}
														</span>
													</div>
												</div>
												<div className="border-t pt-2 text-xs text-muted-foreground">
													协议基线：{formatSecondsDuration(effectiveBaseline.waitIncrementSeconds)} /{" "}
													{formatSecondsDuration(effectiveBaseline.maxFailureWaitSeconds)} /{" "}
													{formatSecondsDuration(effectiveBaseline.maxDeltaTimeSeconds)}
												</div>
											</div>
										</div>
										<div className="text-xs text-muted-foreground">
											提示：修改口令策略仅影响后续新设/改密，不强制踢出当前已登录会话；存量环境亦可通过{" "}
											<code className="font-mono">bin/dts-keycloak-apply-security-policy.sh</code> 执行幂等加固。
										</div>
									</CardContent>
								</Card>
							)}
							{buildGroups(cat.items).map((group) => {
								const restartCount = group.items.filter((item) => item.restartRequired).length;
								const sensitiveCount = group.items.filter((item) => item.sensitive).length;
								return (
									<Card key={group.groupKey}>
										<CardContent className="py-4">
											<div className="flex items-center justify-between mb-3">
												<div className="flex items-center gap-2">
													<h3 className="font-semibold">{group.groupLabel}</h3>
													<Badge variant="secondary">{group.items.length}</Badge>
												</div>
												<div className="flex items-center gap-2">
													{restartCount > 0 && <Badge variant="outline">需重启 {restartCount}</Badge>}
													{sensitiveCount > 0 && <Badge variant="outline">敏感 {sensitiveCount}</Badge>}
												</div>
											</div>
											<div className="grid gap-3">
												{group.items.map((item) => (
													<ConfigItemCard
														key={item.id}
														item={item}
														onToggle={handleToggle}
														onUpdate={handleUpdate}
														formatValue={formatValue}
														isSaving={updateMutation.isPending || toggleMutation.isPending}
													/>
												))}
											</div>
										</CardContent>
									</Card>
								);
							})}
							{cat.items.length === 0 && (
								<Card>
									<CardContent className="py-8 text-center text-muted-foreground">
										暂无 {cat.label} 配置
									</CardContent>
								</Card>
							)}
						</div>
					</TabsContent>
				))}
			</Tabs>

			{/* Custom Keycloak Realm Security Policy Modal */}
			<Modal
				title="自定义 Keycloak Realm 安全策略"
				open={policyModalOpen}
				onCancel={() => setPolicyModalOpen(false)}
				onOk={handleSubmitCustomPolicy}
				confirmLoading={updateRealmPolicyMutation.isPending}
				okText="保存并应用"
				cancelText="取消"
				width={640}
			>
				<div className="space-y-4 py-2">
					<div className="rounded border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-800">
						修改口令策略仅影响后续新设/改密，不强制踢出当前已登录会话。
					</div>
					<div className="space-y-1.5">
						<div className="flex items-center justify-between">
							<Label className="text-xs font-medium">口令复杂度策略（Keycloak passwordPolicy）</Label>
							<Button type="link" size="small" onClick={handleFillBaselineInForm}>
								填入协议基线
							</Button>
						</div>
						<textarea
							rows={3}
							className="w-full rounded border border-input bg-background px-3 py-2 font-mono text-xs focus:outline-none focus:ring-2 focus:ring-ring"
							value={policyForm.passwordPolicy}
							onChange={(e) => setPolicyForm((prev) => ({ ...prev, passwordPolicy: e.target.value }))}
							placeholder={effectiveBaseline.passwordPolicy}
						/>
						<div className="text-xs text-muted-foreground">
							协议基线要求 length(&gt;=10)、upperCase(&gt;=1)、lowerCase(&gt;=1)、digits(&gt;=1)、specialChars(&gt;=1)、passwordHistory(&gt;=5) 与 notUsername。
						</div>
					</div>
					<div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
						<div className="flex items-center justify-between rounded border p-3">
							<div>
								<div className="text-sm font-medium">启用登录防爆破保护</div>
								<div className="text-xs text-muted-foreground">bruteForceProtected</div>
							</div>
							<Switch
								checked={policyForm.bruteForceProtected}
								onCheckedChange={(checked) =>
									setPolicyForm((prev) => ({ ...prev, bruteForceProtected: checked }))
								}
							/>
						</div>
						<div className="flex items-center justify-between rounded border p-3">
							<div>
								<div className="text-sm font-medium">启用永久锁定</div>
								<div className="text-xs text-muted-foreground">permanentLockout（建议关闭）</div>
							</div>
							<Switch
								checked={policyForm.permanentLockout}
								onCheckedChange={(checked) =>
									setPolicyForm((prev) => ({ ...prev, permanentLockout: checked }))
								}
							/>
						</div>
					</div>
					<div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
						<div className="space-y-1">
							<Label className="text-xs">最大连续失败次数（1 - 20）</Label>
							<Input
								type="number"
								min={1}
								max={20}
								value={policyForm.failureFactor}
								onChange={(e) => setPolicyForm((prev) => ({ ...prev, failureFactor: e.target.value }))}
							/>
						</div>
						<div className="space-y-1">
							<Label className="text-xs">递增锁定等待时长（秒，60 - 86400）</Label>
							<Input
								type="number"
								min={60}
								max={86400}
								value={policyForm.waitIncrementSeconds}
								onChange={(e) => setPolicyForm((prev) => ({ ...prev, waitIncrementSeconds: e.target.value }))}
							/>
						</div>
						<div className="space-y-1">
							<Label className="text-xs">最大锁定等待时长（秒，60 - 86400）</Label>
							<Input
								type="number"
								min={60}
								max={86400}
								value={policyForm.maxFailureWaitSeconds}
								onChange={(e) => setPolicyForm((prev) => ({ ...prev, maxFailureWaitSeconds: e.target.value }))}
							/>
						</div>
						<div className="space-y-1">
							<Label className="text-xs">失败计数重置窗口（秒，60 - 86400）</Label>
							<Input
								type="number"
								min={60}
								max={86400}
								value={policyForm.maxDeltaTimeSeconds}
								onChange={(e) => setPolicyForm((prev) => ({ ...prev, maxDeltaTimeSeconds: e.target.value }))}
							/>
						</div>
					</div>
				</div>
			</Modal>
		</div>
	);
}

function ConfigItemCard({
	item,
	onToggle,
	onUpdate,
	formatValue,
	isSaving,
}: {
	item: OpsConfigItem;
	onToggle: (item: OpsConfigItem) => void;
	onUpdate: (item: OpsConfigItem, newValue: string) => void;
	formatValue: (item: OpsConfigItem) => string;
	isSaving: boolean;
}) {
	const isBoolean = item.dataType === "BOOLEAN";
	const isInteger = item.dataType === "INTEGER";
	const isEditable = item.editable && item.scope !== "BOOTSTRAP";
	const boolValue = item.value === "true";

	const [isEditing, setIsEditing] = useState(false);
	const [editValue, setEditValue] = useState(item.value);

	const handleStartEdit = () => {
		if (!isEditable) return;
		setEditValue(item.sensitive ? "******" : item.value);
		setIsEditing(true);
	};

	const handleSave = () => {
		// Validate integer values
		if (isInteger) {
			const numValue = parseInt(editValue, 10);
			if (isNaN(numValue) || numValue < 0) {
				toast.error("请输入有效的正整数");
				return;
			}
		}
		onUpdate(item, editValue);
		setIsEditing(false);
	};

	const handleCancel = () => {
		setEditValue(item.sensitive ? "******" : item.value);
		setIsEditing(false);
	};

	return (
		<Card className={!item.editable ? "opacity-75" : undefined}>
			<CardContent className="py-4">
				<div className="flex items-start justify-between">
					<div className="flex-1 min-w-0">
						{/* Title Row */}
						<div className="flex items-center gap-2 mb-2">
							<h3 className="font-medium text-base truncate">
								{item.displayName || item.key}
							</h3>
							{item.sensitive && (
								<Badge variant="outline" className="text-orange-600 border-orange-300">
									<Lock className="h-3 w-3 mr-1" />
									敏感
								</Badge>
							)}
							{item.scope && (
								<Badge variant={item.scope === "BOOTSTRAP" ? "destructive" : "secondary"}>
									{SCOPE_LABELS[item.scope] ?? item.scope}
								</Badge>
							)}
							{item.restartRequired && (
								<Badge variant="outline" className="text-amber-700 border-amber-300">
									<RotateCcw className="h-3 w-3 mr-1" />
									需重启
								</Badge>
							)}
							{!item.editable && (
								<Badge variant="secondary">只读</Badge>
							)}
						</div>

						{/* Description */}
						{item.description && (
							<p className="text-sm text-muted-foreground mb-3">
								{item.description}
							</p>
						)}
						{item.validationRule && (
							<p className="text-xs text-muted-foreground mb-3">
								校验规则: <code className="font-mono">{item.validationRule}</code>
							</p>
						)}

						{/* Value Display */}
						<div className="flex items-center gap-4">
							<div className="flex items-center gap-2">
								<Label className="text-xs text-muted-foreground">配置键:</Label>
								<code className="text-xs bg-muted px-2 py-0.5 rounded font-mono">
									{item.key}
								</code>
							</div>

							{!isBoolean && !isEditing && (
								<div className="flex items-center gap-2">
									<Label className="text-xs text-muted-foreground">当前值:</Label>
									<span className={`text-sm ${item.sensitive ? "font-mono text-muted-foreground" : ""}`}>
										{formatValue(item)}
									</span>
									{isEditable && (
										<Button
											type="text"
											size="small"
											className="h-6 w-6 p-0"
											onClick={handleStartEdit}
										>
											<Pencil className="h-3 w-3" />
										</Button>
									)}
								</div>
							)}

							{/* Inline Edit Mode */}
							{!isBoolean && isEditing && (
								<div className="flex items-center gap-2">
									<Label className="text-xs text-muted-foreground">新值:</Label>
									<Input
										type={item.sensitive ? "password" : isInteger ? "number" : "text"}
										value={editValue}
										onChange={(e) => setEditValue(e.target.value)}
										className="h-7 w-32 text-sm"
										min={isInteger ? 0 : undefined}
										placeholder={item.sensitive ? "******" : undefined}
										autoFocus
									/>
									<Button
										type="text"
										size="small"
										className="h-6 w-6 p-0 text-green-600 hover:text-green-700"
										onClick={handleSave}
										disabled={isSaving}
									>
										<Check className="h-4 w-4" />
									</Button>
									<Button
										type="text"
										size="small"
										className="h-6 w-6 p-0 text-red-600 hover:text-red-700"
										onClick={handleCancel}
										disabled={isSaving}
									>
										<X className="h-4 w-4" />
									</Button>
								</div>
							)}
						</div>

						{/* Last Modified */}
						{item.lastModifiedBy && (
							<p className="text-xs text-muted-foreground mt-2">
								最后修改: {item.lastModifiedBy}
								{item.lastModified && ` · ${new Date(item.lastModified).toLocaleString("zh-CN")}`}
							</p>
						)}
					</div>

					{/* Toggle Switch for boolean types */}
					{isBoolean && (
						<div className="flex items-center gap-3 ml-4">
							<span className={`text-sm ${boolValue ? "text-green-600" : "text-muted-foreground"}`}>
								{boolValue ? "启用" : "禁用"}
							</span>
							<Switch
								checked={boolValue}
								onCheckedChange={() => onToggle(item)}
								disabled={!isEditable || isSaving}
							/>
						</div>
					)}
				</div>
			</CardContent>
		</Card>
	);
}
