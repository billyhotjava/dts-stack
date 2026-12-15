import { Alert, Button, Checkbox, Input, Select, Space, Typography } from "antd";
import { useRef } from "react";
import { ingestionTaskAPI, type ManagedFileUploadResult } from "@/api/ingestion";
import { createIngestionTask } from "@/api/platformApi";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { buildManagedFileAdmissionFields, buildManagedFileSourceConfig } from "./accessManagedFile";
import { ResCaseSelector, ResProjectPicker } from "./ResCaseSelector";
import type { ResReview } from "./ResFilePreview";
import type { CaseChoice, ResProject } from "./resCases";
import { extractAsyncRunSubmitErrorMessage, resolveCreatedTaskId } from "./shared/transformCreateAsyncRun.helpers";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

export type ResLandingDraft = {
	caseKey: string;
	project?: ResProject;
	choice?: CaseChoice;
	targetDataSourceId?: string;
	targetTable: string;
	startTimeS: string;
	endTimeS: string;
	expectedRows: string;
	confirmed: boolean;
	taskId?: number;
	admitted?: boolean;
	submitted?: boolean;
	executionId?: number;
	progress?: string;
	failed?: boolean;
	complete?: boolean;
	error?: string;
	busy?: boolean;
};

export const initialLanding = (name: string): ResLandingDraft => ({
	caseKey: name.replace(/\.res$/i, ""),
	targetTable: "public.ods_wind_res_series",
	startTimeS: "50.0",
	endTimeS: "650.0",
	expectedRows: "6001",
	confirmed: false,
});

type Props = {
	file: ManagedFileUploadResult;
	review: ResReview;
	draft: ResLandingDraft;
	targets: DataSourceSelectionItem[];
	disabled: boolean;
	patch: (change: Partial<ResLandingDraft>) => void;
};

export function failureMessage(error: unknown, taskId?: number) {
	const message = extractAsyncRunSubmitErrorMessage(error);
	if (/DUPLICATE_CONTENT/.test(message)) return "该文件已登记，请到接入任务列表查看原任务。";
	if (/CASE_ALREADY_EXISTS|RES_REVISION_CONFLICT/.test(message))
		return "当前版本或算例发生变化。请重新核对，再关联或改名新建。";
	if (/TARGET_SCHEMA_MISMATCH|RES_TARGET_UNAVAILABLE/.test(message))
		return "请核对 PostgreSQL 数据源、专用表结构、唯一约束及读写权限。";
	if (/TEMPLATE_CHANGED|COVERAGE_UNCONFIRMED/.test(message)) return "模板或时间范围与封存文件不一致，请重新核对。";
	return safeAccessPlanErrorMessage(
		error,
		taskId
			? "任务已保存。请在任务详情核对准入、存储审批和执行记录，再继续原任务。"
			: "未能确认任务是否保存，请核对接入任务列表与目标表配置。",
	);
}

export const resTargets = (targets: DataSourceSelectionItem[]) =>
	targets.filter(
		(t) =>
			t.selectable !== false &&
			/postgres|^pg\b/i.test([t.type, t.connectorKey, t.connectorName, t.defaultEngine].join(" ")),
	);

export const isResTargetTableName = (table: string) => /^[a-z_][a-z0-9_]{0,62}\.[a-z_][a-z0-9_]{0,62}$/.test(table);

export function landingChecks(draft: ResLandingDraft, profile: NonNullable<ManagedFileUploadResult["resProfile"]>) {
	const { caseKey, targetTable, startTimeS, endTimeS, expectedRows } = draft;
	const validTime = (value: string, actual: number) =>
		/^-?\d{1,16}(\.\d{1,12})?$/.test(value) && Number(value) === actual;
	const coverageOK =
		profile.rowCount >= 2 &&
		profile.stepMismatchCount === 0 &&
		profile.firstStep === 0.1 &&
		validTime(startTimeS, profile.startTime) &&
		validTime(endTimeS, profile.endTime) &&
		expectedRows === String(profile.rowCount);
	const caseOK = /^[A-Za-z0-9_.-]{1,200}$/.test(caseKey);
	const tableOK = isResTargetTableName(targetTable);

	return { coverageOK, caseOK, tableOK };
}

