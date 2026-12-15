import { Alert, Button, Input, Select, Space, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import type { ManagedFileUploadResult } from "@/api/ingestion";
import { type CaseChoice, type CaseResult, type ResProject, resCases } from "./resCases";

export function ResProjectPicker({
	source,
	value,
	disabled,
	onChange,
}: {
	source: string;
	value?: ResProject;
	disabled: boolean;
	onChange: (item: ResProject) => void;
}) {
	const [projects, setProjects] = useState<ResProject[]>();
	const [failed, setFailed] = useState(false);
	const [refresh, setRefresh] = useState(0);
	const changed = useRef(onChange);
	const selectedProject = useRef(value);
	selectedProject.current = value;
	changed.current = onChange;
	// biome-ignore lint/correctness/useExhaustiveDependencies: refresh explicitly repeats the same authorized lookup.
	useEffect(() => {
		let active = true;
		setFailed(false);
		resCases.projects(source).then(
			(list) => {
				if (!active) return;
				setProjects(list);
				if (list.length === 1 && !selectedProject.current) changed.current(list[0]);
			},
			() => {
				if (active) setFailed(true);
			},
		);
		return () => {
			active = false;
		};
	}, [source, refresh]);
	if (failed)
		return (
			<Button disabled={disabled} onClick={() => setRefresh((x) => x + 1)}>
				重新查询授权项目
			</Button>
		);
	if (projects?.length === 0)
		return <Typography.Text type="warning">此数据源暂无授权项目，请核对项目与专用表授权。</Typography.Text>;
	return (
		<div style={{ maxWidth: "100%" }}>
			项目与专用表
			<Select
				style={{ width: "100%", minWidth: 205 }}
				aria-label="项目与专用表"
				loading={!projects}
				disabled={disabled || !projects}
				value={value?.projectId}
				placeholder="选择项目"
				options={projects?.map((p) => ({ label: p.name, value: p.projectId }))}
				onChange={(id) => {
					const project = projects?.find((p) => p.projectId === id);
					if (project) onChange(project);
				}}
			/>
			{value && (
				<Typography.Text type="secondary" style={{ overflowWrap: "anywhere" }}>
					{value.table}
				</Typography.Text>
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
			{error && <Alert type="warning" message="算例查询失败，请核对项目权限后重新核对。" />}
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
