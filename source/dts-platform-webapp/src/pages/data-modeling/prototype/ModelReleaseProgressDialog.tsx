import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
	getReleaseProgress,
	type ReleaseProgress,
	type ReleaseProgressStructureState,
	startReleaseProgressBuild,
} from "@/api/modelReleaseProgressApi";
import { checkModels, type ModelCheckResult } from "@/api/modelSpecApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { DeliveryContainer } from "./DeliveryContainer";
import { IN_FLIGHT_REFRESH_MS } from "./ModelBuildProgressNotice";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { ModelCurrentProgressBadge } from "./ModelCurrentProgressBadge";
import { ModelModuleFactsPanel } from "./ModelModuleFactsPanel";
import { ModelWorkbenchPrimaryActions } from "./ModelWorkbenchHeader";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export const STRUCTURE_LABELS: Record<ReleaseProgressStructureState, string> = {
	NONE: "未建",
	BUILDING: "建表中",
	READY: "已就绪",
	FAILED: "建表失败",
};
export function releaseSelectionProblem(models: ModelSpecView[]): string {
	if (!models.length) return "请至少选择一个模型。";
	if (models.length > 100) return "一次最多构建 100 个模型。";
	if (models.some((model) => model.compatibilityMode !== "CANONICAL" || model.contractVersion !== 2))
		return "历史只读模型不能进入发布与构建链路。";
	if (models.some((model) => !model.planId)) return "所选模型尚未归属建模规划，不能启动构建。";
	if (new Set(models.map((model) => model.planId)).size !== 1) return "批量构建只能选择同一规划下的模型。";
	return "";
}
export const progressRefreshDelay = (progress: Pick<ReleaseProgress, "models"> | null) =>
	progress?.models.some((row) => row.progress?.state === "PROCESSING") ? IN_FLIGHT_REFRESH_MS : 0;

type Props = {
	models: ModelSpecView[];
	canMaintain: boolean;
	embedded?: boolean;
	onClose: () => void;
	onChanged?: () => void;
	initialEnvironment?: string;
	onEnvironmentChange?: (environment: string) => void;
};

