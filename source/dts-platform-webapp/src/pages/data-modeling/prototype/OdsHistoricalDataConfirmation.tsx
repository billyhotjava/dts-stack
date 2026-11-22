import { useState } from "react";
import { confirmOdsData, inspectOdsTarget, type OdsPreparation } from "@/api/odsPreparationApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function OdsHistoricalDataConfirmation({
	modelId,
	name,
	canMaintain,
	compact = false,
	onConfirmed,
}: {
	modelId: string;
	name: string;
	canMaintain: boolean;
	compact?: boolean;
	onConfirmed: () => void;
}) {
	const [snapshot, setSnapshot] = useState<OdsPreparation | null>(null);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [completed, setCompleted] = useState(false);

	async function inspect() {
		setBusy(true);
		setError("");
		try {
			const current = await inspectOdsTarget(modelId);
			if (current.action === "REUSE" && current.dataState === "EXISTING_UNVERIFIED" && current.managed)
				setSnapshot(current);
			else setError("目标状态已变化，请刷新构建进度。");
		} catch (failure) {
			setError(normalizeModelingRequestFailure(failure, "读取历史数据目标失败。").message);
		} finally {
			setBusy(false);
		}
	}

	async function confirm() {
		if (!snapshot) return;
		setBusy(true);
		setError("");
		try {
			await confirmOdsData(modelId, snapshot.fingerprint);
		} catch (failure) {
			setSnapshot(null);
			setError(normalizeModelingRequestFailure(failure, "确认历史数据失败。").message);
			return;
		} finally {
			setBusy(false);
		}
		setCompleted(true);
		onConfirmed();
	}

	return (
		<section
			aria-label={name + "历史数据确认"}
			className={`dmx-build-history-item${compact ? " dmx-build-history-item--compact" : ""}`}
		>
			<div className="dmx-build-history-item__row">
				<div className="dmx-build-history-item__text">
					<p className="dmx-build-history-item__title">
						<strong>{name}</strong> · {completed ? "历史数据已确认" : "原表已复用 · 历史数据待确认"}
					</p>
					{snapshot && !completed && (
						<p className="dmx-build-history-item__detail">
							{[snapshot.databaseName, snapshot.schemaName, snapshot.tableName].join(".")} 的现有数据将供下游模型使用。
						</p>
					)}
				</div>
				{!completed && (
					<Button disabled={!canMaintain || busy} onClick={() => void (snapshot ? confirm() : inspect())}>
						{snapshot ? "确认使用此表的历史数据" : "核对历史数据"}
					</Button>
				)}
			</div>
			{error && (
				<p className="dmx-build-history-item__error" role="alert">
					{error}
				</p>
			)}
		</section>
	);
}
