import { useState } from "react";
import { type ImplementationMaintainer, transferImplementationToPlatform } from "@/api/modelImplementationTransitionApi";
import { Button } from "./PrototypePrimitives";

/**
 * S106 F2-T04 (Q1 = A): a model imported from an offline dbt package keeps its SQL in that package. The server
 * already withholds code-editing actions for it; this notice explains why and offers the one-way, audited
 * transfer to platform maintenance.
 */
export function OfflineMaintenanceNotice({
	modelSpecId,
	maintainedBy,
	canMaintain,
}: {
	modelSpecId: string;
	maintainedBy?: ImplementationMaintainer;
	canMaintain: boolean;
}) {
	const [transferred, setTransferred] = useState(false);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");

	if (maintainedBy !== "OFFLINE_DBT") return null;
	if (transferred) {
		return (
			<div className="dmx-capability-note" role="status">
				已转为平台维护。重新打开代码视图后即可编辑加工逻辑；后续导入该模型将显示为冲突，默认不覆盖。
			</div>
		);
	}

	const transfer = async () => {
		const reason = window.prompt("请填写转为平台维护的原因（将记录审计）：")?.trim();
		if (!reason) return;
		if (!window.confirm("转为平台维护后，后续导入该模型将显示为冲突、默认不覆盖。确认转换？")) return;
		setBusy(true);
		setFailure("");
		try {
			await transferImplementationToPlatform(modelSpecId, reason);
			setTransferred(true);
		} catch {
			setFailure("转为平台维护失败，请刷新后重试。");
		} finally {
			setBusy(false);
		}
	};

	return (
		<div className="dmx-capability-note" role="status">
			该模型由离线 dbt 工程维护：加工逻辑（SQL、字段定义、依赖）请在工程中修改后重新导入，平台内只能修改业务与治理信息。
			{canMaintain ? (
				<Button disabled={busy} onClick={() => void transfer()}>
					{busy ? "转换中…" : "转为平台维护"}
				</Button>
			) : null}
			{failure ? <span role="alert">{failure}</span> : null}
		</div>
	);
}
