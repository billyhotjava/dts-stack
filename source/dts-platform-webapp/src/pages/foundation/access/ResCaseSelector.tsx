import { Alert, Button, Input, Select, Space, Typography } from "antd";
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
	value?: BoundProject;
	disabled: boolean;
	onChange: (item?: BoundProject) => void;
	purpose?: "read" | "import";
}) {
	const [projects, setProjects] = useState<BoundProject[]>();
	const [failed, setFailed] = useState(false);
	const [refresh, setRefresh] = useState(0);
	const changed = useRef(onChange);
	const selectedProject = useRef(value);
	selectedProject.current = value;
	changed.current = onChange;
	const sourceIds = targets.map((target) => target.id).join(",");
	// biome-ignore lint/correctness/useExhaustiveDependencies: 手工刷新目标数据模型列表。
	useEffect(() => {
		let active = true;
		setFailed(false);
		setProjects(undefined);
		const ids = sourceIds ? sourceIds.split(",") : [];
		Promise.allSettled(
			ids.map(async (sourceId) => {
				const rows = await resCases.projects(sourceId, purpose);
				return rows
					.filter((row) => purpose === "read" || (row.modelId && row.planId))
					.map((row) => ({ ...row, sourceId }));
			}),
		).then((results) => {
			if (!active) return;
			const list = results.flatMap((result) => (result.status === "fulfilled" ? result.value : []));
			const incomplete = results.some((result) => result.status === "rejected");
			setFailed(incomplete);
			setProjects(list);
			const previous = selectedProject.current;
			if (previous) {
				const current = list.find((p) => p.projectId === previous.projectId && p.sourceId === previous.sourceId);
				if (
					!current ||
					current.table !== previous.table ||
					current.modelId !== previous.modelId ||
					current.planId !== previous.planId
				) {
					changed.current(undefined);
				}
			} else if (!incomplete && list.length === 1) {
				changed.current(list[0]);
			}
		});
		return () => {
			active = false;
		};
	}, [sourceIds, purpose, refresh]);

	if (!targets.length)
		return <Typography.Text type="warning">没有可用的 PostgreSQL 目标库，请核对数据源权限。</Typography.Text>;
	const selected = projects?.find((p) => p.projectId === value?.projectId && p.sourceId === value.sourceId);
	const keyOf = (item: BoundProject) => `${item.sourceId}:${item.projectId}`;
	const sourceName = (id: string) => targets.find((t) => t.id === id)?.name;
	return (
		<div style={{ maxWidth: "100%" }}>
			<Space wrap>
				<span>目标数据模型</span>
				<Select
					style={{ width: "min(360px, 70vw)" }}
					aria-label="目标数据模型"
					showSearch
					optionFilterProp="label"
					optionLabelProp="modelLabel"
					loading={!projects}
					disabled={disabled || !projects?.length}
					value={selected && keyOf(selected)}
					placeholder={projects?.length === 0 ? "暂无可选模型" : "选择建模方案与模型"}
					options={projects?.map((p) => ({
						modelLabel: [p.planName, p.name].filter(Boolean).join(" · "),
						label: [p.planName, p.name, sourceName(p.sourceId), p.table].filter(Boolean).join(" · "),
						value: keyOf(p),
					}))}
					onChange={(id) => {
						const project = projects?.find((p) => keyOf(p) === id);
						if (project) onChange(project);
					}}
				/>
				<Button type="link" disabled={disabled || !projects} onClick={() => setRefresh((x) => x + 1)}>
					刷新模型
				</Button>
			</Space>
			{selected && (
				<div>
					<Typography.Text type="secondary" style={{ overflowWrap: "anywhere" }}>
						{sourceName(selected.sourceId)} · {selected.table}
					</Typography.Text>
				</div>
			)}
			{failed && <div role="alert">部分目标库的模型查询失败，请刷新重试。</div>}
			{!failed && projects?.length === 0 && (
				<div>
					<Typography.Text type="secondary">
						{purpose === "import" ? (
							<>
								暂无可导入的 RES 模型。请在
								<a href="/data-modeling/dimensions/workbench" target="_blank" rel="noreferrer">
									数据建模
								</a>
								中创建 RES-01
								源模型，可关联已有表或按模板新建表。完成后请刷新模型。已有模型请核对表资产的读取和导入权限。
							</>
						) : (
							"暂无可查看的 RES 模型，请核对表资产的读取权限。"
						)}
					</Typography.Text>
				</div>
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
			{error && <Alert type="warning" message="算例查询失败，请核对表资产读取权限后重试。" />}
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
							optionLabelProp="modelLabel"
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
