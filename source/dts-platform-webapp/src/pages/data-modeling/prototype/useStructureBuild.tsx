import { useCallback, useEffect, useRef, useState } from "react";
import { startReleaseProgressBuild } from "@/api/modelReleaseProgressApi";
import {
	type BuildWait,
	cancelBuildWaits,
	getReleaseCandidate,
	listBuildWaits,
	type MaterializationPlanStrategy,
	type StructureBuildResult,
} from "@/api/modelSpecApi";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { compileSelectedModels } from "./services/compileSelectedModels";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const POLL_MS = 5000;
const RUNNING = new Set(["DRAFT", "BUILDING"]);

export type StructureBuildState = "idle" | "starting" | "running" | "ready" | "failed" | "kept";

/** Plain summary of the selected models' waits: how many started, which ODS tables the rest wait for. */
export function describeBuildWaits(waits: BuildWait[], names: Map<string, string>) {
	const waiting = waits.filter((wait) => wait.status === "WAITING");
	const started = waits.filter((wait) => wait.status === "STARTED");
	const tables = Array.from(new Set(waiting.flatMap((wait) => wait.waitingFor))).sort();
	const parts: string[] = [];
	if (started.length) parts.push(`${started.length} 个模型已开始试算`);
	if (waiting.length) {
		parts.push(
			tables.length
				? `${waiting.length} 个模型等待 ${tables.join("、")} 接入数据，数据到了自动试算`
				: `${waiting.length} 个模型等待试算，正在检查 ODS 数据`,
		);
	}
	const dropped = waits
		.filter((wait) => wait.status === "DROPPED")
		.map(
			(wait) =>
				`${names.get(wait.modelSpecId) || wait.modelSpecId}：${wait.outcomeMessage || wait.outcomeCode || "未能自动试算"}`,
		);
	return { summary: parts.length ? `${parts.join("；")}。` : "", dropped, waiting: waiting.length };
}

/**
 * Stage 4 "建表" and the stage 5 wait for ODS data. One click creates the missing tables without upstream data and
 * records every selected model as waiting; the server starts the trial build of each model as soon as its ODS tables
 * have data. Progress is read here and shown in the build dialog.
 */
