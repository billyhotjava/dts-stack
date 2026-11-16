import { useEffect, useRef, useState } from "react";
import {
	confirmModelStructureOwnership,
	type ModelStructureChangePlan,
	type ModelStructurePlanRequest,
} from "@/api/modelStructureChangePlanApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelStructureOwnershipAction({
	plan,
	entry,
	request,
	onConfirmed,
}: {
	plan: ModelStructureChangePlan;
	entry: ModelStructureChangePlan["entries"][number];
	request: ModelStructurePlanRequest;
	onConfirmed: (confirmationId: string) => void;
}) {
	const [comment, setComment] = useState("");
	const [acknowledged, setAcknowledged] = useState(false);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");
	const receipt = useRef<{ payload: string; key: string } | null>(null);
	const mounted = useRef(true);
	useEffect(() => {
		mounted.current = true;
		return () => {
			mounted.current = false;
		};
	}, []);
	const confirm = async () => {
		if (busy || !acknowledged || comment.trim().length < 5) return;
		if (Date.parse(plan.expiresAt) <= Date.now()) {
			setFailure("计划已过期，请重新预览结构差异。");
			return;
		}
		const data = {
			modelSpecId: entry.definition.modelSpecId,
			preview: request,
			expectedPlanChecksum: plan.checksum,
			comment: comment.trim(),
			ownershipConfirmed: true as const,
		};
		const payload = JSON.stringify(data);
		if (receipt.current?.payload !== payload) receipt.current = { payload, key: crypto.randomUUID() };
		setBusy(true);
		setFailure("");
		let confirmation: string;
		try {
			const result = await confirmModelStructureOwnership(plan.planId, {
				...data,
				idempotencyKey: receipt.current.key,
			});
			confirmation = result.confirmationId;
		} catch (error) {
			if (mounted.current)
				setFailure(normalizeModelingRequestFailure(error, "归属确认失败，请核对当前结构后重试。").message);
			return;
		} finally {
			if (mounted.current) setBusy(false);
		}
		if (mounted.current) onConfirmed(confirmation);
	};
	return (
		<fieldset disabled={busy}>
			<legend>确认历史目标归属</legend>
			<p>仅补齐历史记录中的物理身份。确认前请核对实际数据源、数据库、表和维护责任。</p>
			<p>
				数据源 {entry.target.dataSourceId} · 对象编号 {entry.target.objectId ?? "未知"}
			</p>
			<label style={{ display: "block" }}>
				确认依据{" "}
				<textarea
					aria-label="归属确认依据"
					style={{ display: "block", width: "100%", maxWidth: 520, boxSizing: "border-box" }}
					value={comment}
					maxLength={500}
					onChange={(event) => setComment(event.target.value)}
				/>
			</label>
			<label style={{ display: "flex", alignItems: "flex-start", gap: 8 }}>
				<input
					type="checkbox"
					style={{ width: "auto", marginTop: 4 }}
					checked={acknowledged}
					onChange={(event) => setAcknowledged(event.target.checked)}
				/>
				<span>已核对该目标由本模型维护，并同意记录本次确认依据</span>
			</label>
			<Button disabled={busy || !acknowledged || comment.trim().length < 5} onClick={() => void confirm()}>
				{busy ? "正在确认…" : "记录归属确认"}
			</Button>
			{failure ? <p role="alert">{failure}</p> : null}
		</fieldset>
	);
}
