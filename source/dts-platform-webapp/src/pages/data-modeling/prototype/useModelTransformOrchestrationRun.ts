import { useEffect, useRef, useState } from "react";
import {
	executePipelineOrchestration,
	getPipelineOrchestrationRun,
	type PipelineOrchestrationExecuteResult,
	type TransformPipeline,
} from "./services/modelTransformPipeline";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

type RunState = { modelId: string; key: string } & (
	| { phase: "submitting"; dryRun: boolean }
	| { phase: "failed"; message: string }
	| { phase: "result"; value: PipelineOrchestrationExecuteResult; pollingError?: string }
);

const ACTIVE_STATUSES = new Set(["PENDING", "RUNNING", "WAITING"]);
const POLL_DELAY_MS = 1500;

function isActive(value: PipelineOrchestrationExecuteResult): boolean {
	return !value.execution.dryRun && ACTIVE_STATUSES.has(value.execution.overallStatus);
}

export function useModelTransformOrchestrationRun(modelId: string | undefined) {
	const [state, setState] = useState<RunState | null>(null);
	const currentModel = useRef(modelId);
	const submission = useRef(0);
	currentModel.current = modelId;
	useEffect(
		() => () => {
			submission.current += 1;
		},
		[],
	);

	const run = state?.modelId === modelId ? state : null;
	const result = run?.phase === "result" ? run : null;
	const active = Boolean(result && isActive(result.value));
	const runId = result?.value.execution.runId;
	const revision = result?.value.modelRevision;
	const checksum = result?.value.modelChecksum;
	const paused = Boolean(result?.pollingError);

	useEffect(() => {
		if (!modelId || !runId || !active || paused) return;
		const controller = new AbortController();
		let timer: number;
		const updateResult = (update: (previous: Extract<RunState, { phase: "result" }>) => RunState) => {
			setState((previous) =>
				previous?.phase === "result" && previous.modelId === modelId && previous.value.execution.runId === runId
					? update(previous)
					: previous,
			);
		};

		const read = async () => {
			try {
				const value = await getPipelineOrchestrationRun(modelId, runId, controller.signal);
				if (controller.signal.aborted) return;
				if (
					value.execution.runId !== runId ||
					value.execution.dryRun ||
					value.modelSpecId !== modelId ||
					value.modelRevision !== revision ||
					value.modelChecksum !== checksum
				) {
					throw new Error("读取到的编排运行与当前跟踪的运行不一致");
				}
				updateResult((previous) => ({ ...previous, value }));
				if (isActive(value)) timer = window.setTimeout(() => void read(), POLL_DELAY_MS);
			} catch (error) {
				if (controller.signal.aborted) return;
				const { message } = normalizeModelingRequestFailure(error, "读取运行状态失败");
				updateResult((previous) => ({ ...previous, pollingError: message }));
			}
		};

		timer = window.setTimeout(() => void read(), POLL_DELAY_MS);
		return () => {
			window.clearTimeout(timer);
			controller.abort();
		};
	}, [active, checksum, modelId, paused, revision, runId]);

	const start = async (
		owner: NonNullable<ModelSpecDraft["base"]>,
		pipeline: TransformPipeline,
		key: string,
		dryRun: boolean,
	) => {
		const id = ++submission.current;
		const request = { modelId: owner.id, key };
		setState({ ...request, phase: "submitting", dryRun });
		try {
			const value = await executePipelineOrchestration(owner.id, pipeline, {
				dryRun,
				maxPreviewRows: 50,
				modelRevision: owner.revision,
				modelChecksum: owner.checksum,
			});
			if (submission.current !== id || currentModel.current !== owner.id) return;
			if (
				value.modelSpecId !== owner.id ||
				value.modelRevision !== owner.revision ||
				value.modelChecksum !== owner.checksum ||
				value.execution.dryRun !== dryRun
			) {
				throw new Error("编排响应与本次提交不一致，请核对运行状态");
			}
			if (isActive(value) && !value.execution.runId) throw new Error("未收到编排运行编号，请先核对提交结果");
			setState({ ...request, phase: "result", value });
		} catch (error) {
			if (submission.current !== id || currentModel.current !== owner.id) return;
			const { message } = normalizeModelingRequestFailure(error, "编排执行失败，请检查节点配置后重试");
			setState({ ...request, phase: "failed", message });
		}
	};

	const resume = () =>
		setState((previous) =>
			previous?.phase === "result" && previous.modelId === modelId
				? { ...previous, pollingError: undefined }
				: previous,
		);

	return { run, start, resume, busy: active || run?.phase === "submitting" };
}
