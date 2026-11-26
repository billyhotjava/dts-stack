import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, Button, Input, Modal, Progress, Select, Table, Tag } from "antd";
import type { ColumnsType } from "antd/es/table";
import { RefreshCw } from "lucide-react";
import { useEffect, useId, useMemo, useRef, useState } from "react";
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

interface Props {
	actor: string;
	onClose: () => void;
	onRepairComplete: (runId: string) => void;
}

type StartRequest = { mode: "CHECK" } | { mode: "REPAIR"; checkRunId: string };

export default function OrgDepartmentRepairDialog({ actor, onClose, onRepairComplete }: Props) {
	const queryClient = useQueryClient();
	const instanceId = useId();
	const queryKey = ["admin", "orgs", "user-department-run", actor, instanceId] as const;
	const [filter, setFilter] = useState<ResultFilter>("ALL");
	const [keyword, setKeyword] = useState("");
	const [confirmationRunId, setConfirmationRunId] = useState<string | null>(null);
	const { data, isLoading, isError, isFetching, refetch } = useQuery({
		queryKey,
		queryFn: ({ signal }) => adminApi.getUserDepartmentRun(signal),
		gcTime: 0,
		retry: false,
		refetchInterval: ({ state }) => (state.status !== "error" && state.data?.status === "RUNNING" ? 1500 : false),
	});
	const latest = isError ? null : data;
	const running = latest?.status === "RUNNING";
	const run = latest?.actor === actor ? latest : null;
	const repairable = repairableCount(run);
	const repairRunId = repairable > 0 && run ? run.runId : null;
	const confirmRepair = repairRunId !== null && confirmationRunId === repairRunId;

	useEffect(() => {
		if (confirmationRunId !== null && confirmationRunId !== repairRunId) {
			setConfirmationRunId(null);
		}
	}, [confirmationRunId, repairRunId]);

	const startMutation = useMutation({
		mutationFn: (request: StartRequest) =>
			request.mode === "CHECK"
				? adminApi.startUserDepartmentCheck()
				: adminApi.startUserDepartmentRepair(request.checkRunId),
		onSuccess: async () => {
			setConfirmationRunId(null);
			setFilter("ALL");
			await queryClient.invalidateQueries({ queryKey });
		},
		onError: async (error: unknown) => {
			setConfirmationRunId(null);
			toast.error(error instanceof Error ? error.message : "任务启动失败");
			await queryClient.invalidateQueries({ queryKey });
		},
	});
	const busy = isLoading || isError || isFetching || startMutation.isPending;

	// 修复完成后刷新用户列表，让列表和编辑弹窗读到新的部门。
	const finishedRepair = useRef<string | null>(null);
	useEffect(() => {
		if (run?.mode === "REPAIR" && run.status !== "RUNNING" && finishedRepair.current !== run.runId) {
			finishedRepair.current = run.runId;
			void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
			onRepairComplete(run.runId);
		}
	}, [onRepairComplete, queryClient, run]);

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
		<Modal open onCancel={onClose} width={1080} title="人员部门检查与修复" footer={null}>
			<div className="space-y-4">
				<p className="text-sm text-muted-foreground">
					以用户管理中已审批的部门为准，检查每个人在 Keycloak 中的部门属性和部门组是否一致。修复只把 Keycloak
					对齐到已审批的部门，保留专项组，不改变任何人的所属部门；无法确定归属、或 Keycloak
					部门属性是另一个部门的人员只列出，不做修改。三员账号不在检查范围内。
				</p>

				<div className="flex flex-wrap items-center gap-2">
					<Button
						type="primary"
						loading={startMutation.isPending && startMutation.variables?.mode === "CHECK"}
						disabled={busy || running}
						onClick={() => startMutation.mutate({ mode: "CHECK" })}
					>
						{run ? "重新检查" : "开始检查"}
					</Button>
					<Button
						danger
						disabled={busy || running || repairRunId === null}
						onClick={() => setConfirmationRunId(repairRunId)}
					>
						{repairable > 0 ? `修复 ${repairable} 人` : "修复"}
					</Button>
					<Button disabled={busy || !run || running || run.items.length === 0} onClick={exportCsv}>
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
						message={`本次检查有 ${repairable} 人需要修复`}
						description={`仅处理本次检查列出的待修复人员${countOf(run?.outcomes, "FAILED") > 0 ? "，检查失败的人员不在本次修复范围内" : ""}。检查后部门归属发生变化的人员会跳过，可重新检查后处理。已登录的人员重新登录后按修复后的部门组生效。`}
						action={
							<div className="flex flex-col gap-2">
								<Button
									size="small"
									danger
									type="primary"
									loading={startMutation.isPending}
									disabled={busy || running}
									onClick={() => startMutation.mutate({ mode: "REPAIR", checkRunId: repairRunId })}
								>
									确认修复
								</Button>
								<Button size="small" onClick={() => setConfirmationRunId(null)}>
									取消
								</Button>
							</div>
						}
					/>
				) : null}

				{isLoading ? (
					<div className="py-10 text-center text-sm text-muted-foreground">加载中…</div>
				) : isError ? (
					<Alert
						type="error"
						showIcon
						message="暂时无法读取检查或修复结果"
						action={
							<Button size="small" loading={isFetching} onClick={() => void refetch()}>
								重新加载
							</Button>
						}
					/>
				) : running && !run ? (
					<Alert type="info" showIcon message="已有其他管理员发起的任务正在执行，请等待完成。" />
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
			{run.status === "PARTIAL" ? (
				<Alert
					type="warning"
					showIcon
					message="部分人员未处理完成"
					description={run.error || "请查看清单中的跳过或失败原因。"}
				/>
			) : null}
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
