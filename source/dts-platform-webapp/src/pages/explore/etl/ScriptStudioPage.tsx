import {
	Badge,
	Button,
	Card,
	Input,
	InputNumber,
	Modal,
	Segmented,
	Select,
	Space,
	Table,
	Tabs,
	Tag,
	Tooltip,
	message,
} from "antd";
import { actionColumn, CompactTable } from "@/components/table";
import type { ColumnsType } from "antd/es/table";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { PageHeader } from "@/components/page-header";
import { EmptyState } from "@/components/empty-state";
import NotebookWorkspacePanel from "@/pages/explore/etl/NotebookWorkspacePanel";
import {
	createScript,
	getScriptRun,
	listScriptRuns,
	listScripts,
	listScriptVersions,
	runScript,
	saveScriptVersion,
	type ScriptAsset,
	type ScriptRun,
	type ScriptType,
	type ScriptVersion,
} from "@/api/script-studio";
import { formatTime } from "@/utils/textUtils";

type ScriptStatusFilter = "ALL" | ScriptType;

type CreateFormState = {
	name: string;
	description: string;
	scriptType: ScriptType;
	content: string;
};

const DEFAULT_CONTENT_BY_TYPE: Record<ScriptType, string> = {
	SQL: "-- 输入只读查询 SQL（最多返回 100 行预览）\nSELECT 1 AS ok;\n",
	PYTHON: "# 输入 Python 脚本内容\nprint('hello from dts script studio')\n",
	SHELL: "#!/usr/bin/env bash\necho 'hello from dts script studio'\n",
	SPARK: "# 输入脚本内容\n",
	NOTEBOOK: '{\n  "cells": [],\n  "metadata": {},\n  "nbformat": 4,\n  "nbformat_minor": 5\n}\n',
};

const initialCreateForm: CreateFormState = {
	name: "",
	description: "",
	scriptType: "SQL",
	content: DEFAULT_CONTENT_BY_TYPE.SQL,
};

const parseOutputPreviewRows = (raw?: string | null): Record<string, unknown>[] => {
	if (!raw || !raw.trim()) return [];
	try {
		const parsed = JSON.parse(raw);
		if (Array.isArray(parsed)) {
			return parsed.filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === "object");
		}
		if (parsed && typeof parsed === "object" && Array.isArray((parsed as { rows?: unknown[] }).rows)) {
			return (parsed as { rows: unknown[] }).rows.filter(
				(item): item is Record<string, unknown> => Boolean(item) && typeof item === "object",
			);
		}
	} catch {
		return [];
	}
	return [];
};

const resolveIsolationMode = (run?: ScriptRun | null): string | null => {
	if (!run) return null;
	const direct = (run as ScriptRun & { isolationMode?: string | null }).isolationMode;
	if (typeof direct === "string" && direct.trim()) {
		return direct.trim();
	}
	const raw = run.outputPreviewJson;
	if (raw && raw.trim().startsWith("{")) {
		try {
			const parsed = JSON.parse(raw) as { isolationMode?: unknown };
			if (typeof parsed.isolationMode === "string" && parsed.isolationMode.trim()) {
				return parsed.isolationMode.trim();
			}
		} catch {
			return null;
		}
	}
	return null;
};

const formatDuration = (value?: number | null) => {
	if (typeof value !== "number" || value < 0) {
		return "-";
	}
	if (value < 1000) {
		return `${value}ms`;
	}
	return `${(value / 1000).toFixed(2)}s`;
};

const statusColor = (status?: string | null) => {
	if (status === "SUCCESS" || status === "READY") {
		return "green";
	}
	if (status === "FAILED" || status === "DISABLED") {
		return "red";
	}
	if (status === "RUNNING") {
		return "blue";
	}
	if (status === "CANCELED") {
		return "default";
	}
	return "gold";
};

