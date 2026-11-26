import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Input, Modal, Progress, Select, Table, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { Download, RefreshCw, ShieldCheck, Wrench } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import { adminApi } from "@/admin/api/adminApi";
import type { UserDepartmentResult, UserDepartmentRun } from "@/admin/types";
import {
	buildResultCsv,
	countOf,
	describeResult,
	filterResults,
	ISSUE_LABELS,
	keycloakDepartment,
	OUTCOME_COLORS,
	OUTCOME_LABELS,
	type ResultFilter,
	repairableCount,
} from "./org-department-repair";

const RUN_QUERY_KEY = ["admin", "orgs", "user-department-run"] as const;

interface Props {
	open: boolean;
	onClose: () => void;
}

export default function OrgDepartmentRepairDialog({ open, onClose }: Props) {
	const queryClient = useQueryClient();
	const [filter, setFilter] = useState<ResultFilter>("ALL");
	const [keyword, setKeyword] = useState("");
	const [confirmRepair, setConfirmRepair] = useState(false);
	const { data: run, isLoading } = useQuery({
		queryKey: RUN_QUERY_KEY,
		queryFn: () => adminApi.getUserDepartmentRun(),
		enabled: open,
		refetchInterval: (query) => (query.state.data?.status === "RUNNING" ? 1500 : false),
	});
	const running = run?.status === "RUNNING";
	const repairable = repairableCount(run);

	const startMutation = useMutation({
		mutationFn: (mode: "CHECK" | "REPAIR") =>
			mode === "CHECK" ? adminApi.startUserDepartmentCheck() : adminApi.startUserDepartmentRepair(),
		onSuccess: (started) => {
			queryClient.setQueryData(RUN_QUERY_KEY, started);
			setConfirmRepair(false);
			setFilter("ALL");
		},
		onError: (error: unknown) => {
			toast.error(error instanceof Error ? error.message : "任务启动失败");
		},
	});

	// 修复完成后刷新用户列表，让列表和编辑弹窗读到新的部门。
	const finishedRepair = useRef<string | null>(null);
	useEffect(() => {
		if (run?.mode === "REPAIR" && run.status !== "RUNNING" && finishedRepair.current !== run.runId) {
			finishedRepair.current = run.runId;
			void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
		}
	}, [queryClient, run]);

	const rows = useMemo(() => filterResults(run?.items ?? [], filter, keyword), [run, filter, keyword]);

	const exportCsv = () => {
		if (!run) return;
		const blob = new Blob([buildResultCsv(run.items)], { type: "text/csv;charset=utf-8" });
		const url = URL.createObjectURL(blob);
		const link = document.createElement("a");
		link.href = url;
		link.download = `人员部门${run.mode === "CHECK" ? "检查" : "修复"}-${formatTime(run.startedAt, true)}.csv`;
		link.click();
		URL.revokeObjectURL(url);
	};

	const columns: ColumnsType<UserDepartmentResult> = [
		{
			title: "人员",
			key: "user",
			width: 180,
			render: (_, item) => (
				<div className="min-w-0">
					<div className="truncate font-medium">{item.fullName || item.username}</div>
					<div className="truncate text-xs text-muted-foreground">{item.username}</div>
				</div>
			),
		},
		{
			title: "已审批部门",
			key: "approved",
			width: 200,
			render: (_, item) => (
				<div className="min-w-0">
					<div className="truncate">{item.targetDeptName || item.approvedDeptName || "-"}</div>
					<div className="truncate font-mono text-xs text-muted-foreground">
						{item.targetDeptCode || item.approvedDeptCode || "-"}
					</div>
				</div>
			),
		},
		{
			title: "Keycloak 现状",
			key: "keycloak",
			render: (_, item) => (
				<div className="min-w-0 space-y-0.5 text-xs">
					<div>
						<span className="text-muted-foreground">部门属性：</span>
						<span className={`font-mono ${item.keycloakDeptName ? "text-amber-600" : ""}`}>
							{keycloakDepartment(item) || "-"}
						</span>
					</div>
					<div className="truncate" title={item.departmentGroups.join("\n")}>
						<span className="text-muted-foreground">部门组：</span>
						{item.departmentGroups.length ? item.departmentGroups.join("，") : "无"}
					</div>
					{item.mdmDiffers ? <div className="text-amber-600">院端最近推送：{item.mdmDeptCode}</div> : null}
				</div>
			),
		},
		{
			title: "结果",
			key: "outcome",
			width: 220,
			render: (_, item) => (
				<div className="space-y-1">
					<Tag color={OUTCOME_COLORS[item.outcome]}>{OUTCOME_LABELS[item.outcome]}</Tag>
					<div className="text-xs text-muted-foreground">{describeResult(item)}</div>
				</div>
			),
		},
	];

	return (
		<Modal open={open} onCancel={onClose} width={1080} title="人员部门检查与修复" footer={null} destroyOnClose={false}>
			<div className="space-y-4">
				<p className="text-sm text-muted-foreground">
					以用户管理中已审批的部门为准，检查每个人在 Keycloak 中的部门属性和部门组是否一致。修复只把 Keycloak
					对齐到已审批的部门，保留专项组，不改变任何人的所属部门；无法确定归属、或 Keycloak
					部门属性是另一个部门的人员只列出，不做修改。三员账号不在检查范围内。
				</p>

				<div className="flex flex-wrap items-center gap-2">
					<Button
						type="primary"
						icon={<ShieldCheck size={16} />}
						loading={startMutation.isPending && startMutation.variables === "CHECK"}
						disabled={running}
						onClick={() => startMutation.mutate("CHECK")}
					>
						{run ? "重新检查" : "开始检查"}
					</Button>
					<Button
						danger
						icon={<Wrench size={16} />}
						disabled={running || repairable === 0}
						onClick={() => setConfirmRepair(true)}
					>
						{repairable > 0 ? `修复 ${repairable} 人` : "修复"}
					</Button>
					<Button
						icon={<Download size={16} />}
						disabled={!run || running || run.items.length === 0}
						onClick={exportCsv}
					>
						导出清单
					</Button>
					{run ? (
						<span className="ml-auto text-xs text-muted-foreground">
							{run.mode === "CHECK" ? "检查" : "修复"}于 {formatTime(run.startedAt)}，执行人 {run.actor || "-"}
						</span>
					) : null}
				</div>

				{confirmRepair ? (
					<Alert
						type="warning"
						showIcon
						message={`上次检查有 ${repairable} 人需要修复，将修改他们的 Keycloak 部门组和部门属性`}
						description="修复时会重新检查全部人员，按每个人最新的用户信息和 Keycloak 现状执行，实际修复人数以修复结果为准。单人失败会恢复其部门组并继续处理其他人。已登录的人员重新登录后按修复后的部门组生效。"
						action={
							<div className="flex flex-col gap-2">
								<Button
									size="small"
									danger
									type="primary"
									loading={startMutation.isPending}
									onClick={() => startMutation.mutate("REPAIR")}
								>
									确认修复
								</Button>
								<Button size="small" onClick={() => setConfirmRepair(false)}>
									取消
								</Button>
							</div>
						}
					/>
				) : null}

				{isLoading ? (
					<div className="py-10 text-center text-sm text-muted-foreground">加载中…</div>
				) : !run ? (
					<div className="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground">
						尚未检查。检查只读取数据，不会修改任何内容。
					</div>
				) : (
					<RunSummary run={run} />
				)}

				{run?.auditError && !running ? (
					<Alert type="warning" showIcon message="任务已执行，但审计记录写入失败" description={run.auditError} />
				) : null}

				{run && !running && run.items.length > 0 ? (
					<div className="space-y-3">
						<div className="flex flex-wrap items-center gap-2">
							<Select<ResultFilter>
								value={filter}
								onChange={setFilter}
								style={{ width: 160 }}
								options={[
									{ value: "ALL", label: "全部异常" },
									{ value: "NEEDS_REPAIR", label: OUTCOME_LABELS.NEEDS_REPAIR },
									{ value: "REPAIRED", label: OUTCOME_LABELS.REPAIRED },
									{ value: "SKIPPED", label: OUTCOME_LABELS.SKIPPED },
									{ value: "FAILED", label: OUTCOME_LABELS.FAILED },
									{ value: "MDM_DIFFERS", label: "与院端推送不同" },
								]}
							/>
							<Input
								allowClear
								placeholder="按账号、姓名或部门筛选"
								value={keyword}
								onChange={(event) => setKeyword(event.target.value)}
								style={{ width: 260 }}
							/>
							<span className="text-xs text-muted-foreground">共 {rows.length} 条</span>
						</div>
						<Table<UserDepartmentResult>
							size="small"
							rowKey="username"
							columns={columns}
							dataSource={rows}
							pagination={{ pageSize: 10, showSizeChanger: false }}
							scroll={{ x: 900 }}
						/>
					</div>
				) : null}
			</div>
		</Modal>
	);
}