export async function createResTask(
	file: ManagedFileUploadResult,
	review: ResReview,
	draft: ResLandingDraft,
	batchId?: string,
) {
	const { caseKey, targetDataSourceId, targetTable, startTimeS, endTimeS, expectedRows } = draft;
	const profile = file.resProfile;
	if (
		!draft.project ||
		!draft.choice ||
		draft.choice.caseKey !== caseKey ||
		draft.project.table !== targetTable ||
		!targetDataSourceId ||
		profile?.landingMode !== "RES_APPEND"
	)
		throw new Error("请核对接入服务与目标");
	const config = buildManagedFileSourceConfig(file, false, {
		mode: "RES_APPEND",
		loadMode: "append",
		writeMode: "APPEND",
		targetDataSourceId,
		targetTable,
	});
	const created = await createIngestionTask({
		name: `RES · ${caseKey}`,
		source: {
			type: "txtfilereader",
			config: {
				...config,
				_resCase: {
					batchId,
					projectId: draft.project.projectId,
					caseId: draft.choice.caseId,
					expectedCurrentRevisionId: draft.choice.expectedCurrentRevisionId,
					caseKey,
					review,
					templateVersion: profile.templateVersion,
					dictionaryVersion: profile.dictionaryVersion,
					coverage: {
						startTimeS,
						endTimeS,
						expectedRows: Number(expectedRows),
						source: "MANUAL",
						confirmed: true,
					},
				},
			},
		},
		destination: {
			usePlatformDefault: true,
			type: "postgresqlwriter",
			config: { targetDataSourceId, table: [targetTable] },
		},
		sync: { mode: "full_refresh" },
		streams: { selection: "manual", include: [targetTable] },
		draft: true,
		runNow: false,
		airflow: { enabled: false },
		...buildManagedFileAdmissionFields(file),
	});
	const id = resolveCreatedTaskId(created);
	if (!id || !Number.isSafeInteger(id)) throw new Error("任务编号无效");

	return id;
}

