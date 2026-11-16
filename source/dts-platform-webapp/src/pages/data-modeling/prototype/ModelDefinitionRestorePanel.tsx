import { Input } from "antd";
import { useCallback, useEffect, useId, useRef, useState } from "react";
import {
	getModelDefinitionRestoreSource,
	type ModelDefinitionRestoreProvenance,
	type ModelDefinitionRestoreResult,
	type RestoreModelDefinitionCommand,
	restoreModelDefinition,
} from "@/api/modelDefinitionRestoreApi";
import type { ModelRevisionSummary } from "@/api/modelRevisionHistoryApi";
import { getModelSpec } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelDefinitionRestorePanel({
	modelId,
	source,
	blockedReason,
	onCreated,
	onBack,
	onOpenRevision,
	onOpenCurrent,
	onSendingChange,
}: {
	modelId: string;
	source: ModelRevisionSummary;
	blockedReason?: string;
	onCreated: () => void;
	onBack: () => void;
	onOpenRevision?: (revision: number) => void;
	onOpenCurrent?: () => void;
	onSendingChange?: (sending: boolean) => void;
}) {
	const commentId = useId();
	const [head, setHead] = useState<ModelSpecView | null>(null);
	const [loading, setLoading] = useState(false);
	const [headError, setHeadError] = useState("");
	const [commandError, setCommandError] = useState("");
	const [comment, setComment] = useState("");
	const [sending, setSending] = useState(false);
	const [uncertain, setUncertain] = useState<RestoreModelDefinitionCommand | null>(null);
	const [result, setResult] = useState<ModelDefinitionRestoreResult | null>(null);
	const [checking, setChecking] = useState(false);
	const [verification, setVerification] = useState("");
	const [observed, setObserved] = useState<ModelDefinitionRestoreProvenance | null>(null);
	const generation = useRef(0),
		headRequest = useRef(0),
		sendingRef = useRef(false),
		checkingRef = useRef(false);
	const readHead = useCallback(async () => {
		const owner = generation.current,
			request = ++headRequest.current;
		setLoading(true);
		setHead(null);
		setHeadError("");
		try {
			const value = await getModelSpec(modelId);
			if (owner === generation.current && request === headRequest.current) setHead(value);
		} catch (error) {
			if (owner === generation.current && request === headRequest.current)
				setHeadError(normalizeModelingRequestFailure(error, "当前设计读取失败，请重试。").message);
		} finally {
			if (owner === generation.current && request === headRequest.current) setLoading(false);
		}
	}, [modelId]);
	// biome-ignore lint/correctness/useExhaustiveDependencies: The selected immutable source is part of the request identity and resets pending state.
	useEffect(() => {
		generation.current++;
		sendingRef.current = false;
		checkingRef.current = false;
		setComment("");
		setCommandError("");
		setUncertain(null);
		setResult(null);
		setVerification("");
		setObserved(null);
		setSending(false);
		setChecking(false);
		void readHead();
		return () => {
			generation.current++;
		};
	}, [readHead, source.revision, source.checksum]);
	useEffect(() => {
		onSendingChange?.(sending);
		return () => onSendingChange?.(false);
	}, [sending, onSendingChange]);

	const unsupported = Boolean(head && !["DRAFT", "PUBLISHED", "WITHDRAWN"].includes(head.status));
	const invalidOrder = head && (source.revision > head.revision || head.revision >= 2147483647);
	const disabled = Boolean(
		blockedReason || !head || unsupported || invalidOrder || loading || sending || uncertain || result,
	);
	const create = async () => {
		if (disabled || !head || sendingRef.current) return;
		const owner = generation.current;
		const command: RestoreModelDefinitionCommand = {
			sourceChecksum: source.checksum,
			expectedRevision: head.revision,
			expectedChecksum: head.checksum,
			comment,
		};
		sendingRef.current = true;
		setSending(true);
		setCommandError("");
		setVerification("");
		setObserved(null);
		let receipt: ModelDefinitionRestoreResult;
		try {
			receipt = await restoreModelDefinition(modelId, source.revision, command);
		} catch (error) {
			if (owner !== generation.current) return;
			const status = Number((error as { response?: { status?: number } })?.response?.status || 0);
			const known = [400, 401, 403, 404, 409, 422].includes(status);
			setCommandError(normalizeModelingRequestFailure(error, known ? "未创建新草稿。" : "创建结果待确认。").message);
			if (!known) setUncertain(command);
			if (status === 401 || status === 403 || status === 404) setHead(null);
			if (status === 409) void readHead();
			return;
		} finally {
			if (owner === generation.current) {
				sendingRef.current = false;
				setSending(false);
			}
		}
		if (owner !== generation.current) return;
		setResult(receipt);
		// Refresh callbacks run after the committed receipt has been recorded.
		onCreated();
	};
	const verify = async () => {
		if (!uncertain || checkingRef.current) return;
		const owner = generation.current;
		checkingRef.current = true;
		setChecking(true);
		setVerification("");
		setObserved(null);
		try {
			const record = await getModelDefinitionRestoreSource(modelId, uncertain.expectedRevision + 1);
			if (owner !== generation.current) return;
			if (!record) setVerification("该版本没有独立的恢复来源记录，仍需核对版本记录后再决定下一步。");
			else if (record.sourceRevision !== source.revision || record.sourceChecksum !== source.checksum)
				setVerification("记录的来源与本次选择不同，不能据此确认本次创建结果。");
			else {
				setObserved(record);
				setVerification("请结合操作人、时间和说明核对；此记录不能单独证明原请求已执行。");
			}
		} catch (error) {
			if (owner !== generation.current) return;
			const status = Number((error as { response?: { status?: number } })?.response?.status || 0);
			setVerification(
				status === 404
					? "目标版本不存在或不可访问，尚无法确认创建结果。"
					: normalizeModelingRequestFailure(error, "恢复来源读取失败，尚无法确认创建结果。").message,
			);
			if (status === 401 || status === 403) setHead(null);
		} finally {
			if (owner === generation.current) {
				checkingRef.current = false;
				setChecking(false);
			}
		}
	};
	return (
		<section aria-label="基于历史版本创建草稿">
			<h4>基于历史版本创建草稿</h4>
			<p>复制所选版本的模型字段、粒度、引用和说明，生成新的设计版本。加工配置、来源映射和项目文件需另行确认。</p>
			<p title={source.checksum}>
				来源设计：r{source.revision} · {source.checksum.slice(0, 12)}
			</p>
			{head ? (
				<p title={head.checksum}>
					当前设计：r{head.revision} · {head.checksum.slice(0, 12)}
				</p>
			) : null}
			<p>已有定义发布、表结构、任务和数据仍保留各自选定的版本。创建后请打开当前设计继续检查。</p>
			{loading ? <RequestState kind="loading" title="正在读取当前设计" /> : null}
			{headError ? <RequestState kind="error" title="当前设计读取失败" description={headError} /> : null}
			{blockedReason ? <p>{blockedReason}</p> : null}
			{unsupported ? <p>当前设计状态暂不支持创建恢复草稿，请先核对设计状态。</p> : null}
			{invalidOrder ? <p>所选版本或当前版本不满足恢复条件，请重新读取版本记录。</p> : null}
			<label htmlFor={commentId}>
				恢复说明
				<Input.TextArea
					id={commentId}
					rows={3}
					style={{ display: "block", width: "100%", marginTop: 6 }}
					maxLength={2000}
					value={comment}
					disabled={sending || Boolean(uncertain || result)}
					onChange={(event) => setComment(event.target.value)}
				/>
			</label>
			{commandError ? (
				<RequestState kind="error" title={uncertain ? "创建结果待确认" : "未创建新草稿"} description={commandError} />
			) : null}
			{uncertain ? (
				<p>
					已保留来源 r{source.revision} 和原当前版本 r{uncertain.expectedRevision}
					。请先核对创建结果；重新选择版本需再次确认。关闭此窗口不会取消已发送的请求。
				</p>
			) : null}
			{result ? (
				<output>
					已创建草稿 r{result.modelSpec.revision}，来源 r{result.restoredFrom.sourceRevision}。
				</output>
			) : null}
			{observed ? (
				<p>
					已读取到 r{observed.revision} 的恢复记录，来源 r{observed.sourceRevision} · 操作人：{observed.actorId} ·{" "}
					{new Date(observed.createdAt).toLocaleString("zh-CN")} · {observed.comment || "无说明"}
				</p>
			) : null}
			{verification ? <output>{verification}</output> : null}
			<div style={{ display: "flex", flexWrap: "wrap", gap: 8, marginTop: 8 }}>
				<Button primary disabled={disabled} onClick={() => void create()}>
					确认创建新草稿
				</Button>
				<Button disabled={sending || checking || loading} onClick={() => void readHead()}>
					重新读取当前设计
				</Button>
				{uncertain ? (
					<Button disabled={checking || sending} onClick={() => void verify()}>
						核对创建结果
					</Button>
				) : null}
				{result && onOpenRevision ? (
					<Button onClick={() => onOpenRevision(result.modelSpec.revision)}>
						查看新建版本 r{result.modelSpec.revision}
					</Button>
				) : null}
				{(result || observed) && onOpenCurrent ? <Button onClick={onOpenCurrent}>打开当前设计</Button> : null}
				<Button disabled={sending} onClick={onBack}>
					返回版本记录
				</Button>
			</div>
		</section>
	);
}
