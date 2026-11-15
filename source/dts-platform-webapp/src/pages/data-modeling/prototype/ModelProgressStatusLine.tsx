import { type ReactNode, useCallback, useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { getReleaseProgress, type ReleaseProgressModel } from "@/api/modelReleaseProgressApi";
import { checkModels, type ModelCheckResult } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { DATA_LABELS, progressRefreshDelay } from "./ModelReleaseProgressDialog";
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

/** What the model's row says, in one short phrase; null while nothing is built for this revision, when the check decides. */
export function progressPhrase(row: ReleaseProgressModel | null): string | null {
	if (!row || row.data === "OUTDATED") return null;
	if (row.data === "WAITING_DATA") {
		return row.waitingFor.length ? `表已建 · 等待 ${row.waitingFor.join("、")} 接入数据` : "表已建 · 等待接入数据";
	}
	if (row.data === "TRIAL_PASSED") return "试算通过，可发布";
	if (row.data !== "NONE") return DATA_LABELS[row.data];
	if (row.structure === "BUILDING") return "建表中";
	if (row.structure === "FAILED") return "建表失败";
	if (row.structure === "READY") return "表已建，未试算";
	return null;
}

/**
 * The toolbar line "r3 · 试算中": where the model stands between saving and publishing. The check runs by itself
 * after the processing is submitted (its revision went up while the page was open) or when asked; opening the editor only reads the
 * progress, which is cheap. Mount it with the model id as key, so another model starts from a clean line.
 */
export function ModelProgressStatusLine({
	model,
	dirty,
	uncommittedDraft,
	implementationRevision = 0,
	canMaintain,
	refreshKey = 0,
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

	if (!model) return <output className="dmx-progress-status">草稿 · 未保存</output>;
	const prefix = `r${revision}`;
	if (dirty) return <output className="dmx-progress-status">{prefix} · 有修改未保存</output>;
	if (uncommittedDraft) return <output className="dmx-progress-status">{prefix} · 加工配置未提交</output>;

	const phrase = progressPhrase(row);
	const rebuild = row?.data === "OUTDATED";
	const openRelease = (text: string) => (
		<Button onClick={onOpenRelease} title="打开构建与发布" type="link">
			{prefix} · {text}
		</Button>
	);
	let body: ReactNode;
	if (phrase && row?.data === "WAITING_DATA") {
		body = (
			<>
				<Link title="到数据接入配置或运行接入任务" to="/foundation/data-sources">
					{prefix} · {phrase}
				</Link>
				<span className="dmx-table-muted">，接入后需单独发起数据运行</span>
			</>
		);
	} else if (phrase) {
		body = openRelease(phrase);
	} else if (readState !== "ready" && check.kind === "none") {
		body = (
			<span title={readState === "error" ? "进度读取失败" : undefined}>
				{readState === "loading" ? `${prefix} · 读取进度…` : prefix}
			</span>
		);
	} else if (check.kind === "running") {
		body = `${prefix} · 检查中…`;
	} else if (check.kind === "error") {
		body = (
			<Button onClick={() => void runCheck()} title={check.message} type="link">
				{prefix} · 检查失败，点此重试
			</Button>
		);
	} else if (check.kind === "done" && blockingCount(check.result) > 0) {
		body = (
			<Button aria-expanded={showIssues} onClick={() => setShowIssues((shown) => !shown)} type="link">
				{prefix} · 检查未通过（{blockingCount(check.result)} 项）
			</Button>
		);
	} else if (check.kind === "done") {
		body = openRelease(rebuild ? "已检查，待重新构建" : "已检查，未构建");
	} else {
		body = (
			<>
				<span>
					{prefix} · {rebuild ? DATA_LABELS.OUTDATED : "未构建"}
				</span>
				{canMaintain ? (
					<Button onClick={() => void runCheck()} type="link">
						检查
					</Button>
				) : null}
			</>
		);
	}
	return (
		<div className="dmx-progress-status">
			<output aria-live="polite">{body}</output>
			{showIssues && check.kind === "done" ? (
				<div className="dmx-progress-status__issues">
					<ModelCheckSummary check={check.result} />
				</div>
			) : null}
		</div>
	);
}
