import { Alert, Button, Card, Checkbox, Collapse, Empty, Select, Space, Table, Tag, Typography, Upload } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { ingestionTaskAPI, type ManagedFileUploadResult } from "@/api/ingestion";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { Upload as SecureUpload } from "@/components/upload";
import { type ClassificationLevel, classificationRank } from "@/utils/classification";
import { toAdmissionFile } from "./accessManagedFile";
import { FileSourceRowLookup } from "./FileSourceRowLookup";
import { ResAnalysisEntry } from "./ResAnalysisEntry";
import { ResBatchProgress } from "./ResBatchProgress";
import { ResCaseSelector, ResProjectPicker } from "./ResCaseSelector";
import { ResFilePreview, type ResReview } from "./ResFilePreview";
import {
	createResTask,
	failureMessage,
	initialLanding,
	isResTargetTableName,
	landingChecks,
	type ResLandingDraft,
	ResLandingPanel,
	resTargets,
} from "./ResLandingPanel";
import type { ResBatchItem } from "./resBatchApi";
import type { CaseChoice, ResProject } from "./resCases";
import { resolveFileAdmissionState } from "./shared/fileClassificationAdmission.helpers";
import { extractAsyncRunSubmitErrorMessage } from "./shared/transformCreateAsyncRun.helpers";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

type Entry = {
	id: string;
	file: File;
	status: "待上传" | "解析中" | "已预览" | "失败" | "不支持";
	error?: string;
	result?: ManagedFileUploadResult;
	review: ResReview;
	landing: ResLandingDraft;
	batch?: boolean;
	batchChoice?: CaseChoice;
	batchError?: string;
	needsCheck?: boolean;
	duplicate?: boolean;
};
type Props = {
	targets: DataSourceSelectionItem[];
	level?: ClassificationLevel;
	userRank?: number;
	validateFile: (file: File) => string | null;
};

function uploadFailure(error: unknown) {
	// Only expose the parser's physical location, never a raw server response or path.
	const limit =
		error instanceof Error &&
		error.message.match(
			/第 \d+ 行：超过文件处理限制，(?:RES-01 每个文件最多 \d+ 行数据|数据文本最多 \d+ 个字符|物理行号超过 \d+)/,
		);
	if (limit) return limit[0];
	const location =
		error instanceof Error &&
		error.message.match(/第\s*\d+\s*行(?:[：:]\s*第\s*\d+\s*列(?:\s+[A-Za-z][A-Za-z0-9_]*)?)?/);
	return location
		? `${location[0]}，请检查源文件的列数、单位和数值`
		: safeAccessPlanErrorMessage(error, "上传或解析失败，请核对文件后重试");
}

