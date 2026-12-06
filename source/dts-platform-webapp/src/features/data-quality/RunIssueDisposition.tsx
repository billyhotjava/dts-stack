import { Alert, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Tag } from "antd";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import {
	appendIssueAction,
	closeIssue,
	createIssue,
	getIssueBySource,
	triggerQualityWorkflow,
	updateIssue,
} from "@/api/platformApi";
import { searchUsers, type UserDirectoryEntry } from "@/api/services/userDirectoryService";
import { CompactTable } from "@/components/table";
import { useUserInfo } from "@/store/userStore";
import { qualityLabel } from "@/utils/customerDisplayLabels";
import { formatTime } from "@/utils/textUtils";
import { QualityStatus } from "./QualityShared";
import {
	buildIssueUpdatePayload,
	findRunIssue,
	isIssueAssigneeOrOwner,
	isIssueDatasetOwner,
	resolveClaimAssignee,
	type RunIssue,
	type RunIssueAction,
	runNeedsDisposition,
} from "./runIssueDisposition";
import { useQualityMaintainerAccess } from "./useQualityAccess";

const nextStatus = (status?: string) => {
	const normalized = String(status || "OPEN").toUpperCase();
	if (normalized === "OPEN") return "IN_PROGRESS";
	if (normalized === "IN_PROGRESS") return "RESOLVED";
	return undefined;
};