/** One shared structure workflow. Data execution always starts from an explicit task run plan. */
export function ModelReleaseProgressDialog({
	models,
	canMaintain,
	embedded = false,
	onClose,
	onChanged,
	initialEnvironment = "dev",
	onEnvironmentChange,
}: Props) {
	const selection = useMemo(() => [...new Map(models.map((model) => [model.id, model])).values()], [models]);
	const problem = releaseSelectionProblem(selection);
	const planId = problem ? "" : selection[0].planId!;
	const ids = useMemo(() => selection.map((model) => model.id), [selection]);
	const [environment, setEnvironment] = useState(initialEnvironment);
	const [progress, setProgress] = useState<ReleaseProgress | null>(null);
	const [check, setCheck] = useState<ModelCheckResult | null>(null);
	const [loading, setLoading] = useState(true);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const [notice, setNotice] = useState("");
	const [pollTick, setPollTick] = useState(0);
	const epoch = useRef(0);
	const intent = useRef<string | null>(null);
	const load = useCallback(async () => {
		if (!planId) return;
		const request = ++epoch.current;
		setLoading(true);
		setFailure("");
		try {
			const result = await getReleaseProgress(planId, { environment, modelSpecIds: ids });
			if (request === epoch.current) setProgress(result);
		} catch (error) {
			if (request === epoch.current) {
				setProgress(null);
				setFailure(normalizeModelingRequestFailure(error, "构建进度读取失败。").message);
			}
		} finally {
			if (request === epoch.current) setLoading(false);
		}
	}, [planId, environment, ids]);
	useEffect(() => {
		setProgress(null);
		setCheck(null);
		setNotice("");
		intent.current = null;
		void load();
		return () => {
			epoch.current++;
		};
	}, [load]);
	const refreshAfter = progressRefreshDelay(progress);
	useEffect(() => {
		if (!refreshAfter || busy) return;
		const timer = setTimeout(() => void load().then(() => setPollTick((tick) => tick + 1)), refreshAfter);
		return () => clearTimeout(timer);
	}, [refreshAfter, busy, load, pollTick]);
	const runCheck = async () => {
		setBusy(true);
		setFailure("");
		try {
			setCheck(await checkModels(planId, { environment, modelSpecIds: ids }));
		} catch (error) {
			setCheck(null);
			setFailure(normalizeModelingRequestFailure(error, "结构检查失败。").message);
		} finally {
			setBusy(false);
		}
	};
	const build = async () => {
		setBusy(true);
		setFailure("");
		setNotice("");
		intent.current ??= crypto.randomUUID();
		let accepted = false;
		try {
			const result = await startReleaseProgressBuild(planId, intent.current, { environment, modelSpecIds: ids });
			setProgress(result.progress);
			accepted = true;
			intent.current = null;
			setNotice("表结构构建请求已提交。数据计算需另行确认运行计划。");
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "表结构构建未完成。").message);
		} finally {
			setBusy(false);
		}
		if (accepted) onChanged?.();
	};
	const actionButtons = (
		<>
			<Button disabled={busy || loading} onClick={() => void load()}>
				刷新进度
			</Button>
			<Button disabled={!canMaintain || busy || !environment.trim()} onClick={() => void runCheck()}>
				检查模型
			</Button>
			<Button
				primary
				disabled={
					!canMaintain || busy || loading || !progress || progress.primary.action !== "BUILD" || !environment.trim()
				}
				onClick={() => void build()}
			>
				{busy ? "处理中" : progress?.primary.label || "创建表结构"}
			</Button>
		</>
	);
	return (
		<DeliveryContainer embedded={embedded} onClose={onClose} title="构建">
			{problem ? (
				<RequestState kind="error" title="当前选择不能构建" description={problem} />
			) : (
				<>
					{embedded ? (
						<ModelWorkbenchPrimaryActions>
							<div className="dmx-editor-toolbar" role="toolbar" aria-label="结构与运行操作">
								{actionButtons}
							</div>
						</ModelWorkbenchPrimaryActions>
					) : null}
					<div className="dmx-release-env-bar">
						<div className="dmx-release-env-bar__desc">
							<strong>物理表结构构建与核验</strong>
							<span>
								基于已提交的模型设计与加工配置在目标环境创建或同步物理表结构；数据调度运行与质量检测独立管理。
							</span>
						</div>
						<label className="dmx-release-env-bar__field">
							<span>目标环境</span>
							<input
								aria-label="目标环境"
								value={environment}
								disabled={busy}
								onChange={(event) => {
									const next = event.target.value;
									setEnvironment(next);
									onEnvironmentChange?.(next);
								}}
							/>
						</label>
					</div>
					{!embedded ? <div className="dmx-dialog-actions">{actionButtons}</div> : null}
					{loading && !progress ? <RequestState kind="loading" title="正在读取构建进度" description="" /> : null}
					{failure ? <p role="alert">{failure}</p> : null}
					{notice ? <p role="status">{notice}</p> : null}
					{check ? <ModelCheckSummary check={check} /> : null}
					{progress && !(embedded && selection.length === 1) ? (
						<CompactTable
							columns={[
								{ title: "模型", dataIndex: "modelName", width: 180 },
								{
									title: "表结构",
									dataIndex: "structure",
									width: 100,
									render: (value) => STRUCTURE_LABELS[value as ReleaseProgressStructureState],
								},
								{
									title: "当前进度",
									key: "progress",
									render: (_, row) => (
										<div>
											<ModelCurrentProgressBadge progress={row.progress} />
											{row.note ? <div>{row.note}</div> : null}
										</div>
									),
								},
							]}
							dataSource={progress.models}
							rowKey="modelSpecId"
							pagination={false}
							scroll={{ x: 640 }}
						/>
					) : null}
					{selection.map((model) => (
						<ModelModuleFactsPanel key={model.id} model={model} defaultOpen={embedded && selection.length === 1} />
					))}
				</>
			)}
		</DeliveryContainer>
	);
}