export function ResLandingPanel({ file, review, draft, targets, disabled, patch }: Props) {
	const inFlight = useRef(false);
	const profile = file.resProfile;
	if (!profile) return null;
	if (profile.landingMode !== "RES_APPEND")
		return <Alert type="info" showIcon message="当前接入服务仅支持 RES 预览，升级后请重新解析。" />;
	const { caseKey, targetDataSourceId, startTimeS, endTimeS, expectedRows, taskId, executionId } = draft;
	const choices = resTargets(targets);
	const locked = !!taskId || draft.busy || disabled;
	const edit = (change: Partial<ResLandingDraft>) => patch({ ...change, confirmed: false, error: undefined });
	const { caseOK, tableOK, coverageOK } = landingChecks(draft, profile);
	const ready =
		!!draft.project &&
		!!draft.choice &&
		!!targetDataSourceId &&
		choices.some((t) => t.id === targetDataSourceId) &&
		coverageOK &&
		caseOK &&
		tableOK;

	async function submit() {
		if (
			disabled ||
			inFlight.current ||
			draft.submitted ||
			!ready ||
			!draft.confirmed ||
			!targetDataSourceId ||
			!profile
		)
			return;
		inFlight.current = true;
		patch({ busy: true, error: undefined });
		let id = taskId;
		try {
			if (!id) {
				id = await createResTask(file, review, draft);
				patch({ taskId: id });
			}
			if (!draft.admitted) {
				await ingestionTaskAPI.admitTask(id);
				patch({ admitted: true });
			}
			const submitted = await ingestionTaskAPI.executeTaskAsync(id, `res-${id}-${file.fileId}`);
			patch({
				submitted: true,
				executionId: submitted.executionId,
				progress: submitted.executionId ? "已提交执行，等待核验" : "已提交，请在任务详情核对执行记录",
			});
		} catch (error) {
			patch({ error: failureMessage(error, id) });
		} finally {
			inFlight.current = false;
			patch({ busy: false });
		}
	}

	async function refresh() {
		if (!executionId || !taskId || inFlight.current) return;
		inFlight.current = true;
		patch({ busy: true, error: undefined });
		try {
			const result = await ingestionTaskAPI.getExecution(taskId, executionId);
			if (result.id !== executionId || result.taskId !== taskId) throw new Error("执行编号不匹配");
			const status = result.status.toLowerCase();
			if (status === "success") {
				const matches = result.rowsWritten === Number(expectedRows);
				patch({
					complete: true,
					failed: !matches,
					progress: matches
						? `已核验入库，共 ${result.rowsWritten} 行`
						: "执行已结束，写入行数与预期不符，请核对任务详情",
				});
			} else if (["failed", "failure", "cancelled", "canceled", "error"].includes(status)) {
				patch({
					complete: true,
					failed: true,
					progress: "执行未完成，请在任务详情核对失败原因和目标数据，勿重复提交。",
				});
			} else patch({ progress: status === "running" ? "正在写入并核验" : "等待执行结果" });
		} catch {
			patch({ error: "无法读取本次执行记录，请稍后刷新或查看任务详情。" });
		} finally {
			inFlight.current = false;
			patch({ busy: false });
		}
	}

	return (
		<div
			style={{
				display: "grid",
				gap: 12,
				borderTop: "1px solid var(--ant-color-border-secondary, #eee)",
				paddingTop: 16,
			}}
		>
			<Typography.Text strong>单文件确认入库</Typography.Text>
			<Typography.Text type="secondary" style={{ wordBreak: "break-all" }}>
				文件 SHA-256　{file.fileHash}
			</Typography.Text>
			<Typography.Text type="secondary">
				请按来源清单填写预期范围。当前批次预设为 50～650 秒，步长 0.1 秒。只向项目专用表追加，保留已有记录。
			</Typography.Text>
			<div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit,minmax(220px,1fr))", gap: 12 }}>
				<div>
					目标数据源
					<Select
						style={{ width: "100%" }}
						aria-label="目标数据源"
						placeholder="选择 PostgreSQL 数据源"
						disabled={locked}
						value={targetDataSourceId}
						onChange={(id) =>
							edit({
								targetDataSourceId: id,
								project: undefined,
								choice: undefined,
								caseKey: file.originalName.replace(/[.]res$/i, ""),
							})
						}
						options={choices.map((t) => ({ value: t.id, label: t.name }))}
					/>
				</div>
				{targetDataSourceId && (
					<ResProjectPicker
						key={targetDataSourceId}
						source={targetDataSourceId}
						value={draft.project}
						disabled={!!locked}
						onChange={(project) =>
							edit({
								project,
								targetTable: project.table,
								choice: undefined,
								caseKey: file.originalName.replace(/[.]res$/i, ""),
							})
						}
					/>
				)}
			</div>
			{draft.project && targetDataSourceId && !taskId && (
				<ResCaseSelector
					key={file.fileId + draft.project.projectId}
					source={targetDataSourceId}
					file={file}
					project={draft.project}
					choice={draft.choice}
					disabled={!!locked}
					onChange={(choice) => edit({ choice, caseKey: choice?.caseKey ?? caseKey })}
				/>
			)}
			{taskId && <Typography.Text>已登记算例　{caseKey}</Typography.Text>}
			<Space wrap>
				<label htmlFor="res-start">
					预期起点（秒）
					<Input
						style={{ width: 115 }}
						id="res-start"
						aria-label="预期起点"
						disabled={locked}
						value={startTimeS}
						onChange={(e) => edit({ startTimeS: e.target.value.trim() })}
					/>
				</label>
				<label htmlFor="res-end">
					预期终点（秒）
					<Input
						style={{ width: 115 }}
						id="res-end"
						aria-label="预期终点"
						disabled={locked}
						value={endTimeS}
						onChange={(e) => edit({ endTimeS: e.target.value.trim() })}
					/>
				</label>
				<label htmlFor="res-count">
					预期行数{" "}
					<Input
						style={{ width: 100 }}
						id="res-count"
						aria-label="预期行数"
						disabled={locked}
						value={expectedRows}
						onChange={(e) => edit({ expectedRows: e.target.value.trim() })}
					/>
				</label>
			</Space>
			{!taskId && (
				<>
					{!caseOK && (
						<Typography.Text type="danger">算例标识只能使用英文字母、数字、点、下划线和短横线。</Typography.Text>
					)}
					{!choices.length && (
						<Typography.Text type="warning">没有可用的 PostgreSQL 目标，请核对数据源和项目权限。</Typography.Text>
					)}
					{!tableOK && (
						<Typography.Text type="danger">
							目标表须采用小写 schema.table 格式，例如 public.ods_wind_res_series_one。目标表须提前建好并符合 RES-01
							结构。
						</Typography.Text>
					)}
					{!coverageOK && (
						<Alert
							type="warning"
							showIcon
							message={
								"实测 " +
								profile.startTime +
								"～" +
								profile.endTime +
								" 秒，共 " +
								profile.rowCount +
								" 行。请核实预期范围和 0.1 秒步长，存在缺口时不能入库。"
							}
						/>
					)}
					<Checkbox
						checked={draft.confirmed}
						disabled={!ready || locked || disabled}
						onChange={(e) => patch({ confirmed: e.target.checked })}
					>
						我已核对文件、工况、完整时间范围和目标表，确认入库当前文件
					</Checkbox>
				</>
			)}
			{draft.error && <Alert type="error" showIcon message={draft.error} />}
			{draft.progress && (
				<Alert type={draft.failed ? "error" : draft.complete ? "success" : "info"} showIcon message={draft.progress} />
			)}
			<Space wrap>
				{!draft.submitted && (
					<Button
						type="primary"
						loading={draft.busy}
						disabled={disabled || !draft.confirmed || !ready}
						onClick={() => void submit()}
					>
						{taskId ? "继续原任务" : "确认入库"}
					</Button>
				)}
				{taskId && (
					<a href={`/foundation/data-sources/access/${taskId}`} target="_blank" rel="noreferrer">
						任务 #{taskId} · 审批与执行记录
					</a>
				)}
				{executionId && !draft.complete && (
					<Button loading={draft.busy} onClick={() => void refresh()}>
						刷新执行结果
					</Button>
				)}
			</Space>
		</div>
	);
}