export function ResUploadQueue({ level, userRank, validateFile, targets }: Props) {
	const [items, setItems] = useState<Entry[]>([]);
	const [selected, setSelected] = useState<string>();
	const [busy, setBusy] = useState(false);
	const [stopping, setStopping] = useState(false);
	const running = useRef(false);
	const stopped = useRef(false);
	const mounted = useRef(true);
	useEffect(() => {
		mounted.current = true;
		return () => {
			mounted.current = false;
			stopped.current = true;
		};
	}, []);
	const rank = classificationRank(level);
	const allowed = rank !== undefined && userRank !== undefined && rank <= userRank;

	const pending = items.filter((entry) => entry.status === "待上传");
	const previews = items.filter((entry) => entry.result);
	const active = previews.find((entry) => entry.id === selected) ?? previews[0];
	const update = (id: string, patch: Partial<Entry>) =>
		setItems((entries) => entries.map((item) => (item.id === id ? { ...item, ...patch } : item)));

	const [checked, setChecked] = useState<string[]>([]);
	const [batchId, setBatchId] = useState<string>();
	const [batchTarget, setBatchTarget] = useState<string>();
	const [batchProject, setBatchProject] = useState<ResProject>();
	const batchTable = batchProject?.table ?? "";
	const changeProject = (project?: ResProject) => {
		setAck(false);
		setChecked([]);
		setBatchProject(project);
		setItems((prev) =>
			prev.map((item) =>
				item.landing.taskId ? item : { ...item, batchChoice: undefined, duplicate: false, batchError: undefined },
			),
		);
	};
	const [ack, setAck] = useState(false);
	const [batchBusy, setBatchBusy] = useState(false);
	const [phase, setPhase] = useState("");
	const batchTargets = resTargets(targets);
	const batchMode = items.length > 1 || !!batchId;
	const syncBatch = useCallback((rows: ResBatchItem[]) => {
		const registered = new Map(rows.map((row) => [row.fileId, row]));
		setItems((entries) =>
			entries.map((item) => {
				if ((!item.batch && !item.needsCheck) || !item.result) return item;
				const row = registered.get(item.result.fileId);
				if (!row) return item.needsCheck ? { ...item, needsCheck: false } : item;
				return {
					...item,
					batch: true,
					needsCheck: false,
					batchError: row.executionId || item.needsCheck ? undefined : item.batchError,
					landing: { ...item.landing, taskId: row.taskId, executionId: row.executionId },
				};
			}),
		);
	}, []);
	const readyForBatch = (item: Entry) => {
		const profile = item.result?.resProfile;
		if (
			!batchProject ||
			!item.batchChoice ||
			!profile ||
			profile.landingMode !== "RES_APPEND" ||
			item.needsCheck ||
			item.landing.taskId ||
			item.duplicate
		)
			return false;
		const { caseOK, coverageOK } = landingChecks({ ...item.landing, caseKey: item.batchChoice.caseKey }, profile);
		return caseOK && coverageOK;
	};
	const eligible = items.filter(readyForBatch);
	const chosen = eligible.filter((item) => checked.includes(item.id));
	const batchReady =
		allowed && chosen.length > 0 && batchTargets.some((t) => t.id === batchTarget) && isResTargetTableName(batchTable);

	async function submitBatch() {
		if (!batchReady || !ack || running.current || submitting || !batchTarget || !batchProject) return;
		const group = batchId ?? crypto.randomUUID();
		running.current = true;
		setBatchId(group);
		setBatchBusy(true);
		setAck(false);
		const accepted: { item: Entry; taskId: number; draft: ResLandingDraft }[] = [];
		try {
			// Finish all seal checks before dispatch. Parsing and execution share a bounded upload slot.
			for (const [index, item] of chosen.entries()) {
				if (!mounted.current || !item.result || !item.batchChoice) break;
				setPhase(`正在登记 ${index + 1} / ${chosen.length}`);
				const draft = {
					...item.landing,
					choice: item.batchChoice,
					project: batchProject,
					caseKey: item.batchChoice.caseKey,
					targetDataSourceId: batchTarget,
					targetTable: batchTable,
					confirmed: true,
					error: undefined,
				};
				let taskId: number;
				try {
					taskId = await createResTask(item.result, item.review, draft, group);
				} catch (error) {
					const duplicate = /DUPLICATE_CONTENT/.test(extractAsyncRunSubmitErrorMessage(error));
					update(item.id, { duplicate, needsCheck: !duplicate, batchError: failureMessage(error) });
					continue;
				}
				draft.taskId = taskId;
				update(item.id, { batchError: undefined, batch: true, landing: draft });
				try {
					await ingestionTaskAPI.admitTask(taskId);
				} catch (error) {
					update(item.id, { batchError: failureMessage(error, taskId) });
					continue;
				}
				accepted.push({ item, taskId, draft });
			}
			for (const [index, { item, taskId, draft }] of accepted.entries()) {
				if (!mounted.current || !item.result) break;
				setPhase(`正在提交执行 ${index + 1} / ${accepted.length}`);
				try {
					const result = await ingestionTaskAPI.executeTaskAsync(taskId, `res-${taskId}-${item.result.fileId}`);
					update(item.id, { landing: { ...draft, admitted: true, submitted: true, executionId: result.executionId } });
				} catch (error) {
					update(item.id, { batchError: failureMessage(error, taskId) });
				}
			}
		} finally {
			running.current = false;
			setChecked([]);
			setBatchBusy(false);
			setPhase("");
		}
	}
	const submitting = batchBusy || items.some((i) => i.landing.busy);
	async function run(files: Entry[]) {
		if (!allowed || !level || running.current || !files.length) return;
		running.current = true;
		stopped.current = false;
		setBusy(true);
		try {
			for (const item of files) {
				if (stopped.current) break;
				update(item.id, { status: "解析中", error: undefined });
				let result: ManagedFileUploadResult;
				try {
					result = await ingestionTaskAPI.uploadAndParseFile(item.file, { classification: level, previewLimit: 20 });
				} catch (error) {
					if (mounted.current) update(item.id, { status: "失败", error: uploadFailure(error) });
					continue;
				}
				if (!mounted.current) break;
				const seal = resolveFileAdmissionState(toAdmissionFile(result));
				if (
					result.fileType !== "res" ||
					!result.resProfile ||
					!result.fileHash ||
					!result.encrypted ||
					result.classificationSeal?.fileId !== result.fileId ||
					result.classificationSeal?.fileChecksum !== result.fileHash ||
					!seal.ready ||
					(result.classificationSeal?.fileFloor ?? result.classification) !== level
				) {
					update(item.id, {
						status: "失败",
						error: seal.ready ? "文件摘要、加密或密级封存不匹配，请重新核对" : seal.reason,
					});
					continue;
				}
				update(item.id, { status: "已预览", result });
			}
		} finally {
			running.current = false;
			if (mounted.current) {
				setBusy(false);
				setStopping(false);
			}
		}
	}

	return (
		<div style={{ display: "grid", gap: 16, gridTemplateColumns: "minmax(0, 1fr)" }}>
			<Collapse
				items={[
					{
						key: "project",
						label: "查看已入库算例、比较曲线与导出",
						children: <ResAnalysisEntry targets={batchTargets} />,
					},
				]}
			/>
			<Alert
				type="info"
				showIcon
				message="上传解析后，可逐份或批量确认入库"
				description="选择同一密级的 RES 文件后，点击上传并解析。每份最大 50 MiB，预览不会入库。切换文件类型、密级或离开页面会清空本地队列和核对草稿。"
			/>
			{!allowed ? <Alert type="warning" showIcon message="请先选择权限范围内的数据密级" /> : null}
			<Space wrap>
				<SecureUpload
					secretModule
					userClassificationRank={userRank}
					dragger={false}
					multiple
					accept=".res,.RES"
					showUploadList={false}
					disabled={submitting || !allowed || busy}
					beforeUpload={(file) => {
						if (!allowed || running.current) return Upload.LIST_IGNORE;
						const error = /\.res$/i.test(file.name) ? validateFile(file) : "仅支持 RES 文件";
						const entry: Entry = {
							file,
							id: file.uid,
							status: error ? "不支持" : "待上传",
							error: error ?? undefined,
							landing: initialLanding(file.name),
							review: { condition: "", annotations: {} },
						};
						setAck(false);
						setItems((previous) => [...previous, entry]);
						return Upload.LIST_IGNORE;
					}}
				>
					<Button disabled={submitting || !allowed || busy}>选择 RES 文件</Button>
				</SecureUpload>
				<Button
					type="primary"
					disabled={submitting || !allowed || busy || !pending.length}
					onClick={() => void run(pending)}
				>
					上传并解析（{pending.length}）
				</Button>
				{busy ? (
					<Button
						disabled={stopping}
						onClick={() => {
							stopped.current = true;
							setStopping(true);
						}}
					>
						{stopping ? "等待当前文件完成" : "停止后续上传"}
					</Button>
				) : null}
				<Button
					disabled={submitting || busy || !items.length}
					onClick={() => {
						setSelected(undefined);
						setItems([]);
						setChecked([]);
						setAck(false);
						setBatchId(undefined);
						setBatchTarget(undefined);
						setBatchProject(undefined);
					}}
				>
					清空队列
				</Button>
				<Typography.Text type="secondary" aria-live="polite">
					共 {items.length} 份 · 已预览 {previews.length} 份 · 异常 {items.filter((i) => i.error).length} 份
				</Typography.Text>
			</Space>
			{batchMode && (
				<Card size="small" title="批量确认入库">
					<div style={{ display: "grid", gap: 10, gridTemplateColumns: "minmax(0,1fr)" }}>
						<Typography.Text type="secondary">
							勾选已核对的文件。批量提交使用下方统一目标，保留每份文件的算例、工况和预期时间范围。未选项不会入库。
						</Typography.Text>
						<Space wrap>
							<Select
								aria-label="批量目标数据源"
								style={{ width: "min(240px, 64vw)" }}
								placeholder="批量目标数据源"
								value={batchTarget}
								disabled={!!batchId || submitting || busy}
								onChange={(id) => {
									setBatchTarget(id);
									changeProject();
									setAck(false);
								}}
								options={batchTargets.map((t) => ({ label: t.name, value: t.id }))}
							/>
							{batchTarget && (
								<ResProjectPicker
									key={batchTarget}
									source={batchTarget}
									value={batchProject}
									disabled={!!batchId || submitting || busy}
									onChange={changeProject}
								/>
							)}
							<Button
								disabled={!eligible.length || busy || submitting}
								onClick={() => {
									setChecked(eligible.map((i) => i.id));
									setAck(false);
								}}
							>
								选择全部合格项
							</Button>
						</Space>
						<Typography.Text>
							已选 {chosen.length} 份 · 可选 {eligible.length} 份 · 解析未通过 {items.filter((i) => i.error).length} 份
							· 重复 {items.filter((i) => i.duplicate).length} 份
						</Typography.Text>
						{chosen.length > 0 && (
							<Typography.Text type="secondary">
								共 {chosen.reduce((sum, i) => sum + (i.result?.resProfile?.rowCount ?? 0), 0).toLocaleString()}{" "}
								行，按队列顺序提交。每份文件独立核验。
							</Typography.Text>
						)}
						<Space wrap>
							<Checkbox
								checked={ack}
								disabled={!batchReady || busy || submitting}
								onChange={(e) => setAck(e.target.checked)}
							>
								我已核对所选文件的算例、时间范围、密级和统一目标
							</Checkbox>
							<Button
								type="primary"
								disabled={!ack || !batchReady || busy || submitting}
								loading={batchBusy}
								onClick={() => void submitBatch()}
							>
								确认批量入库（{chosen.length}）
							</Button>
							{phase && <Typography.Text aria-live="polite">{phase}</Typography.Text>}
						</Space>
						{batchId && (
							<Typography.Text type="secondary">
								批次 {batchId} · 清空队列后可开始新批次。已登记任务仍可从任务详情查看。
							</Typography.Text>
						)}
					</div>
				</Card>
			)}
			{items.length ? (
				<Table<Entry>
					rowKey="id"
					dataSource={items}
					size="small"
					scroll={{ x: batchProject ? 1140 : 840, y: batchProject ? 430 : 300 }}
					rowSelection={
						batchMode
							? {
									selectedRowKeys: chosen.map((i) => i.id),
									getCheckboxProps: (item) => ({
										disabled: busy || submitting || !readyForBatch(item),
										"aria-label": `选择 ${item.file.name}`,
									}),
									onChange: (keys) => {
										setAck(false);
										setChecked(keys.map(String));
									},
								}
							: undefined
					}
					pagination={false}
					columns={[
						{
							title: "来源文件",
							render: (_, item) => (
								<div>
									<Typography.Text strong={item.id === active?.id} style={{ overflowWrap: "anywhere" }}>
										{item.file.name}
									</Typography.Text>
									{batchTarget && batchProject && item.result && !item.landing.taskId && !item.duplicate && (
										<ResCaseSelector
											key={item.result.fileId + batchProject.projectId}
											source={batchTarget}
											file={item.result}
											project={batchProject}
											choice={item.batchChoice}
											disabled={!!item.needsCheck || submitting || busy}
											onChange={(choice) => {
												setAck(false);
												update(item.id, { batchChoice: choice });
											}}
										/>
									)}
								</div>
							),
						},
						{
							title: "大小",
							width: 110,
							render: (_, item) =>
								item.file.size < 1024
									? `${item.file.size} B`
									: item.file.size < 1048576
										? `${(item.file.size / 1024).toFixed(1)} KiB`
										: `${(item.file.size / 1048576).toFixed(2)} MiB`,
						},
						{
							title: "解析状态",
							width: 230,
							render: (_, item) => (
								<div>
									<Tag
										color={
											item.error
												? "error"
												: item.result
													? "success"
													: item.status === "解析中"
														? "processing"
														: "default"
										}
									>
										{item.landing.taskId ? `任务 #${item.landing.taskId}` : item.status}
									</Tag>
									{item.batchError && (
										<Typography.Text type="danger">
											{item.duplicate ? "重复 · " : ""}
											{item.batchError}
										</Typography.Text>
									)}
									{batchMode && item.result && !item.landing.taskId && !item.duplicate && (
										<Tag>{item.needsCheck ? "请先刷新批次" : readyForBatch(item) ? "待确认" : "请核对范围或算例"}</Tag>
									)}
									{item.error ? <Typography.Text type="danger">{item.error}</Typography.Text> : null}
									{item.result?.resProfile
										? `${item.result.resProfile.rowCount} 行 · ${item.result.columns.length} 列`
										: null}
								</div>
							),
						},
						{
							title: "操作",
							width: 234,
							render: (_, item) => (
								<Space>
									{item.result ? (
										<Button type="link" size="small" disabled={submitting} onClick={() => setSelected(item.id)}>
											{active?.id === item.id ? "当前预览" : "查看"}
										</Button>
									) : null}
									{item.status === "失败" ? (
										<>
											<Button size="small" disabled={submitting || busy} onClick={() => void run([item])}>
												重试
											</Button>
											<SecureUpload
												secretModule
												userClassificationRank={userRank}
												dragger={false}
												accept=".res,.RES"
												showUploadList={false}
												disabled={!allowed || busy || submitting}
												beforeUpload={(file) => {
													if (!allowed || running.current) return Upload.LIST_IGNORE;
													const error = /[.]res$/i.test(file.name) ? validateFile(file) : "仅支持 RES 文件";
													setAck(false);
													update(item.id, {
														file,
														status: error ? "失败" : "待上传",
														error: error ?? undefined,
														landing: initialLanding(file.name),
														batchChoice: undefined,
														result: undefined,
														review: { condition: "", annotations: {} },
														batchError: undefined,
														duplicate: false,
													});
													return Upload.LIST_IGNORE;
												}}
											>
												<Button size="small" disabled={!allowed || busy || submitting}>
													重新选文件
												</Button>
											</SecureUpload>
										</>
									) : null}
									<Button
										type="text"
										size="small"
										disabled={submitting || busy}
										onClick={() => {
											setAck(false);
											setItems((prev) => prev.filter((i) => i.id !== item.id));
										}}
									>
										移除
									</Button>
								</Space>
							),
						},
					]}
				/>
			) : (
				<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="尚未选择文件，可一次选择多份设计仿真结果" />
			)}
			{batchId && !batchBusy && <ResBatchProgress key={batchId} batchId={batchId} onRows={syncBatch} />}
			{active?.result ? (
				<Card
					key={active.id}
					size="small"
					title={<Typography.Text ellipsis={{ tooltip: active.file.name }}>{active.file.name}</Typography.Text>}
					styles={{ body: { padding: 16 } }}
				>
					<div style={{ display: "grid", gap: 20, gridTemplateColumns: "minmax(0, 1fr)" }}>
						<ResFilePreview
							file={active.result}
							review={active.review}
							locked={batchBusy || !!active.needsCheck || !!active.landing.taskId || active.landing.busy}
							onReview={(review) => {
								setAck(false);
								update(active.id, { review, landing: { ...active.landing, confirmed: false } });
							}}
						/>
						<FileSourceRowLookup file={active.result} disabled={submitting || busy} />
						{!active.batch && (
							<ResLandingPanel
								file={active.result}
								draft={active.landing}
								review={active.review}
								targets={targets}
								disabled={busy || !allowed || batchBusy || !!active.needsCheck}
								patch={(change) => {
									setAck(false);
									setItems((prev) =>
										prev.map((item) =>
											item.id === active.id ? { ...item, landing: { ...item.landing, ...change } } : item,
										),
									);
								}}
							/>
						)}
					</div>
				</Card>
			) : null}
		</div>
	);
}