export default function ScriptStudioPage() {
	const [searchParams, setSearchParams] = useSearchParams();
	const initialTab = searchParams.get("tab") === "notebook-workspace" ? "notebook-workspace" : "scripts";
	const [activeTab, setActiveTab] = useState<string>(initialTab);
	const [scripts, setScripts] = useState<ScriptAsset[]>([]);
	const [scriptsLoading, setScriptsLoading] = useState(false);
	const [activeType, setActiveType] = useState<ScriptStatusFilter>("ALL");
	const [selectedId, setSelectedId] = useState<string | null>(null);
	const [versions, setVersions] = useState<ScriptVersion[]>([]);
	const [versionsLoading, setVersionsLoading] = useState(false);
	const [runs, setRuns] = useState<ScriptRun[]>([]);
	const [runsLoading, setRunsLoading] = useState(false);
	const [editorContent, setEditorContent] = useState("");
	const [creating, setCreating] = useState(false);
	const [savingVersion, setSavingVersion] = useState(false);
	const [running, setRunning] = useState(false);
	const [createModalOpen, setCreateModalOpen] = useState(false);
	const [createForm, setCreateForm] = useState<CreateFormState>(initialCreateForm);
	const [versionNote, setVersionNote] = useState("");
	const [timeoutSeconds, setTimeoutSeconds] = useState<number>(60);
	const [runLogOpen, setRunLogOpen] = useState(false);
	const [activeRun, setActiveRun] = useState<ScriptRun | null>(null);
	const pollTimerRef = useRef<number | null>(null);

	const stopPolling = useCallback(() => {
		if (pollTimerRef.current != null) {
			window.clearInterval(pollTimerRef.current);
			pollTimerRef.current = null;
		}
	}, []);

	useEffect(() => () => stopPolling(), [stopPolling]);

	const loadScripts = useCallback(async () => {
		setScriptsLoading(true);
		try {
			const data = await listScripts();
			setScripts(data);
			if (!selectedId && data.length > 0) {
				setSelectedId(data[0].id);
			}
			if (selectedId && !data.some((item) => item.id === selectedId)) {
				setSelectedId(data.length > 0 ? data[0].id : null);
			}
		} catch {
			// handled by global interceptor
		} finally {
			setScriptsLoading(false);
		}
	}, [selectedId]);

	useEffect(() => {
		void loadScripts();
	}, [loadScripts]);

	const selected = useMemo(() => scripts.find((item) => item.id === selectedId) || null, [scripts, selectedId]);

	const filteredScripts = useMemo(() => {
		if (activeType === "ALL") {
			return scripts;
		}
		return scripts.filter((item) => item.scriptType === activeType);
	}, [scripts, activeType]);

	const loadVersions = useCallback(async (scriptId: string) => {
		setVersionsLoading(true);
		try {
			const data = await listScriptVersions(scriptId);
			setVersions(data);
			setEditorContent(data.length > 0 ? data[0].content || "" : "");
		} catch {
			// handled by global interceptor
		} finally {
			setVersionsLoading(false);
		}
	}, []);

	const loadRuns = useCallback(async (scriptId: string) => {
		setRunsLoading(true);
		try {
			const data = await listScriptRuns(scriptId);
			setRuns(data);
		} catch {
			// handled by global interceptor
		} finally {
			setRunsLoading(false);
		}
	}, []);

	useEffect(() => {
		if (!selectedId) {
			setVersions([]);
			setRuns([]);
			setEditorContent("");
			return;
		}
		void loadVersions(selectedId);
		void loadRuns(selectedId);
	}, [selectedId, loadVersions, loadRuns]);

	const startRunPolling = useCallback(
		(runId: string, scriptId: string) => {
			stopPolling();
			pollTimerRef.current = window.setInterval(async () => {
				try {
					const current = await getScriptRun(runId);
					setRuns((prev) => {
						const next = [...prev];
						const index = next.findIndex((item) => item.id === runId);
						if (index >= 0) {
							next[index] = current;
						} else {
							next.unshift(current);
						}
						return next;
					});
					if (activeRun?.id === runId) {
						setActiveRun(current);
					}
					if (current.status === "SUCCESS" || current.status === "FAILED" || current.status === "CANCELED") {
						stopPolling();
						void loadRuns(scriptId);
						void loadScripts();
					}
				} catch {
					stopPolling();
				}
			}, 1500);
		},
		[activeRun?.id, loadRuns, loadScripts, stopPolling],
	);

	const summary = useMemo(
		() => ({
			published: scripts.filter((item) => item.status === "READY").length,
			draft: scripts.filter((item) => item.status === "DRAFT").length,
			running: runs.filter((item) => item.status === "RUNNING" || item.status === "PENDING").length,
			failed: runs.filter((item) => item.status === "FAILED").length,
		}),
		[scripts, runs],
	);

	const handleCreateScript = async () => {
		if (!createForm.name.trim()) {
			message.error("请输入脚本名称");
			return;
		}
		if (!createForm.content.trim()) {
			message.error("请输入脚本内容");
			return;
		}
		setCreating(true);
		try {
			const created = await createScript({
				name: createForm.name.trim(),
				description: createForm.description.trim() || undefined,
				scriptType: createForm.scriptType,
				content: createForm.content,
			});
			message.success("脚本已创建");
			setCreateModalOpen(false);
			setCreateForm(initialCreateForm);
			setSelectedId(created.id);
			await loadScripts();
		} catch {
			// handled by global interceptor
		} finally {
			setCreating(false);
		}
	};

	const handleSaveVersion = async () => {
		if (!selectedId) {
			message.error("请先选择脚本");
			return;
		}
		if (!editorContent.trim()) {
			message.error("脚本内容不能为空");
			return;
		}
		setSavingVersion(true);
		try {
			await saveScriptVersion(selectedId, {
				content: editorContent,
				changeSummary: versionNote.trim() || undefined,
				status: "READY",
			});
			setVersionNote("");
			message.success("已保存新版本");
			await loadVersions(selectedId);
			await loadScripts();
		} catch {
			// handled by global interceptor
		} finally {
			setSavingVersion(false);
		}
	};

	const handleRunScript = async () => {
		if (!selectedId) {
			message.error("请先选择脚本");
			return;
		}
		setRunning(true);
		try {
			const latestVersionNo = versions.length > 0 ? versions[0].versionNo : undefined;
			const resolvedTimeout = Math.max(5, Math.min(300, Number(timeoutSeconds) || 60));
			const run = await runScript(selectedId, {
				...(latestVersionNo ? { versionNo: latestVersionNo } : {}),
				timeoutSeconds: resolvedTimeout,
			});
			message.success(`已触发运行，executionId=${run.executionId}`);
			setRuns((prev) => [run, ...prev]);
			startRunPolling(run.id, selectedId);
		} catch {
			// handled by global interceptor
		} finally {
			setRunning(false);
		}
	};

	const openRunLog = async (run: ScriptRun) => {
		setRunLogOpen(true);
		setActiveRun(run);
		try {
			const latest = await getScriptRun(run.id);
			setActiveRun(latest);
		} catch {
			// noop
		}
	};

	const scriptColumns: ColumnsType<ScriptAsset> = [
		{
			title: "脚本名称",
			dataIndex: "name",
			sorter: (a, b) => (a.name || "").localeCompare(b.name || ""),
			key: "name",
			width: 240,
			render: (_, row) => (
				<Tooltip title={row.description || "暂无说明"}>
					<span className="font-medium text-text-primary">{row.name}</span>
				</Tooltip>
			),
		},
		{
			title: "类型",
			dataIndex: "scriptType",
			key: "scriptType",
			width: 100,
			render: (v) => <Tag>{v}</Tag>,
		},
		{
			title: "状态",
			dataIndex: "status",
			key: "status",
			width: 120,
			render: (v) => <Tag color={statusColor(v)}>{v}</Tag>,
		},
		{
			title: "版本",
			dataIndex: "latestVersionNo",
			key: "latestVersionNo",
			width: 100,
			render: (v) => `v${v}`,
		},
		{
			title: "更新时间",
			dataIndex: "lastModifiedDate",
			sorter: (a, b) => {
				const ta = a.lastModifiedDate ? new Date(a.lastModifiedDate as any).getTime() : 0;
				const tb = b.lastModifiedDate ? new Date(b.lastModifiedDate as any).getTime() : 0;
				return ta - tb;
			},
			key: "lastModifiedDate",
			width: 200,
			render: (v) => formatTime(v),
		},
	];

	const runColumns: ColumnsType<ScriptRun> = [
		{ title: "执行ID", dataIndex: "executionId", key: "executionId", width: 200 },
		{
			title: "引擎",
			dataIndex: "engineType",
			key: "engineType",
			width: 96,
			render: (v?: string | null) => (v ? <Tag>{v}</Tag> : "-"),
		},
		{
			title: "隔离模式",
			key: "isolationMode",
			width: 190,
			render: (_, row) => {
				const mode = resolveIsolationMode(row);
				return mode ? <Tag color={mode === "CONTAINER_SANDBOX" ? "purple" : "cyan"}>{mode}</Tag> : "-";
			},
		},
		{
			title: "状态",
			dataIndex: "status",
			key: "status",
			width: 110,
			render: (value) => <Tag color={statusColor(value)}>{value}</Tag>,
		},
		{
			title: "退出码",
			dataIndex: "exitCode",
			key: "exitCode",
			width: 84,
			render: (v?: number | null) =>
				typeof v === "number" ? <Tag color={v === 0 ? "green" : "red"}>{v}</Tag> : "-",
		},
		{
			title: "版本",
			dataIndex: "versionNo",
			key: "versionNo",
			width: 80,
			render: (v) => `v${v}`,
		},
		{
			title: "触发时间",
			dataIndex: "createdDate",
			sorter: (a, b) => {
				const ta = a.createdDate ? new Date(a.createdDate as any).getTime() : 0;
				const tb = b.createdDate ? new Date(b.createdDate as any).getTime() : 0;
				return ta - tb;
			},
			key: "createdDate",
			width: 190,
			render: (v) => formatTime(v),
		},
		{
			title: "耗时",
			dataIndex: "durationMs",
			key: "durationMs",
			width: 96,
			render: (v) => formatDuration(v),
		},
		actionColumn<ScriptRun>((row) => [{ key: "log", label: "查看日志", onClick: () => void openRunLog(row) }], {
			width: 110,
			fixed: false,
		}),
	];

	const activeRunPreviewRows = useMemo(
		() => parseOutputPreviewRows(activeRun?.outputPreviewJson),
		[activeRun?.outputPreviewJson],
	);
	const activeRunIsolationMode = useMemo(() => resolveIsolationMode(activeRun), [activeRun]);

	const activeRunPreviewColumns = useMemo<ColumnsType<Record<string, unknown>>>(() => {
		if (!activeRunPreviewRows.length) return [];
		const colSet = new Set<string>();
		for (const row of activeRunPreviewRows.slice(0, 20)) {
			Object.keys(row).forEach((k) => colSet.add(k));
		}
		return Array.from(colSet).map((key) => ({
			title: key,
			dataIndex: key,
			key,
			ellipsis: true,
			render: (val: unknown) => {
				if (val === null || val === undefined) return "";
				return typeof val === "object" ? JSON.stringify(val) : String(val);
			},
		}));
	}, [activeRunPreviewRows]);

	const handleTabChange = (nextKey: string) => {
		setActiveTab(nextKey);
		const nextParams = new URLSearchParams(searchParams);
		if (nextKey === "notebook-workspace") {
			nextParams.set("tab", "notebook-workspace");
		} else {
			nextParams.delete("tab");
		}
		setSearchParams(nextParams, { replace: true });
	};

	return (
		<div className="space-y-5">
			<PageHeader
				title="数据开发中心 · 脚本开发与交互式工作台（SQL / Python / Shell / Jupyter）"
				actions={
					<Space>
						<Button
							type={activeTab === "notebook-workspace" ? "default" : "primary"}
							ghost={activeTab !== "notebook-workspace"}
							onClick={() => handleTabChange(activeTab === "notebook-workspace" ? "scripts" : "notebook-workspace")}
						>
							{activeTab === "notebook-workspace" ? "返回我的脚本" : "进入交互式工作台 (Jupyter)"}
						</Button>
						<Button onClick={() => void loadScripts()}>刷新</Button>
						<Button type="primary" onClick={() => setCreateModalOpen(true)}>
							新建脚本
						</Button>
					</Space>
				}
			/>

			<Tabs
				activeKey={activeTab}
				onChange={handleTabChange}
				items={[
					{
						key: "scripts",
						label: "我的脚本",
						children: (
							<div className="space-y-4">
								<div className="grid gap-4 lg:grid-cols-4">
									<Card className="border border-slate-200/80">
										<div className="text-xs text-text-tertiary">已发布</div>
										<div className="mt-2 text-2xl font-semibold">{summary.published}</div>
									</Card>
									<Card className="border border-slate-200/80">
										<div className="text-xs text-text-tertiary">草稿</div>
										<div className="mt-2 text-2xl font-semibold">{summary.draft}</div>
									</Card>
									<Card className="border border-slate-200/80">
										<div className="text-xs text-text-tertiary">运行中</div>
										<div className="mt-2 text-2xl font-semibold">{summary.running}</div>
									</Card>
									<Card className="border border-slate-200/80">
										<div className="text-xs text-text-tertiary">失败</div>
										<div className="mt-2 text-2xl font-semibold">{summary.failed}</div>
									</Card>
								</div>

								<Card
									title="脚本清单"
									extra={
										<Segmented
											options={[
												{ label: "全部", value: "ALL" },
												{ label: "SQL", value: "SQL" },
												{ label: "Python", value: "PYTHON" },
												{ label: "Shell", value: "SHELL" },
												{ label: "Spark", value: "SPARK" },
												{ label: "Notebook", value: "NOTEBOOK" },
											]}
											value={activeType}
											onChange={(value) => setActiveType(value as ScriptStatusFilter)}
										/>
									}
								>
									{filteredScripts.length ? (
										<CompactTable
											loading={scriptsLoading}
											columns={scriptColumns}
											dataSource={filteredScripts}
											pagination={false}
											rowKey="id"
											onRow={(record) => ({
												onClick: () => setSelectedId(record.id),
											})}
										/>
									) : (
										<EmptyState title="暂无脚本" />
									)}
								</Card>

								<Card
									title="脚本预览"
									extra={
										<Space wrap>
											<Input
												placeholder="版本说明（可选）"
												value={versionNote}
												onChange={(e) => setVersionNote(e.target.value)}
												style={{ width: 200 }}
											/>
											<Space size={4}>
												<span className="text-xs text-text-secondary">超时(秒)</span>
												<InputNumber
													size="small"
													min={5}
													max={300}
													value={timeoutSeconds}
													onChange={(v) => setTimeoutSeconds(Number(v) || 60)}
													style={{ width: 76 }}
												/>
											</Space>
											<Button
												size="small"
												onClick={() => void handleSaveVersion()}
												loading={savingVersion}
												disabled={!selectedId}
											>
												保存版本
											</Button>
											<Button
												size="small"
												type="primary"
												onClick={() => void handleRunScript()}
												loading={running}
												disabled={!selectedId}
											>
												运行
											</Button>
										</Space>
									}
								>
									{selected ? (
										<div className="space-y-4">
											<div className="flex items-start justify-between">
												<div>
													<div className="text-lg font-semibold">{selected.name}</div>
													<div className="text-xs text-text-secondary">{selected.description || "暂无描述"}</div>
													<div className="mt-2 flex flex-wrap gap-2">
														<Tag>{selected.scriptType}</Tag>
														<Tag color="blue">v{selected.latestVersionNo}</Tag>
													</div>
												</div>
												<Badge status={selected.status === "READY" ? "success" : "processing"} text={selected.status} />
											</div>
											<Input.TextArea
												value={editorContent}
												onChange={(e) => setEditorContent(e.target.value)}
												autoSize={{ minRows: 10, maxRows: 20 }}
											/>
											<div className="grid gap-2 text-sm">
												<div className="flex items-center justify-between">
													<span className="text-xs text-text-tertiary">创建人</span>
													<span>{selected.createdBy || "-"}</span>
												</div>
												<div className="flex items-center justify-between">
													<span className="text-xs text-text-tertiary">最近更新</span>
													<span>{formatTime(selected.lastModifiedDate)}</span>
												</div>
												<div className="flex items-center justify-between">
													<span className="text-xs text-text-tertiary">版本数</span>
													<span>{versionsLoading ? "-" : versions.length}</span>
												</div>
											</div>
										</div>
									) : (
										<EmptyState title="请选择脚本" compact />
									)}
								</Card>

								<Card title="运行历史">
									{runs.length ? (
										<CompactTable
											loading={runsLoading}
											columns={runColumns}
											dataSource={runs}
											pagination={false}
											size="small"
											rowKey="id"
										/>
									) : (
										<EmptyState title="暂无运行记录" compact />
									)}
								</Card>
							</div>
						),
					},
					{
						key: "notebook-workspace",
						label: "交互式工作台（Notebook / Lab）",
						children: <NotebookWorkspacePanel onArchived={() => void loadScripts()} />,
					},
				]}
			/>

			<Modal
				title="新建脚本"
				open={createModalOpen}
				onCancel={() => {
					setCreateModalOpen(false);
					setCreateForm(initialCreateForm);
				}}
				onOk={() => void handleCreateScript()}
				confirmLoading={creating}
				width={820}
			>
				<div className="space-y-3">
					<div className="grid grid-cols-2 gap-3">
						<div>
							<div className="mb-1 text-sm">脚本名称</div>
							<Input
								value={createForm.name}
								onChange={(e) => setCreateForm((prev) => ({ ...prev, name: e.target.value }))}
								placeholder="例如：patent_cleaning_job"
							/>
						</div>
						<div>
							<div className="mb-1 text-sm">脚本类型</div>
							<Select
								value={createForm.scriptType}
								onChange={(value: ScriptType) =>
									setCreateForm((prev) => {
										const isDefault = Object.values(DEFAULT_CONTENT_BY_TYPE).includes(prev.content);
										return {
											...prev,
											scriptType: value,
											content: isDefault ? DEFAULT_CONTENT_BY_TYPE[value] : prev.content,
										};
									})
								}
								options={[
									{ label: "SQL（受控只读查询）", value: "SQL" },
									{ label: "Python (python3)", value: "PYTHON" },
									{ label: "Shell (bash)", value: "SHELL" },
								]}
								style={{ width: "100%" }}
							/>
						</div>
					</div>
					<div>
						<div className="mb-1 text-sm">描述</div>
						<Input
							value={createForm.description}
							onChange={(e) => setCreateForm((prev) => ({ ...prev, description: e.target.value }))}
							placeholder="脚本用途说明"
						/>
					</div>
					<div>
						<div className="mb-1 text-sm">脚本内容</div>
						<Input.TextArea
							value={createForm.content}
							onChange={(e) => setCreateForm((prev) => ({ ...prev, content: e.target.value }))}
							autoSize={{ minRows: 12, maxRows: 24 }}
						/>
					</div>
				</div>
			</Modal>

			<Modal
				title={activeRun ? `运行日志 · ${activeRun.executionId}` : "运行日志"}
				open={runLogOpen}
				onCancel={() => setRunLogOpen(false)}
				footer={null}
				width={920}
			>
				{activeRun ? (
					<div className="space-y-3">
						<div className="flex flex-wrap items-center gap-2 text-sm">
							<Tag color={statusColor(activeRun.status)}>{activeRun.status}</Tag>
							{activeRun.engineType ? <Tag color="blue">引擎: {activeRun.engineType}</Tag> : null}
							{activeRunIsolationMode ? (
								<Tag color={activeRunIsolationMode === "CONTAINER_SANDBOX" ? "purple" : "cyan"}>
									隔离模式: {activeRunIsolationMode}
								</Tag>
							) : null}
							{typeof activeRun.exitCode === "number" ? (
								<Tag color={activeRun.exitCode === 0 ? "green" : "red"}>退出码: {activeRun.exitCode}</Tag>
							) : null}
							<span>版本: v{activeRun.versionNo}</span>
							<span>耗时: {formatDuration(activeRun.durationMs)}</span>
							{activeRun.timeoutSeconds ? <span>超时阈值: {activeRun.timeoutSeconds}s</span> : null}
							{activeRun.failureType ? <Tag color="red">{activeRun.failureType}</Tag> : null}
						</div>
						{activeRun.errorMessage ? (
							<div className="rounded border border-red-300 bg-red-50 p-2 text-red-600">{activeRun.errorMessage}</div>
						) : null}
						{activeRunPreviewRows.length > 0 ? (
							<div className="space-y-1">
								<div className="text-xs font-medium text-text-secondary">
									SQL 结果预览（共 {activeRunPreviewRows.length} 行）
								</div>
								<Table<Record<string, unknown>>
									rowKey={(_, idx) => String(idx)}
									size="small"
									columns={activeRunPreviewColumns}
									dataSource={activeRunPreviewRows}
									pagination={{ pageSize: 10 }}
									scroll={{ x: Math.max(600, activeRunPreviewColumns.length * 140), y: 240 }}
								/>
							</div>
						) : null}
						<pre className="max-h-[420px] overflow-auto rounded bg-slate-950 p-3 text-xs leading-5 text-slate-100">
							{activeRun.logText || "暂无日志"}
						</pre>
					</div>
				) : (
					<EmptyState title="暂无日志" compact />
				)}
			</Modal>
		</div>
	);
}