export function RunIssueDisposition({
	runId,
	datasetId,
	ruleId,
	bindingId,
	runStatus,
	defaultAssignee,
	existingOnly = false,
	onIssueLoaded,
	onRetestTriggered,
}: {
	runId: string;
	datasetId?: string;
	ruleId?: string;
	bindingId?: string;
	runStatus?: string;
	defaultAssignee?: string;
	existingOnly?: boolean;
	onIssueLoaded?: (issue?: RunIssue) => void;
	onRetestTriggered?: (workflowId?: string) => void;
}) {
	const canManage = useQualityMaintainerAccess();
	const userInfo = useUserInfo();
	const [issue, setIssue] = useState<RunIssue>();
	const [loading, setLoading] = useState(true);
	const [loadError, setLoadError] = useState("");
	const [saving, setSaving] = useState(false);
	const [retesting, setRetesting] = useState(false);
	const [noteOpen, setNoteOpen] = useState(false);
	const [resolutionOpen, setResolutionOpen] = useState(false);
	const [createOpen, setCreateOpen] = useState(false);
	const [assignOpen, setAssignOpen] = useState(false);
	const [note, setNote] = useState("");
	const [resolution, setResolution] = useState("");
	const [createAssignee, setCreateAssignee] = useState<string | undefined>(defaultAssignee);
	const [createSeverity, setCreateSeverity] = useState("HIGH");
	const [createPriority, setCreatePriority] = useState("HIGH");
	const [createSummary, setCreateSummary] = useState("由质量运行详情发起，请认领并记录处置过程。");
	const [assignTarget, setAssignTarget] = useState<string | undefined>();
	const [userOptions, setUserOptions] = useState<UserDirectoryEntry[]>([]);
	const [userSearching, setUserSearching] = useState(false);
	const loadSequence = useRef(0);
	const activeRunId = useRef(runId);
	const onIssueLoadedRef = useRef(onIssueLoaded);
	activeRunId.current = runId;
	onIssueLoadedRef.current = onIssueLoaded;

	const loadDirectoryUsers = useCallback(async (keyword = "") => {
		setUserSearching(true);
		try {
			const users = await searchUsers(keyword, { availableOnly: true });
			setUserOptions(users);
		} catch {
			setUserOptions([]);
		} finally {
			setUserSearching(false);
		}
	}, []);

	const userSelectOptions = useMemo(() => {
		const mapped = userOptions.map((item) => ({
			value: item.username,
			label: item.displayName && item.displayName !== item.username ? `${item.displayName}（${item.username}）` : item.username,
		}));
		const extras = [defaultAssignee, createAssignee, assignTarget, issue?.assignedTo].filter(
			(value): value is string => Boolean(value && value.trim()),
		);
		for (const candidate of extras) {
			if (!mapped.some((opt) => opt.value.toLowerCase() === candidate.toLowerCase())) {
				mapped.unshift({ value: candidate, label: candidate });
			}
		}
		return mapped;
	}, [assignTarget, createAssignee, defaultAssignee, issue?.assignedTo, userOptions]);

	const lookupRunIssue = useCallback(async () => {
		const matched = (await getIssueBySource("QUALITY_RUN", runId)) as RunIssue | undefined;
		if (!matched) return undefined;
		if (!findRunIssue([matched], runId)) throw new Error("问题单详情与当前质量运行不匹配");
		return matched;
	}, [runId]);

	const load = useCallback(async () => {
		const requestedRunId = runId;
		const sequence = ++loadSequence.current;
		setLoading(true);
		setLoadError("");
		setIssue(undefined);
		onIssueLoadedRef.current?.(undefined);
		try {
			const result = await lookupRunIssue();
			if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
			setIssue(result);
			onIssueLoadedRef.current?.(result);
		} catch (error) {
			if (sequence !== loadSequence.current || activeRunId.current !== requestedRunId) return;
			const message = error instanceof Error ? error.message : "运行问题处置加载失败";
			setLoadError(message);
			toast.error(message);
		} finally {
			if (sequence === loadSequence.current && activeRunId.current === requestedRunId) setLoading(false);
		}
	}, [lookupRunIssue, runId]);

	useEffect(() => {
		void load();
	}, [load]);
	const currentIssueMatches = Boolean(issue && findRunIssue([issue], runId));

	const mutate = async (operation: () => Promise<unknown>, success: string) => {
		const operationRunId = runId;
		setSaving(true);
		try {
			await operation();
			toast.success(success);
			if (activeRunId.current === operationRunId) await load();
			return true;
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "问题处置失败");
			return false;
		} finally {
			setSaving(false);
		}
	};

	const openCreateModal = () => {
		if (existingOnly || loadError || loading || saving) return;
		setCreateAssignee(defaultAssignee || undefined);
		setCreateSeverity("HIGH");
		setCreatePriority("HIGH");
		setCreateSummary("由质量运行详情发起，请认领并记录处置过程。");
		setCreateOpen(true);
		void loadDirectoryUsers("");
	};

	const submitCreateForRun = async () => {
		if (existingOnly || loadError || loading || saving) return;
		setSaving(true);
		let createError: unknown;
		try {
			const verification = await lookupRunIssue();
			if (verification) {
				setIssue(verification);
				onIssueLoadedRef.current?.(verification);
				setCreateOpen(false);
				toast.warning("该质量运行已存在问题单，已取消重复创建");
				return;
			}
			const chosenAssignee = createAssignee?.trim() || undefined;
			await createIssue({
				sourceType: "QUALITY_RUN",
				sourceId: runId,
				datasetId,
				title: `质量运行异常：${runId}`,
				summary: createSummary.trim() || "由质量运行详情发起，请认领并记录处置过程。",
				status: "OPEN",
				severity: createSeverity,
				priority: createPriority,
				owner: chosenAssignee,
				assignedTo: chosenAssignee,
				tags: ["QUALITY_RUN"],
			});
			setCreateOpen(false);
			toast.success("问题单已创建");
			if (activeRunId.current === runId) await load();
		} catch (error) {
			createError = error;
			try {
				const concurrentIssue = await lookupRunIssue();
				if (concurrentIssue) {
					setIssue(concurrentIssue);
					onIssueLoadedRef.current?.(concurrentIssue);
					setCreateOpen(false);
					toast.warning("该质量运行的问题单已由其他请求创建，已加载现有记录");
					return;
				}
			} catch {
				// Preserve the original create failure when the reconciliation lookup also fails.
			}
			toast.error(createError instanceof Error ? createError.message : "问题单创建失败");
		} finally {
			setSaving(false);
		}
	};

	const openAssignModal = () => {
		if (!issue || !currentIssueMatches || !canManage) return;
		setAssignTarget(issue.assignedTo || defaultAssignee || undefined);
		setAssignOpen(true);
		void loadDirectoryUsers("");
	};

	const submitAssign = () => {
		if (!issue || !currentIssueMatches || !canManage) return;
		const nextAssignee = assignTarget?.trim();
		if (!nextAssignee) {
			toast.error("请选择责任人");
			return;
		}
		void mutate(
			() =>
				updateIssue(
					issue.id,
					buildIssueUpdatePayload(issue, {
						assignedTo: nextAssignee,
						owner: issue.owner || nextAssignee,
					}),
				),
			"责任人已更新",
		).then((succeeded) => {
			if (succeeded) setAssignOpen(false);
		});
	};

	const effectiveRuleId = ruleId || issue?.runSummary?.ruleId;
	const effectiveDatasetId = datasetId || issue?.datasetId || issue?.runSummary?.datasetId;
	const effectiveBindingId = bindingId || issue?.runSummary?.bindingId;

	const triggerRetest = async () => {
		if (!issue || !canManage || !effectiveRuleId || !effectiveDatasetId || retesting) return;
		setRetesting(true);
		try {
			const response = (await triggerQualityWorkflow(
				{
					ruleId: effectiveRuleId,
					datasetId: effectiveDatasetId,
					...(effectiveBindingId ? { bindingId: effectiveBindingId } : {}),
				},
				`quality-workflow:retest:${issue.id}:${Date.now()}`,
			)) as { id?: string } | undefined;
			toast.success("已触发质量复检");
			onRetestTriggered?.(response?.id ? String(response.id) : undefined);
		} catch (error) {
			toast.error(error instanceof Error ? error.message : "触发质量复检失败");
		} finally {
			setRetesting(false);
		}
	};

	const claim = () => {
		if (!issue || !currentIssueMatches) return;
		const assignee = resolveClaimAssignee(issue, userInfo, canManage);
		if (!assignee) {
			toast.error("当前账号缺少可用于认领的用户名");
			return;
		}
		void mutate(
			() => updateIssue(issue.id, buildIssueUpdatePayload(issue, { assignedTo: assignee, status: "IN_PROGRESS" })),
			"问题已认领",
		);
	};

	const resolveIssue = () => {
		if (!issue || !currentIssueMatches || !resolution.trim()) return;
		void mutate(
			() =>
				updateIssue(issue.id, buildIssueUpdatePayload(issue, { status: "RESOLVED", resolution: resolution.trim() })),
			"问题已标记解决",
		).then((succeeded) => {
			if (succeeded) {
				setResolutionOpen(false);
				setResolution("");
			}
		});
	};

	const closeResolvedIssue = () => {
		if (!issue || !currentIssueMatches || !canManage || !resolution.trim()) return;
		void mutate(() => closeIssue(issue.id, resolution.trim()), "问题已关闭").then((succeeded) => {
			if (succeeded) {
				setResolutionOpen(false);
				setResolution("");
			}
		});
	};

	const appendNote = () => {
		if (!issue || !currentIssueMatches || !note.trim()) return;
		void mutate(
			() => appendIssueAction(issue.id, { actionType: "COMMENT", notes: note.trim(), attachments: [] }),
			"处理记录已追加",
		).then((succeeded) => {
			if (succeeded) {
				setNoteOpen(false);
				setNote("");
			}
		});
	};

	const status = String(issue?.status || "").toUpperCase();
	const normalizedRunStatus = String(runStatus || "").toUpperCase();
	const transition = nextStatus(status);
	const isAssigneeOrOwner = isIssueAssigneeOrOwner(issue, userInfo);
	const canClaim = Boolean(issue?.canClaim) || isIssueDatasetOwner(issue, userInfo);
	const canDispose = canManage || isAssigneeOrOwner;
	const isClosed = status === "CLOSED";
	if (existingOnly && !loading && !loadError && !currentIssueMatches) return null;
	const actionColumns = [
		{ title: "时间", dataIndex: "createdDate", width: 180, render: formatTime },
		{ title: "处理人", dataIndex: "actor", width: 130, render: (value: unknown) => String(value || "-") },
		{
			title: "动作",
			dataIndex: "actionType",
			width: 140,
			render: (value: unknown) => <Tag>{qualityLabel(value, "其他操作")}</Tag>,
		},
		{ title: "处理记录", dataIndex: "notes", render: (value: unknown) => String(value || "-") },
	];

	return (
		<Card title="问题处置进度" loading={loading} extra={<Button onClick={() => void load()}>刷新处置</Button>}>
			{loadError ? (
				<Alert
					showIcon
					type="error"
					message="问题处置状态加载失败"
					description={`${loadError}。为避免重复创建问题单，查询成功前已关闭处置操作。`}
					action={<Button onClick={() => void load()}>重试</Button>}
				/>
			) : !issue ? (
				existingOnly ? null : runNeedsDisposition(runStatus) ? (
					<Alert
						showIcon
						type="warning"
						message="该异常运行尚未建立问题单"
						action={
							<Button type="primary" disabled={!canManage} loading={saving} onClick={openCreateModal}>
								创建问题单
							</Button>
						}
					/>
				) : ["QUEUED", "RUNNING"].includes(normalizedRunStatus) ? (
					<Alert showIcon type="info" message="运行尚未结束，暂不进入问题处置" />
				) : (
					<Alert showIcon type="success" message="运行正常，无需处置" />
				)
			) : (
				<Space direction="vertical" size={14} style={{ width: "100%" }}>
					<Descriptions bordered size="small" column={{ xs: 1, md: 3 }}>
						<Descriptions.Item label="状态">
							<QualityStatus status={issue.status} />
						</Descriptions.Item>
						<Descriptions.Item label="责任人">{issue.assignedTo || "待认领"}</Descriptions.Item>
						<Descriptions.Item label="处置时限">
							<Tag color={issue.overdue ? "red" : "green"}>{issue.overdue ? "已逾期" : "未逾期"}</Tag>{" "}
							{formatTime(issue.dueAt)}
						</Descriptions.Item>
						<Descriptions.Item label="标题" span={2}>
							{issue.title || "-"}
						</Descriptions.Item>
						<Descriptions.Item label="处理结论">{issue.resolution || "-"}</Descriptions.Item>
					</Descriptions>
					<Space wrap>
						<Button
							type="primary"
							disabled={(!canDispose && !canClaim) || !currentIssueMatches || status !== "OPEN"}
							loading={saving}
							onClick={claim}
						>
							立即认领并处置
						</Button>
						<Button disabled={!canDispose || !currentIssueMatches || isClosed} onClick={() => setNoteOpen(true)}>
							追加处理意见
						</Button>
						{canManage && !isClosed ? (
							<Button disabled={!currentIssueMatches || saving} onClick={openAssignModal}>
								指派/改派
							</Button>
						) : null}
						{transition === "RESOLVED" ? (
							<Button disabled={!canDispose || !currentIssueMatches || isClosed} onClick={() => setResolutionOpen(true)}>
								标记已解决
							</Button>
						) : null}
						{canManage && !isClosed && effectiveRuleId && effectiveDatasetId ? (
							<Button loading={retesting} disabled={!currentIssueMatches} onClick={() => void triggerRetest()}>
								触发复检
							</Button>
						) : null}
						{status === "RESOLVED" && canManage ? (
							<Button disabled={!currentIssueMatches || isClosed} onClick={() => setResolutionOpen(true)}>
								关闭问题
							</Button>
						) : null}
						{status === "RESOLVED" && !canManage ? (
							<Tag color="processing">已提交处理结论，待治理维护者复检通过后关闭</Tag>
						) : null}
					</Space>
					<CompactTable<RunIssueAction>
						rowKey={(row) => String(row.id || `${row.createdDate}-${row.actor}`)}
						columns={actionColumns}
						dataSource={issue.actions || []}
						pagination={false}
					/>
				</Space>
			)}

			<Modal
				title="创建质量问题单"
				open={createOpen}
				confirmLoading={saving}
				okText="确认创建"
				onOk={() => void submitCreateForRun()}
				onCancel={() => setCreateOpen(false)}
			>
				<Form layout="vertical">
					<Form.Item label="责任人">
						<Select
							showSearch
							allowClear
							filterOption={false}
							loading={userSearching}
							placeholder="搜索并选择责任人（留空则按默认配置）"
							value={createAssignee}
							onSearch={(val) => void loadDirectoryUsers(val)}
							onChange={(val) => setCreateAssignee(val)}
							options={userSelectOptions}
						/>
					</Form.Item>
					<Form.Item label="严重程度">
						<Select
							value={createSeverity}
							onChange={setCreateSeverity}
							options={[
								{ value: "CRITICAL", label: "严重" },
								{ value: "HIGH", label: "高" },
								{ value: "MEDIUM", label: "中" },
								{ value: "LOW", label: "低" },
							]}
						/>
					</Form.Item>
					<Form.Item label="优先级">
						<Select
							value={createPriority}
							onChange={setCreatePriority}
							options={[
								{ value: "URGENT", label: "紧急" },
								{ value: "HIGH", label: "高" },
								{ value: "MEDIUM", label: "中" },
								{ value: "LOW", label: "低" },
							]}
						/>
					</Form.Item>
					<Form.Item label="问题描述">
						<Input.TextArea
							rows={3}
							value={createSummary}
							onChange={(event) => setCreateSummary(event.target.value)}
							placeholder="补充问题说明或整改要求"
						/>
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				title="指派 / 改派责任人"
				open={assignOpen}
				confirmLoading={saving}
				okButtonProps={{ disabled: !assignTarget?.trim() }}
				onOk={submitAssign}
				onCancel={() => setAssignOpen(false)}
			>
				<Form layout="vertical">
					<Form.Item label="选择责任人" required>
						<Select
							showSearch
							allowClear
							filterOption={false}
							loading={userSearching}
							placeholder="输入用户名或姓名检索"
							value={assignTarget}
							onSearch={(val) => void loadDirectoryUsers(val)}
							onChange={(val) => setAssignTarget(val)}
							options={userSelectOptions}
						/>
					</Form.Item>
				</Form>
			</Modal>

			<Modal
				title="追加处理意见"
				open={noteOpen}
				confirmLoading={saving}
				okButtonProps={{ disabled: !note.trim() }}
				onOk={appendNote}
				onCancel={() => setNoteOpen(false)}
			>
				<Input.TextArea
					rows={4}
					value={note}
					onChange={(event) => setNote(event.target.value)}
					placeholder="记录排查结论、修复动作或后续计划"
				/>
			</Modal>
			<Modal
				title={status === "RESOLVED" ? "关闭问题" : "标记已解决"}
				open={resolutionOpen}
				confirmLoading={saving}
				okButtonProps={{ disabled: !resolution.trim() }}
				onOk={status === "RESOLVED" ? closeResolvedIssue : resolveIssue}
				onCancel={() => setResolutionOpen(false)}
			>
				<Input.TextArea
					rows={4}
					value={resolution}
					onChange={(event) => setResolution(event.target.value)}
					placeholder="请输入处理结论"
				/>
			</Modal>
		</Card>
	);
}
