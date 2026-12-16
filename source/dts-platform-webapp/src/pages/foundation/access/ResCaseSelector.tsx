import { Alert, Button, Input, Modal, Select, Space, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import type { ManagedFileUploadResult } from "@/api/ingestion";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { type BoundProject, type CaseChoice, type CaseResult, type ResProject, resCases } from "./resCases";

export function ResProjectPicker({
	targets,
	value,
	disabled,
	onChange,
	purpose = "import",
}: {
	targets: DataSourceSelectionItem[];
	value?: ResProject;
	disabled: boolean;
	onChange: (item?: BoundProject) => void;
	purpose?: "read" | "import";
}) {
	const [projects, setProjects] = useState<BoundProject[]>();
	const [failed, setFailed] = useState(false);
	const [refresh, setRefresh] = useState(0);
	const [draft, setDraft] = useState<{ source?: string; name: string; table: string }>();
	const [saving, setSaving] = useState(false);
	const [error, setError] = useState("");
	const changed = useRef(onChange);
	const selectedProject = useRef(value);
	selectedProject.current = value;
	changed.current = onChange;
	const sourceIds = targets.map((target) => target.id).join(",");
	// biome-ignore lint/correctness/useExhaustiveDependencies: 手工刷新项目列表。
	useEffect(() => {
		let active = true;
		setFailed(false);
		setProjects(undefined);
		const ids = sourceIds ? sourceIds.split(",") : [];
		Promise.allSettled(
			ids.map(async (sourceId) => {
				const rows = await resCases.projects(sourceId, purpose);
				return rows.map((row) => ({ ...row, sourceId }));
			}),
		).then((results) => {
			if (!active) return;
			const list = results.flatMap((result) => (result.status === "fulfilled" ? result.value : []));
			const incomplete = results.some((result) => result.status === "rejected");
			setFailed(incomplete);
			setProjects(list);
			const previous = selectedProject.current;
			if (previous && !list.some((p) => p.projectId === previous.projectId && p.table === previous.table)) {
				changed.current(undefined);
			} else if (!previous && !incomplete && list.length === 1) {
				changed.current(list[0]);
			}
		});
		return () => {
			active = false;
		};
	}, [sourceIds, purpose, refresh]);

	async function save() {
		if (!draft?.source || !draft.name.trim() || !draft.table.trim() || saving || disabled) return;
		setSaving(true);
		setError("");
		let project: ResProject;
		try {
			project = await resCases.createProject(draft.source, draft.table.trim(), draft.name.trim());
		} catch (failure) {
			const status = (failure as { response?: { status?: number } })?.response?.status;
			setError(
				status === 409
					? "该专用表已绑定项目，请刷新项目列表。"
					: status === 403
						? "请核对专用表是否已同步为 DTS 资产，以及当前账号的读取和导入权限。"
						: status === 400
							? "请核对项目名称、表名和 RES-01 专用表结构。"
							: "未能确认新建结果，请刷新项目列表后再核对。",
			);
			return;
		} finally {
			setSaving(false);
		}
		const created = { ...project, sourceId: draft.source };
		setProjects((prev) => [...(prev ?? []), created]);
		setDraft(undefined);
		onChange(created);
	}

	if (!targets.length)
		return <Typography.Text type="warning">没有可用的 PostgreSQL 目标库，请核对数据源权限。</Typography.Text>;
	const selected = projects?.find((p) => p.projectId === value?.projectId);
	const sourceName = (id: string) => targets.find((t) => t.id === id)?.name;
	return (
		<div style={{ maxWidth: "100%" }}>
			<Space wrap>
				<span>项目</span>
				<Select
					style={{ width: "min(260px, 60vw)" }}
					aria-label="项目与专用表"
					loading={!projects}
					disabled={disabled || !projects?.length}
					value={selected?.projectId}
					placeholder={projects?.length === 0 ? "暂无可选项目" : "选择项目"}
					options={projects?.map((p) => ({
						label: projects.some((other) => other.name === p.name && other.projectId !== p.projectId)
							? [p.name, sourceName(p.sourceId), p.table].join(" · ")
							: p.name,
						value: p.projectId,
					}))}
					onChange={(id) => {
						const project = projects?.find((p) => p.projectId === id);
						if (project) onChange(project);
					}}
				/>
				{purpose === "import" && (
					<Button
						disabled={disabled || !projects}
						onClick={() => {
							setError("");
							setDraft({
								source: targets.length === 1 ? targets[0].id : undefined,
								name: "",
								table: "public.ods_wind_res_series",
							});
						}}
					>
						新建项目
					</Button>
				)}
				<Button type="link" disabled={disabled || !projects} onClick={() => setRefresh((x) => x + 1)}>
					刷新项目
				</Button>
			</Space>
			{selected && (
				<div>
					<Typography.Text type="secondary" style={{ overflowWrap: "anywhere" }}>
						{sourceName(selected.sourceId)} · {selected.table}
					</Typography.Text>
				</div>
			)}
			{failed && <div role="alert">部分目标库的项目查询失败，请刷新重试。</div>}
			{!failed && projects?.length === 0 && (
				<div>
					<Typography.Text type="secondary">
						{purpose === "import"
							? "暂无可导入的项目。首次使用请新建项目，已有项目请核对 DTS 表资产的读取和导入权限。"
							: "暂无可查看的项目，请核对 DTS 表资产的读取权限。"}
					</Typography.Text>
				</div>
			)}
			{draft && (
				<Modal
					title="新建 RES 项目"
					open
					okText="创建并选用"
					cancelText="取消"
					confirmLoading={saving}
					okButtonProps={{ disabled: disabled || !draft.source || !draft.name.trim() || !draft.table.trim() }}
					onCancel={() => {
						if (!saving) setDraft(undefined);
					}}
					onOk={save}
				>
					<Space direction="vertical" style={{ width: "100%" }}>
						<Typography.Text type="secondary">
							每个项目独占一张已建好的 RES-01 专用表。项目沿用 DTS 的数据源和表资产权限。
						</Typography.Text>
						<label htmlFor="res-project-name">
							项目名称
							<Input
								id="res-project-name"
								aria-label="项目名称"
								value={draft.name}
								maxLength={200}
								disabled={saving}
								onChange={(e) => setDraft({ ...draft, name: e.target.value })}
							/>
						</label>
						<div>
							目标数据源
							<Select
								style={{ width: "100%" }}
								aria-label="目标数据源"
								value={draft.source}
								disabled={saving}
								placeholder="选择 PostgreSQL 数据源"
								options={targets.map((t) => ({ value: t.id, label: t.name }))}
								onChange={(source) => setDraft({ ...draft, source })}
							/>
						</div>
						<label htmlFor="res-project-table">
							专用表
							<Input
								id="res-project-table"
								aria-label="专用表"
								placeholder="模式名.表名"
								value={draft.table}
								disabled={saving}
								onChange={(e) => setDraft({ ...draft, table: e.target.value })}
							/>
						</label>
						{error && <Alert type="error" message={error} />}
					</Space>
				</Modal>
			)}
		</div>
	);
}

export function ResCaseSelector({
	source,
	project,
	file,
	choice,
	disabled,
	onChange,
}: {
	source: string;
	project: ResProject;
	file: ManagedFileUploadResult;
	choice?: CaseChoice;
	disabled: boolean;
	onChange: (value?: CaseChoice) => void;
}) {
	const stem = file.originalName.replace(/[.]res$/i, "");
	const [key, setKey] = useState(choice?.caseKey ?? stem);
	const [result, setResult] = useState<CaseResult>();
	const [error, setError] = useState(false);
	const [refresh, setRefresh] = useState(0);
	const change = useRef(onChange);
	change.current = onChange;
	const current = useRef(choice);
	current.current = choice;
	const valid = /^[a-zA-Z0-9_.-]{1,200}$/.test(key);
	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh explicitly repeats the same authorized lookup.
	useEffect(() => {
		let active = true;
		setError(false);
		setResult(undefined);
		const lookup = async () => {
			let data: CaseResult;
			try {
				if (!file.fileHash) throw new Error("文件缺少摘要");
				data = await resCases.lookup(source, project.table, file.originalName, file.fileHash, key);
			} catch {
				if (active) {
					setError(true);
					change.current(undefined);
				}
				return;
			}
			if (!active) return;
			setResult(data);
			const selected = current.current;
			const item = data.cases.find((c) => c.caseId === selected?.caseId);
			if (
				selected?.caseId &&
				item &&
				!item.pending &&
				(item.currentRevisionId ?? undefined) === selected.expectedCurrentRevisionId &&
				data.suggestion.match !== "SAME_CONTENT"
			)
				return;
			change.current(data.suggestion.match === "NEW" && valid ? { caseKey: key } : undefined);
		};
		const timer = key === stem ? undefined : window.setTimeout(lookup, 300);
		if (timer === undefined) void lookup();
		return () => {
			active = false;
			window.clearTimeout(timer);
		};
	}, [source, project.table, file.originalName, file.fileHash, key, stem, refresh, valid]);
	const duplicate = result?.suggestion.match === "SAME_CONTENT";
	const selected = result?.cases.find((row) => row.caseId === choice?.caseId);
	const exact = result?.cases.find((row) => row.caseKey === key);
	const reload = () => {
		change.current(undefined);
		setRefresh((n) => n + 1);
	};
	const selectCase = (id: string) => {
		const item = result?.cases.find((c) => c.caseId === id);
		if (item && !item.pending)
			change.current({
				caseKey: item.caseKey,
				caseId: id,
				expectedCurrentRevisionId: item.currentRevisionId ?? undefined,
			});
	};
	return (
		<div style={{ display: "grid", gap: 6, gridTemplateColumns: "minmax(0,1fr)" }}>
			<Space wrap>
				<Typography.Text strong>算例归属</Typography.Text>
				<Button type="link" size="small" disabled={disabled} onClick={reload}>
					重新核对
				</Button>
			</Space>
			{error && <Alert type="warning" message="算例查询失败，请核对表资产权限和文件密级后重新核对。" />}
			{!result && !error && <Typography.Text type="secondary">正在核对文件与当前版本…</Typography.Text>}
			{result?.suggestion.segments.length ? (
				<Typography.Text type="secondary" style={{ overflowWrap: "anywhere" }}>
					文件名分段　{result.suggestion.segments.join(" / ")}
				</Typography.Text>
			) : null}
			{duplicate ? (
				<Alert
					type="warning"
					message={
						<span>
							内容重复，已登记{" "}
							<a href={`/foundation/data-sources/access/${result?.suggestion.taskId}`}>
								任务 #{result?.suggestion.taskId}
							</a>
						</span>
					}
				/>
			) : (
				<>
					{!choice?.caseId && (
						<>
							<Input
								aria-label="算例标识"
								value={key}
								maxLength={200}
								disabled={disabled}
								placeholder="填写新算例标识"
								onChange={(e) => {
									change.current(undefined);
									setResult(undefined);
									setKey(e.target.value);
								}}
							/>
							{!valid && (
								<Typography.Text type="warning">
									新标识限字母、数字、点、下划线或短横线。也可关联已有算例。
								</Typography.Text>
							)}
							{exact && (
								<Alert
									type="warning"
									message={
										exact.pending
											? "已有待处理版本，请先查看原任务。"
											: "同名不同内容。修改标识可新建独立算例，或选择关联。"
									}
									action={
										!exact.pending && (
											<Button disabled={disabled} size="small" onClick={() => selectCase(exact.caseId)}>
												{exact.currentRevisionId ? "作为新修订" : "关联此算例"}
											</Button>
										)
									}
								/>
							)}
							{choice && <Typography.Text type="success">新建独立算例</Typography.Text>}
						</>
					)}
					{result?.cases.length ? (
						<Select
							aria-label="关联已有算例"
							showSearch
							optionFilterProp="label"
							disabled={disabled}
							placeholder="关联已有算例（可选）"
							value={choice?.caseId}
							onChange={selectCase}
							options={result.cases.map((c) => ({
								value: c.caseId,
								label: [c.caseKey, c.version ? `V${c.version}` : null, c.condition, c.pending ? "处理中" : null]
									.filter(Boolean)
									.join(" · "),
								disabled: c.pending,
							}))}
						/>
					) : null}
					{selected && (
						<Space wrap>
							<Typography.Text>
								关联 {selected.caseKey}，
								{selected.version ? `当前 V${selected.version}，新版核验通过后生效` : "首次写入"}
							</Typography.Text>
							<Button disabled={disabled} size="small" onClick={reload}>
								取消关联
							</Button>
						</Space>
					)}
				</>
			)}
		</div>
	);
}
