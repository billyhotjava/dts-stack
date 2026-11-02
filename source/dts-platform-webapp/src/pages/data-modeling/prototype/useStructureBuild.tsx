import { useCallback, useEffect, useRef, useState } from "react";
import { getReleaseCandidate, type StructureBuildResult, startStructureBuild } from "@/api/modelSpecApi";
import type { CanonicalModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { compileSelectedModels } from "./services/compileSelectedModels";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const POLL_MS = 5000;
const RUNNING = new Set(["DRAFT", "BUILDING"]);

export type StructureBuildState = "idle" | "starting" | "running" | "ready" | "failed" | "kept";

/**
 * Stage 4 "建表": creates the selected tables without upstream data while ODS still waits for ingestion. The
 * structure build is not a release, so its progress is read here and shown in the build dialog only.
 */
export function useStructureBuild({
	planId,
	environment,
	selection,
	modelIds,
}: {
	planId: string;
	environment: string;
	selection: CanonicalModelSpecView[];
	modelIds: string[];
}) {
	const [state, setState] = useState<StructureBuildState>("idle");
	const [result, setResult] = useState<StructureBuildResult | null>(null);
	const [failure, setFailure] = useState("");
	const [pollTick, setPollTick] = useState(0);
	const intent = useRef<{ signature: string; key: string } | null>(null);
	const scopeKey = `${planId}|${environment}|${modelIds.join(",")}`;

	// biome-ignore lint/correctness/useExhaustiveDependencies: a new model scope starts a new structure build.
	useEffect(() => {
		setState("idle");
		setResult(null);
		setFailure("");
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

	const start = useCallback(async () => {
		if (!planId || !modelIds.length || state === "starting" || state === "running") return;
		setState("starting");
		setFailure("");
		try {
			await compileSelectedModels(selection);
			if (intent.current?.signature !== scopeKey) intent.current = { signature: scopeKey, key: crypto.randomUUID() };
			const started = await startStructureBuild(planId, intent.current.key, { environment, modelSpecIds: modelIds });
			intent.current = null;
			setResult(started);
			setState(
				!started.build
					? "kept"
					: RUNNING.has(started.build.status)
						? "running"
						: started.build.status === "STRUCTURE_READY"
							? "ready"
							: "failed",
			);
		} catch (error) {
			setFailure(normalizeModelingRequestFailure(error, "建表请求失败。").message);
			setState("idle");
		}
	}, [planId, modelIds, state, selection, scopeKey, environment]);

	const counts: Record<string, number> = {};
	for (const target of result?.targets || []) counts[target.action] = (counts[target.action] || 0) + 1;
	const built = (counts.CREATE || 0) + (counts.REBUILD || 0) + (counts.PREPARE_ODS || 0);
	const message =
		state === "starting"
			? "正在检查并发起建表…"
			: state === "running"
				? `建表中：${built} 张表${counts.KEEP ? `，${counts.KEEP} 张已存在且字段一致，保留原有数据` : ""}`
				: state === "ready"
					? `表已建好（${built} 张）。ODS 接入数据后再开始构建。`
					: state === "kept"
						? "所选模型的表都已存在且字段一致，无需建表。ODS 接入数据后再开始构建。"
						: state === "failed"
							? "建表失败，请到运维中心查看本次运行日志后重试。"
							: "";
	return {
		state,
		busy: state === "starting" || state === "running",
		label: state === "starting" ? "处理中…" : state === "running" ? "建表中…" : "建表",
		message,
		failure,
		start,
	};
}