function RunSummary({ run }: { run: UserDepartmentRun }) {
	if (run.status === "RUNNING") {
		const percent = run.total > 0 ? Math.floor((run.processed / run.total) * 100) : 0;
		return (
			<div className="space-y-2 rounded-lg border border-border p-4">
				<div className="flex items-center gap-2 text-sm">
					<RefreshCw size={16} className="animate-spin text-primary" />
					正在{run.mode === "CHECK" ? "检查" : "修复"}：{run.processed} / {run.total || "-"}
				</div>
				<Progress percent={percent} size="small" />
			</div>
		);
	}
	if (run.status === "FAILED") {
		return <Alert type="error" showIcon message="任务失败" description={run.error || "请查看服务日志"} />;
	}
	const tiles = [
		{ label: "检查人数", value: run.total, tone: "text-foreground" },
		{ label: "一致", value: countOf(run.outcomes, "CONSISTENT"), tone: "text-foreground" },
		{
			label: run.mode === "CHECK" ? "需修复" : "已修复",
			value: countOf(run.outcomes, run.mode === "CHECK" ? "NEEDS_REPAIR" : "REPAIRED"),
			tone: run.mode === "CHECK" ? "text-amber-600" : "text-emerald-600",
		},
		{ label: "需人工处理", value: countOf(run.outcomes, "SKIPPED"), tone: "text-amber-600" },
		{ label: "修复失败", value: countOf(run.outcomes, "FAILED"), tone: "text-red-600" },
	];
	const issueEntries = (Object.keys(ISSUE_LABELS) as Array<keyof typeof ISSUE_LABELS>)
		.map((issue) => [issue, countOf(run.issues, issue)] as const)
		.filter(([, count]) => count > 0);
	return (
		<div className="space-y-3">
			<div className="grid grid-cols-2 gap-3 sm:grid-cols-5">
				{tiles.map((tile) => (
					<div key={tile.label} className="rounded-lg border border-border px-4 py-3">
						<div className="text-xs text-muted-foreground">{tile.label}</div>
						<div className={`mt-1 text-2xl font-semibold tabular-nums ${tile.tone}`}>{tile.value}</div>
					</div>
				))}
			</div>
			{issueEntries.length > 0 || run.mdmDiffers > 0 ? (
				<div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
					<span>问题分布：</span>
					{issueEntries.map(([issue, count]) => (
						<Tag key={issue}>
							{ISSUE_LABELS[issue]} {count}
						</Tag>
					))}
					{run.mdmDiffers > 0 ? (
						<Tag color="gold">与院端最近推送的部门不同 {run.mdmDiffers}（下次院端推送可能改回）</Tag>
					) : null}
				</div>
			) : null}
		</div>
	);
}

function formatTime(value: string | null | undefined, compact = false) {
	if (!value) return "-";
	const date = new Date(value);
	if (Number.isNaN(date.getTime())) return value;
	const pad = (n: number) => String(n).padStart(2, "0");
	const day = `${date.getFullYear()}${compact ? "" : "-"}${pad(date.getMonth() + 1)}${compact ? "" : "-"}${pad(date.getDate())}`;
	const time = `${pad(date.getHours())}${compact ? "" : ":"}${pad(date.getMinutes())}${compact ? "" : ":"}${pad(date.getSeconds())}`;
	return compact ? `${day}-${time}` : `${day} ${time}`;
}
