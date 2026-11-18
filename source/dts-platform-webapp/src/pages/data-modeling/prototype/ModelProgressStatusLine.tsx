import { type ReactNode, useCallback, useEffect, useRef, useState } from "react";
import { modelCurrentProgressLabel } from "@/api/modelCurrentProgress";
import { getReleaseProgress, type ReleaseProgressModel } from "@/api/modelReleaseProgressApi";
import { checkModels, type ModelCheckResult } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { progressRefreshDelay } from "./ModelReleaseProgressDialog";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

/** The build and release dialogs of the editor read the same environment. */
const ENVIRONMENT = "dev";

type CheckState =
	| { kind: "none" }
	| { kind: "running" }
	| { kind: "done"; result: ModelCheckResult }
	| { kind: "error"; message: string };

const blockingCount = (check: ModelCheckResult) =>
	[...check.general, ...check.models.flatMap((model) => model.issues)].filter((issue) => issue.blocking).length;

/** The current state owns the wording. The structure check can also report findings before the first build. */
export function progressPhrase(row: ReleaseProgressModel | null): string | null {
	if (!row?.progress) return null;
	const progress = row.progress;
	if (row.structure === "NONE" &&
		["MODEL_BUILD_REQUIRED", "MODEL_STRUCTURE_REQUIRED"].includes(progress.reasonCode)) return null;
	return modelCurrentProgressLabel(progress.state) + " · " + progress.message;
}

export function ModelProgressStatusLine({
	model,
	dirty,
	uncommittedDraft,
	implementationRevision = 0,
	canMaintain,
	refreshKey = 0,
	showInlineCheck = true,
	onOpenRelease,
}: {
	model: ModelSpecView | null;
	dirty: boolean;
	/** A processing draft is saved but not yet submitted. */
	uncommittedDraft: boolean;
	/** Goes up with every submitted processing; 0 while unknown. */
	implementationRevision?: number;
	canMaintain: boolean;
	refreshKey?: number;
	showInlineCheck?: boolean;
	onOpenRelease: () => void;
}) {
	const id = model?.id || "";
	const planId = model?.planId || "";
	const revision = model?.revision || 0;
	const [row, setRow] = useState<ReleaseProgressModel | null>(null);
	const [readState, setReadState] = useState<"loading" | "ready" | "error">("loading");
	const [check, setCheck] = useState<CheckState>({ kind: "none" });
	const [showIssues, setShowIssues] = useState(false);
	const [pollTick, setPollTick] = useState(0);
	const readSequence = useRef(0);
	const checkSequence = useRef(0);
	const seenImplementation = useRef(0);
	// Only a submitted processing with nothing else pending is checked; saving a definition is not.
	const pending = useRef(false);
	pending.current = dirty || uncommittedDraft;

	const read = useCallback(async () => {
		if (!id || !planId) return;
		const sequence = ++readSequence.current;
		try {
			const progress = await getReleaseProgress(planId, { environment: ENVIRONMENT, modelSpecIds: [id] });
			if (sequence !== readSequence.current) return;
			setRow(progress.models.find((item) => item.modelSpecId === id) || null);
			setReadState("ready");
		} catch {
			// The line is a hint only; the dialog shows the reason when it cannot be read.
			if (sequence === readSequence.current) setReadState("error");
		}
	}, [id, planId]);

	const runCheck = useCallback(async () => {
		if (!id || !planId || !canMaintain) return;
		const sequence = ++checkSequence.current;
		setCheck({ kind: "running" });
		try {
			const result = await checkModels(planId, { environment: ENVIRONMENT, modelSpecIds: [id] });
			if (sequence === checkSequence.current) setCheck({ kind: "done", result });
		} catch (error) {
			if (sequence === checkSequence.current) {
				setCheck({ kind: "error", message: normalizeModelingRequestFailure(error, "检查失败。").message });
			}
		}
	}, [id, planId, canMaintain]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: revisions and refreshKey invalidate the displayed progress.
	useEffect(() => {
		setRow(null);
		setReadState("loading");
		void read();
		return () => {
			readSequence.current++;
		};
	}, [read, revision, implementationRevision, refreshKey]);

	// Either a new design or submitted processing makes an earlier check out of date.
	// biome-ignore lint/correctness/useExhaustiveDependencies: revisions invalidate the check.
	useEffect(() => {
		setCheck({ kind: "none" });
		setShowIssues(false);
		checkSequence.current++;
	}, [revision, implementationRevision]);

	// A submitted processing is checked right away, as the submit button promises.
	useEffect(() => {
		if (!implementationRevision) return;
		const previous = seenImplementation.current;
		seenImplementation.current = implementationRevision;
		if (previous && implementationRevision > previous && !pending.current) void runCheck();
	}, [implementationRevision, runCheck]);

	const refreshAfter = progressRefreshDelay(row ? { models: [row] } : null);
	// biome-ignore lint/correctness/useExhaustiveDependencies: pollTick re-arms the timer after every background read.
	useEffect(() => {
		if (!refreshAfter) return;
		const timer = setTimeout(() => void read().then(() => setPollTick((tick) => tick + 1)), refreshAfter);
		return () => clearTimeout(timer);
	}, [refreshAfter, read, pollTick]);

	if (!model) return <output className="dmx-progress-status" data-tone="warning">草稿 · 未保存</output>;
	if (dirty) return <output className="dmx-progress-status" data-tone="warning">有修改未保存</output>;
	if (uncommittedDraft) return <output className="dmx-progress-status" data-tone="warning">加工配置未提交</output>;

	const phrase = progressPhrase(row);
	const openRelease = (text: string) => (
		<Button onClick={onOpenRelease} title="打开构建" type="link">
			{text}
		</Button>
	);
	let body: ReactNode;
	if (phrase) {
		body = openRelease(phrase);
	} else if (readState !== "ready" && check.kind === "none") {
		body = (
			<span title={readState === "error" ? "进度读取失败" : undefined}>
				{readState === "loading" ? "读取进度…" : readState === "error" ? "进度读取失败" : null}
			</span>
		);
	} else if (check.kind === "running") {
		body = "检查中…";
	} else if (check.kind === "error") {
		body = (
			<Button onClick={() => void runCheck()} title={check.message} type="link">
				检查失败，点此重试
			</Button>
		);
	} else if (check.kind === "done" && blockingCount(check.result) > 0) {
		body = (
			<Button aria-expanded={showIssues} onClick={() => setShowIssues((shown) => !shown)} type="link">
				检查未通过（{blockingCount(check.result)} 项）
			</Button>
		);
	} else if (check.kind === "done") {
		body = openRelease("已检查，尚未创建表结构");
	} else {
		body = (
			<>
				<span>尚未创建表结构</span>
				{canMaintain && showInlineCheck ? (
					<Button onClick={() => void runCheck()} type="link">
						检查
					</Button>
				) : null}
			</>
		);
	}
	const tone =
		check.kind === "error" || (check.kind === "done" && blockingCount(check.result) > 0) ? "danger" : "neutral";
	return (
		<div className="dmx-progress-status" data-tone={tone}>
			<output aria-live="polite">{body}</output>
			{showIssues && check.kind === "done" ? (
				<div className="dmx-progress-status__issues">
					<ModelCheckSummary check={check.result} />
				</div>
			) : null}
		</div>
	);
}