export function useStructureBuild({
	planId,
	environment,
	selection,
	modelIds,
	strategy,
	enabled = true,
	onTrialStarted,
}: {
	planId: string;
	environment: string;
	selection: CanonicalModelSpecView[];
	modelIds: string[];
	strategy?: MaterializationPlanStrategy;
	enabled?: boolean;
	onTrialStarted?: () => void;
}) {
	const [state, setState] = useState<StructureBuildState>("idle");
	const [result, setResult] = useState<StructureBuildResult | null>(null);
	const [failure, setFailure] = useState("");
	/** The server's progress when nothing new had to be built (a replay, or trials already running). */
	const [serverNote, setServerNote] = useState("");
	const [pollTick, setPollTick] = useState(0);
	const [waits, setWaits] = useState<BuildWait[]>([]);
	// immediate: read now (dialog opened, build requested); otherwise read again after POLL_MS while something waits.
	const [waitRead, setWaitRead] = useState({ tick: 0, immediate: true });
	const [cancelling, setCancelling] = useState(false);
	const [cancelNotice, setCancelNotice] = useState("");
	const intent = useRef<{ signature: string; key: string } | null>(null);
	const startedIds = useRef<Set<string>>(new Set());
	const firstWaitRead = useRef(true);
	const onTrialStartedRef = useRef(onTrialStarted);
	onTrialStartedRef.current = onTrialStarted;
	const scopeKey = `${planId}|${environment}|${modelIds.join(",")}`;

	// biome-ignore lint/correctness/useExhaustiveDependencies: a new model scope starts a new structure build.
	useEffect(() => {
		setState("idle");
		setResult(null);
		setFailure("");
		setServerNote("");
		setCancelNotice("");
		setWaits([]);
		setWaitRead((read) => ({ tick: read.tick + 1, immediate: true }));
		startedIds.current = new Set();
		firstWaitRead.current = true;
	}, [scopeKey]);

	const buildId = result?.build?.id || "";
	// biome-ignore lint/correctness/useExhaustiveDependencies: pollTick schedules the next read while the build runs.
	useEffect(() => {
		if (state !== "running" || !buildId || !planId) return;
		let active = true;
		const timer = setTimeout(() => {
			void getReleaseCandidate(planId, buildId)
				.then((candidate) => {
					if (!active) return;
					setResult((current) => (current ? { ...current, build: candidate } : current));
					if (RUNNING.has(candidate.status)) setPollTick((tick) => tick + 1);
					else setState(candidate.status === "STRUCTURE_READY" ? "ready" : "failed");
				})
				.catch(() => {
					if (active) setPollTick((tick) => tick + 1);
				});
		}, POLL_MS);
		return () => {
			active = false;
			clearTimeout(timer);
		};
	}, [state, buildId, planId, pollTick]);

	const hasWaiting = waits.some((wait) => wait.status === "WAITING");
	const structureRunning = state === "running";
	// Read the waits when the dialog opens or a build is requested, then keep reading while a model still waits or the
	// structure build runs. A trial build that starts in the meantime refreshes the dialog.
	// biome-ignore lint/correctness/useExhaustiveDependencies: waitRead schedules the next read; scopeKey covers the ids.
	useEffect(() => {
		if (!enabled || !planId || !environment || !modelIds.length) return;
		if (!waitRead.immediate && !hasWaiting && !structureRunning) return;
		let active = true;
		const timer = setTimeout(
			() => {
				void listBuildWaits(planId, environment)
					.then((rows) => {
						if (!active) return;
						const scope = new Set(modelIds);
						const selected = rows.filter((row) => scope.has(row.modelSpecId));
						let newlyStarted = false;
						for (const row of selected) {
							if (row.status !== "STARTED" || !row.candidateId || startedIds.current.has(row.candidateId)) continue;
							startedIds.current.add(row.candidateId);
							if (!firstWaitRead.current) newlyStarted = true;
						}
						firstWaitRead.current = false;
						setWaits(selected);
						if (newlyStarted) onTrialStartedRef.current?.();
					})
					.catch(() => undefined)
					.finally(() => {
						if (active) setWaitRead((read) => ({ tick: read.tick + 1, immediate: false }));
					});
			},
			waitRead.immediate ? 0 : POLL_MS,
		);
		return () => {
			active = false;
			clearTimeout(timer);
		};
	}, [enabled, scopeKey, waitRead, structureRunning]);

	const start = useCallback(async () => {
		if (!planId || !modelIds.length || state === "starting" || state === "running") return;
		setState("starting");
		setFailure("");
		setCancelNotice("");
		try {
			await compileSelectedModels(selection);
			if (intent.current?.signature !== scopeKey) intent.current = { signature: scopeKey, key: crypto.randomUUID() };
			// The coordinated entry also closes releases left behind by an earlier build of these models.
			const response = await startReleaseProgressBuild(planId, intent.current.key, {
				environment,
				modelSpecIds: modelIds,
				...(strategy ? { strategy } : {}),
			});
			intent.current = null;
			const started = response.structureBuild;
			setResult(started);
			setServerNote(started ? "" : response.progress.summary);
			setWaitRead((read) => ({ tick: read.tick + 1, immediate: true }));
			setState(
				!started
					? "idle"
					: !started.build
						? "kept"
						: RUNNING.has(started.build.status)
							? "running"
							: started.build.status === "STRUCTURE_READY"
								? "ready"
								: "failed",
			);
			onTrialStartedRef.current?.();
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "构建请求失败。").message);
			setState("idle");
		}
	}, [planId, modelIds, state, selection, scopeKey, environment, strategy]);

	const cancelWaiting = useCallback(async () => {
		const waiting = waits.filter((wait) => wait.status === "WAITING").map((wait) => wait.modelSpecId);
		if (!planId || !waiting.length || cancelling) return;
		setCancelling(true);
		setFailure("");
		setCancelNotice("");
		try {
			const { cancelled } = await cancelBuildWaits(planId, { environment, modelSpecIds: waiting });
			setCancelNotice(
				`已取消 ${cancelled} 个模型的等待。${cancelled < waiting.length ? "其余模型状态已变化，请查看最新进度。" : ""}`,
			);
			setWaitRead((read) => ({ tick: read.tick + 1, immediate: true }));
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "取消等待失败。").message);
		} finally {
			setCancelling(false);
		}
	}, [planId, environment, waits, cancelling]);

	const counts: Record<string, number> = {};
	for (const target of result?.targets || []) counts[target.action] = (counts[target.action] || 0) + 1;
	const built = (counts.CREATE || 0) + (counts.REBUILD || 0) + (counts.PREPARE_ODS || 0);
	const names = new Map(selection.map((model) => [model.id, model.name]));
	const described = describeBuildWaits(waits, names);
	const structureMessage =
		state === "starting"
			? "正在检查并发起建表…"
			: state === "running"
				? `建表中：${built} 张表${counts.KEEP ? `，${counts.KEEP} 张已存在且字段一致，保留原有数据` : ""}。建好后自动试算。`
				: state === "ready"
					? `表已建好（${built} 张）。`
					: state === "kept"
						? "所选模型的表都已存在且字段一致，无需建表。"
						: state === "failed"
							? "建表失败，请到运维中心查看本次运行日志后重试。"
							: "";
	const message = [
		structureMessage || serverNote,
		cancelNotice,
		state === "running" || state === "starting" ? "" : described.summary,
	]
		.filter(Boolean)
		.join("");
	return {
		state,
		busy: state === "starting" || state === "running" || cancelling,
		label: state === "starting" ? "处理中…" : state === "running" ? "建表中…" : "构建",
		message,
		failure,
		dropped: described.dropped,
		waiting: described.waiting,
		cancelling,
		start,
		cancelWaiting,
	};
}
