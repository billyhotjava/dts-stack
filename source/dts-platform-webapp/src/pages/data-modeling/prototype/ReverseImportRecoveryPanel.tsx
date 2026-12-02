import { useRef, useState } from "react";
import { Button } from "./PrototypePrimitives";
import {
	executeArchivedImportRecovery,
	prepareArchivedImportRecovery,
	type ArchivedImportRecovery,
} from "./services/modelImportRecovery";

export function ReverseImportRecoveryPanel({
	planId,
	projectKey,
	disabled,
	onReset,
	onBusy,
}: {
	planId: string;
	projectKey: string;
	disabled: boolean;
	onReset: () => void;
	onBusy: (busy: boolean) => void;
}) {
	const [prepared, setPrepared] = useState<ArchivedImportRecovery | null>(null);
	const [busy, setBusy] = useState(false);
	const [confirmed, setConfirmed] = useState(false);
	const [message, setMessage] = useState("");
	const operationId = useRef("");
	async function check() {
		setBusy(true);
		setMessage("");
		setPrepared(null);
		setConfirmed(false);
		try {
			setPrepared(await prepareArchivedImportRecovery(planId, projectKey));
		} catch (error) {
			setMessage(error instanceof Error ? error.message : "重新导入条件检查失败，请重试。");
		} finally {
			setBusy(false);
		}
	}
	async function recover() {
		if (!prepared || !confirmed || prepared.blockers.length) return;
		setBusy(true);
		onBusy(true);
		setMessage("");
		operationId.current ||= `${Date.now()}-${Math.random().toString(36).slice(2)}`;
		try {
			await executeArchivedImportRecovery(planId, projectKey, prepared.scope.scopeChecksum, operationId.current);
			onReset();
		} catch (error) {
			setMessage(error instanceof Error ? error.message : "重新导入准备未完成，请重新检查。");
		} finally {
			setBusy(false);
			onBusy(false);
		}
	}
	return (
		<section className="dmx-reverse-readiness" aria-label="删除模型后重新导入">
			<strong>删除模型后重新导入</strong>
			<Button
				disabled={disabled || busy}
				onClick={() => void check()}
				title="退役本次导入范围的模型，保留运行历史和数仓数据"
			>
				{busy ? "处理中…" : "检查重新导入条件"}
			</Button>
			{message ? <p role="alert">{message}</p> : null}
			{prepared ? (
				<>
					<p>将退役 {prepared.scope.items.length} 个模型。共享任务保留其余成员，运行、发布记录和数仓数据保留。</p>
					{prepared.blockers.length ? (
						<ul>
							{prepared.blockers.map((blocker) => (
								<li key={blocker}>{blocker}</li>
							))}
						</ul>
					) : (
						<>
							<label>
								<input
									type="checkbox"
									checked={confirmed}
									disabled={disabled || busy}
									onChange={(event) => setConfirmed(event.target.checked)}
								/>
								确认退役上述模型并调整关联任务范围
							</label>
							<Button disabled={disabled || busy || !confirmed} onClick={() => void recover()}>
								准备重新导入
							</Button>
						</>
					)}
				</>
			) : null}
		</section>
	);
}
