import { useCallback, useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { getModelAssetOutput, type ModelAssetOutput } from "@/api/modelAssetOutputApi";
import { registerModelData, retryModelRegistrationTask } from "@/api/modelIngestionTargetApi";
import {
	CatalogDatasetGovernanceSummaryEditor,
	type UnsavedEditorHandle,
} from "../CatalogDatasetGovernanceSummaryEditor";
import { ModelAnalysisPreparationAction } from "@/pages/data-modeling/prototype/ModelAnalysisPreparationAction";
import { ModelWorkbenchNavigationGuard } from "@/pages/data-modeling/prototype/ModelWorkbenchNavigationGuard";
import { Button } from "@/pages/data-modeling/prototype/PrototypePrimitives";
import {
	type ModelDataManagementFocus,
	resolveModelingReturnTo,
} from "@/pages/data-modeling/prototype/modelDataManagementLink";

const OUTPUT_LABELS: Record<ModelAssetOutput["state"], string> = {
	UNVERIFIED: "当前模型版本尚无已核验的物理产出",
	IDENTITY_UNAVAILABLE: "物理产出的数据源身份待确认",
	UNREGISTERED: "物理产出已核验，资产尚未登记",
	REGISTERED: "资产已登记",
};

export function ModelDataOperationsPanel({
	modelSpecId,
	environment,
	candidateId,
	focus,
	returnTo,
}: {
	modelSpecId: string;
	environment: string;
	candidateId?: string;
	focus?: ModelDataManagementFocus;
	returnTo?: string;
}) {
	const [value, setValue] = useState<ModelAssetOutput | null>(null);
	const [failure, setFailure] = useState("");
	const [busy, setBusy] = useState(false);
	const [catalogGuard, setCatalogGuard] = useState<UnsavedEditorHandle | null>(null);
	const saving = useRef(false);
	const sequence = useRef(0);
	const load = useCallback(async () => {
		const request = ++sequence.current;
		setBusy(true);
		setFailure("");
		try {
			const output = await getModelAssetOutput(modelSpecId, environment, candidateId);
			if (request !== sequence.current) return;
			if (output.modelSpecId !== modelSpecId || output.environment !== environment) {
				throw new Error("模型产出范围已变化，请刷新后重试");
			}
			setValue(output);
		} catch (error) {
			if (request === sequence.current) setFailure(error instanceof Error ? error.message : "模型产出读取失败");
		} finally {
			if (request === sequence.current) setBusy(false);
		}
	}, [modelSpecId, environment, candidateId]);
	useEffect(() => {
		setValue(null);
		void load();
		return () => {
			sequence.current++;
		};
	}, [load]);

	const backToModel = resolveModelingReturnTo(returnTo);
	const dirty = Boolean(catalogGuard?.dirty);
	const canCommand = !busy && !failure && !dirty;
	const task = value?.task;
	const failed = task?.state === "FAILED";
	const queued = task?.state === "PENDING";
	useEffect(() => {
		if (!queued || busy || failure || dirty) return;
		const timer = setTimeout(() => void load(), 5000);
		return () => clearTimeout(timer);
	}, [queued, busy, failure, dirty, load]);
	const runRegistration = async (action: () => Promise<unknown>) => {
		if (!canCommand) return;
		setBusy(true);
		try {
			await action();
			await load();
		} catch (error) {
			setFailure(error instanceof Error ? error.message : "资产登记请求失败");
		} finally {
			setBusy(false);
		}
	};

	return (
		<section className="dmx-editor-panel" aria-label="模型产出登记">
			<h3>模型产出登记{value ? ` · ${value.modelName}` : ""}</h3>
			{failure ? (
				<div role="alert">
					{failure}
					<Button disabled={busy || dirty} onClick={() => void load()}>
						重试
					</Button>
				</div>
			) : null}
			{busy && !value ? <p>正在读取当前目标和资产状态…</p> : null}
			{value ? (
				<>
					<p>
						{OUTPUT_LABELS[value.state]}
						{value.relation ? ` · ${value.relation}` : ""}
					</p>
					{backToModel ? <Link to={backToModel}>返回模型</Link> : null}
					<Link
						to={`/data-modeling/dimensions/workbench?modelSpecId=${encodeURIComponent(modelSpecId)}&step=definition&environment=${encodeURIComponent(environment)}`}
					>
						编辑模型
					</Link>
					{queued ? <p className="dmx-capability-note">资产登记排队中。</p> : null}
					{failed ? (
						<div role="alert" className="dmx-request-state">
							<strong>资产登记失败</strong>
							<p>
								{task.errorMessage || "登记未完成"}（{task.errorCode || "未提供错误码"}），已尝试 {task.attempts} 次。
							</p>
							{task.canRetry ? (
								<Button
									disabled={!canCommand}
									onClick={() => void runRegistration(() => retryModelRegistrationTask(task))}
								>
									重试登记
								</Button>
							) : null}
						</div>
					) : null}
					{value.registration ? (
						<Button
							disabled={!canCommand}
							onClick={() => {
								const command = value.registration;
								if (command) void runRegistration(() => registerModelData(modelSpecId, command));
							}}
						>
							登记数据资产
						</Button>
					) : null}
					{value.datasetId ? (
						<p>
							<Link to={`/governance/rules/config/tables/${encodeURIComponent(value.datasetId)}`}>
								按表配置质量规则
							</Link>
						</p>
					) : focus === "quality" ? (
						<p className="dmx-capability-note">资产登记完成后，才能在质量管控中为它配置规则。</p>
					) : null}
					{value.sourceModel && value.relation ? (
						<p>
							<Link to="/foundation/data-sources/access/new">配置数据接入</Link>
						</p>
					) : null}
					{value.datasetId ? (
						<ModelAnalysisPreparationAction
							modelSpecId={modelSpecId}
							revision={value.modelRevision}
							checksum={value.modelChecksum}
							datasetId={value.datasetId}
							canMaintain={canCommand}
						/>
					) : null}
					{value.datasetId ? (
						<CatalogDatasetGovernanceSummaryEditor
							key={value.datasetId}
							datasetId={value.datasetId}
							canMaintain={!busy && !failure}
							onSaved={() => void load()}
							onNavigationGuardChange={setCatalogGuard}
						/>
					) : null}
				</>
			) : null}
			<ModelWorkbenchNavigationGuard
				dirty={dirty}
				savingRef={saving}
				onSave={async () => {
					saving.current = true;
					try {
						return !catalogGuard?.dirty || (await catalogGuard.save());
					} finally {
						saving.current = false;
					}
				}}
				onDiscard={() => catalogGuard?.discard()}
			/>
		</section>
	);
}
