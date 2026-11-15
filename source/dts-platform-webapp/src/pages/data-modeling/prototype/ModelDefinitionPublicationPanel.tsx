import { useCallback, useEffect, useRef, useState } from "react";
import {
	type DefinitionCommandResult,
	type DefinitionPublicationFact,
	type DefinitionPublicationPage,
	type DefinitionPublicationVersion,
	type DefinitionRules,
	getDefinitionPublication,
	getDefinitionPublications,
	getDefinitionRules,
	type PublishDefinitionCommand,
	publishDefinition,
	type WithdrawDefinitionCommand,
	withdrawDefinition,
} from "@/api/modelDefinitionPublicationApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { newModelingIdempotencyKey } from "./modelingIdempotency";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

type Failure = ReturnType<typeof normalizeModelingRequestFailure>;
type Operation =
	| { kind: "publish"; command: PublishDefinitionCommand }
	| { kind: "withdraw"; publicationId: string; command: WithdrawDefinitionCommand };
const statusOf = (error: unknown) =>
	Number((error as { response?: { status?: number } } | null)?.response?.status || 0);
const inaccessible = (error: unknown) => [401, 403, 404].includes(statusOf(error));

/** Definition commands have their own facts and failures; data-delivery requests are never issued here. */
export function ModelDefinitionPublicationPanel({
	modelId,
	readOnly = false,
	onOpenRevision,
}: {
	modelId: string;
	readOnly?: boolean;
	onOpenRevision?: (revision: number) => void;
}) {
	const [fact, setFact] = useState<DefinitionPublicationFact | null>(null);
	const [history, setHistory] = useState<DefinitionPublicationPage | null>(null);
	const [factBusy, setFactBusy] = useState(true),
		[historyBusy, setHistoryBusy] = useState(true);
	const [factFailure, setFactFailure] = useState<Failure | null>(null),
		[historyFailure, setHistoryFailure] = useState<Failure | null>(null);
	const [rules, setRules] = useState<DefinitionRules | null>(null),
		[rulesBusy, setRulesBusy] = useState(false);
	const [rulesFailure, setRulesFailure] = useState<Failure | null>(null);
	const [comment, setComment] = useState(""),
		[sending, setSending] = useState(false);
	const [notice, setNotice] = useState<string | null>(null);
	const [actionFailure, setActionFailure] = useState<{ failure: Failure; uncertain: boolean } | null>(null);
	const generation = useRef(0),
		factRequest = useRef(0),
		historyRequest = useRef(0),
		ruleRequest = useRef(0);
	const historyCursor = useRef<string | null>(null);
	// Retain the exact logical request across an uncertain HTTP result; React rendering is not the request identity.
	const pending = useRef<Operation | null>(null),
		sendingRef = useRef(false);

	const loadFact = useCallback(async () => {
		const scope = generation.current,
			request = ++factRequest.current;
		setFactBusy(true);
		setFactFailure(null);
		try {
			const result = await getDefinitionPublication(modelId);
			if (scope === generation.current && request === factRequest.current) setFact(result);
		} catch (error) {
			if (scope === generation.current && request === factRequest.current) {
				if (inaccessible(error)) {
					historyRequest.current++;
					ruleRequest.current++;
					setFact(null);
					setHistory(null);
					setRules(null);
					setHistoryBusy(false);
					setRulesBusy(false);
				}
				setFactFailure(normalizeModelingRequestFailure(error, "定义发布状态读取失败，请重新读取。"));
			}
		} finally {
			if (scope === generation.current && request === factRequest.current) setFactBusy(false);
		}
	}, [modelId]);
	const loadHistory = useCallback(
		async (cursor: string | null) => {
			const scope = generation.current,
				request = ++historyRequest.current;
			historyCursor.current = cursor;
			setHistoryBusy(true);
			setHistoryFailure(null);
			try {
				const result = await getDefinitionPublications(modelId, cursor);
				if (scope === generation.current && request === historyRequest.current) setHistory(result);
			} catch (error) {
				if (scope === generation.current && request === historyRequest.current) {
					if (inaccessible(error)) setHistory(null);
					if ([401, 403].includes(statusOf(error))) {
						factRequest.current++;
						ruleRequest.current++;
						setFact(null);
						setRules(null);
						setFactBusy(false);
						setRulesBusy(false);
						setFactFailure(normalizeModelingRequestFailure(error, "定义发布状态访问受限。"));
					}
					setHistoryFailure(normalizeModelingRequestFailure(error, "定义发布记录读取失败，请重试。"));
				}
			} finally {
				if (scope === generation.current && request === historyRequest.current) setHistoryBusy(false);
			}
		},
		[modelId],
	);

	useEffect(() => {
		generation.current++;
		setFact(null);
		setHistory(null);
		setRules(null);
		setRulesFailure(null);
		setRulesBusy(false);
		setComment("");
		setNotice(null);
		setActionFailure(null);
		setSending(false);
		pending.current = null;
		sendingRef.current = false;
		void loadFact();
		void loadHistory(null);
		return () => {
			generation.current++;
		};
	}, [loadFact, loadHistory]);

	const checkRules = async () => {
		const scope = generation.current,
			request = ++ruleRequest.current;
		setRulesBusy(true);
		setRulesFailure(null);
		try {
			const result = await getDefinitionRules(modelId);
			if (scope === generation.current && request === ruleRequest.current) setRules(result);
		} catch (error) {
			if (scope === generation.current && request === ruleRequest.current) {
				setRules(null);
				setRulesFailure(normalizeModelingRequestFailure(error, "设计规则检查读取失败，请重试。"));
			}
		} finally {
			if (scope === generation.current && request === ruleRequest.current) setRulesBusy(false);
		}
	};

	const submit = async (operation: Operation) => {
		if (sendingRef.current || readOnly) return;
		const scope = generation.current;
		sendingRef.current = true;
		pending.current = operation;
		setSending(true);
		setActionFailure(null);
		setNotice(null);
		let result: DefinitionCommandResult;
		try {
			result =
				operation.kind === "publish"
					? await publishDefinition(modelId, operation.command)
					: await withdrawDefinition(modelId, operation.publicationId, operation.command);
		} catch (error) {
			if (scope !== generation.current) return;
			const status = statusOf(error),
				uncertain = status === 0 || status >= 500;
			pending.current = uncertain ? operation : null;
			setActionFailure({
				uncertain,
				failure: normalizeModelingRequestFailure(
					error,
					uncertain ? "定义操作结果尚未确认，请重新读取状态或重试原请求。" : "定义操作未提交，请核对原因后重试。",
				),
			});
			if ([401, 403, 404, 409].includes(status)) {
				void loadFact();
				void loadHistory(historyCursor.current);
			}
			return;
		} finally {
			if (scope === generation.current) {
				sendingRef.current = false;
				setSending(false);
			}
		}
		if (scope !== generation.current) return;
		factRequest.current++;
		setFact(result.currentFact);
		setFactFailure(null);
		pending.current = null;
		setNotice(
			result.replayed
				? `原${result.command.action === "PUBLISH" ? "发布" : "撤回"}请求已确认，当前状态以上方事实为准。`
				: result.command.action === "PUBLISH"
					? `已发布设计 r${result.command.definition.revision}。`
					: `已撤回设计 r${result.command.definition.revision} 的发布记录。`,
		);
		// Refresh failures have their own presentation and cannot turn a committed command into a failed operation.
		void loadFact();
		void loadHistory(operation.kind === "publish" ? null : historyCursor.current);
	};
	const blocked = readOnly || sending || pending.current !== null || factBusy || !!factFailure || !fact;
	const beginPublish = () => {
		if (blocked || pending.current || !fact?.canPublish) return;
		void submit({
			kind: "publish",
			command: {
				revision: fact.savedDefinition.revision,
				checksum: fact.savedDefinition.checksum,
				expectedEventId: fact.lastEventId,
				idempotencyKey: newModelingIdempotencyKey(),
				comment,
			},
		});
	};
	const beginWithdrawal = (row: DefinitionPublicationVersion) => {
		if (blocked || pending.current || historyBusy || historyFailure || !row.canWithdraw || !fact) return;
		void submit({
			kind: "withdraw",
			publicationId: row.publication.id,
			command: {
				expectedEventId: fact.lastEventId,
				idempotencyKey: newModelingIdempotencyKey(),
				comment,
			},
		});
	};
	const sameSaved =
		fact?.currentPublication?.model.revision === fact?.savedDefinition.revision &&
		fact?.currentPublication?.model.checksum === fact?.savedDefinition.checksum;
	const matchingRules =
		fact &&
		rules?.rules.revision === fact.savedDefinition.revision &&
		rules.rules.checksum === fact.savedDefinition.checksum;
	const columns: CompactColumns<DefinitionPublicationVersion> = [
		{
			title: "定义版本",
			key: "revision",
			render: (_, row) =>
				onOpenRevision ? (
					<Button type="link" onClick={() => onOpenRevision(row.publication.model.revision)}>
						r{row.publication.model.revision} · 查看设计
					</Button>
				) : (
					`r${row.publication.model.revision}`
				),
		},
		{ title: "定义发布状态", key: "state", render: (_, row) => (row.withdrawn ? "已撤回" : "已发布") },
		{
			title: "发布时间",
			key: "time",
			render: (_, row) => new Date(row.publication.publishedAt).toLocaleString("zh-CN", { hour12: false }),
		},
		{ title: "说明", key: "comment", render: (_, row) => row.publication.comment || "未填写" },
		{
			title: "操作",
			key: "actions",
			render: (_, row) =>
				row.withdrawn ? (
					"已撤回"
				) : (
					<Button
						disabled={blocked || historyBusy || !!historyFailure || !row.canWithdraw}
						onClick={() => beginWithdrawal(row)}
					>
						撤回 r{row.publication.model.revision}
					</Button>
				),
		},
	];
	return (
		<section aria-label="定义发布">
			<h3>定义发布</h3>
			<p>已发布定义可供结构部署和加工任务选择，数据运行结果单独记录。</p>
			<Button disabled={factBusy || sending} onClick={() => void loadFact()}>
				重新读取状态
			</Button>
			{readOnly ? <p>当前为历史修订视图。打开当前设计后可管理定义发布。</p> : null}
			{factBusy ? <RequestState kind="loading" title="正在读取定义发布状态" /> : null}
			{factFailure ? (
				<RequestState
					kind={factFailure.kind === "permission" ? "permission" : "error"}
					title="定义发布状态读取失败"
					description={factFailure.message}
					onRetry={factFailure.kind === "request" ? () => void loadFact() : undefined}
				/>
			) : null}
			{fact ? (
				<>
					<p>
						<strong>已保存设计：</strong>r{fact.savedDefinition.revision}　<strong>当前选中定义：</strong>
						{fact.currentPublication
							? `r${fact.currentPublication.model.revision}`
							: fact.state === "UNPUBLISHED"
								? "尚无独立定义发布记录"
								: "选中版本已撤回"}
					</p>
					<p>读取时间：{new Date(fact.observedAt).toLocaleString("zh-CN", { hour12: false })}</p>
					{fact.state === "WITHDRAWN" ? <p>其他发布记录按各自状态保留，可在下方核对。</p> : null}
					{sameSaved ? <p>当前已保存的设计已有选中的发布记录。</p> : null}
					<label>
						操作说明
						<textarea
							aria-label="定义发布操作说明"
							rows={2}
							maxLength={2000}
							value={comment}
							onChange={(event) => setComment(event.target.value)}
							disabled={readOnly || sending || pending.current !== null}
							style={{ display: "block", width: "100%", maxWidth: "100%" }}
						/>
					</label>
					<div style={{ display: "flex", flexWrap: "wrap", gap: 8, marginTop: 8 }}>
						<Button primary disabled={blocked || !fact.canPublish} onClick={beginPublish}>
							发布已保存设计 r{fact.savedDefinition.revision}
						</Button>
						<Button disabled={factBusy || sending || rulesBusy} onClick={() => void checkRules()}>
							检查定义规则
						</Button>
					</div>
					{!readOnly && !fact.canPublish && !sameSaved ? (
						<p>当前账号或模型状态不允许提交定义发布，请核对模型维护范围与发布职责。</p>
					) : null}
				</>
			) : null}
			{rulesBusy ? <RequestState kind="loading" title="正在检查定义规则" /> : null}
			{rulesFailure ? (
				<RequestState
					kind={rulesFailure.kind === "permission" ? "permission" : "error"}
					title="定义规则检查失败"
					description={rulesFailure.message}
					onRetry={rulesFailure.kind === "request" ? () => void checkRules() : undefined}
				/>
			) : null}
			{rules && !matchingRules ? (
				<output style={{ display: "block" }}>规则结果对应其他已保存修订，请重新读取状态并核对设计版本。</output>
			) : null}
			{rules && matchingRules ? (
				<section aria-label="定义规则结果">
					<p>
						r{rules.rules.revision}：
						{rules.rules.status === "READY" ? "定义规则检查通过，发布时继续核对引用和权限。" : "定义规则尚未通过。"}
					</p>
					{rules.rules.blockers.length ? (
						<ul>
							{rules.rules.blockers.map((blocker) => (
								<li key={blocker.code + blocker.field}>{blocker.message}</li>
							))}
						</ul>
					) : null}
				</section>
			) : null}
			{sending ? <RequestState kind="loading" title="正在提交定义操作" /> : null}
			{notice ? <output style={{ display: "block" }}>{notice}</output> : null}
			{actionFailure ? (
				<RequestState
					kind={actionFailure.failure.kind === "permission" ? "permission" : "error"}
					title={actionFailure.uncertain ? "定义操作结果待确认" : "定义操作未提交"}
					description={actionFailure.failure.message}
				/>
			) : null}
			{pending.current && actionFailure?.uncertain && !readOnly && fact ? (
				<Button
					disabled={sending || factBusy || !!factFailure}
					onClick={() => {
						const operation = pending.current;
						if (operation) void submit(operation);
					}}
				>
					重试原定义请求
				</Button>
			) : null}
			<h4>定义发布记录</h4>
			<p>撤回控制后续版本选择，已有任务保留原引用。</p>
			{historyBusy ? <RequestState kind="loading" title="正在读取定义发布记录" /> : null}
			{historyFailure ? (
				<RequestState
					kind={historyFailure.kind === "permission" ? "permission" : "error"}
					title="定义发布记录读取失败"
					description={historyFailure.message}
					onRetry={historyFailure.kind === "request" ? () => void loadHistory(historyCursor.current) : undefined}
				/>
			) : null}
			{history ? (
				<>
					{history.content.length ? (
						<CompactTable<DefinitionPublicationVersion>
							columns={columns}
							dataSource={history.content}
							rowKey={(row) => row.publication.id}
							pagination={false}
						/>
					) : (
						<RequestState kind="empty" title="本批暂无可查看的定义发布记录" />
					)}
					<div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
						<Button disabled={historyBusy || sending} onClick={() => void loadHistory(null)}>
							返回最新发布记录
						</Button>
						{history.nextBeforePublicationId ? (
							<Button
								disabled={historyBusy || sending}
								onClick={() => void loadHistory(history.nextBeforePublicationId)}
							>
								查看更早发布记录
							</Button>
						) : null}
					</div>
				</>
			) : null}
		</section>
	);
}
