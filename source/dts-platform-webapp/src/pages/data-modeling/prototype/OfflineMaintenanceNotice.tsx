import { Modal } from "antd";
import { useState } from "react";
import {
	type ImplementationMaintainer,
	transferImplementationToPlatform,
} from "@/api/modelImplementationTransitionApi";
import { Button } from "./PrototypePrimitives";

/**
 * Displays non-blocking provenance guidance for models imported from an offline dbt package.
 * Online SQL editing is directly enabled: committing processing changes automatically transitions
 * the model to platform maintenance (audited), and operators may also explicitly transfer immediately.
 */
export function OfflineMaintenanceNotice({
	modelSpecId,
	maintainedBy,
	canMaintain,
	onTransferred,
}: {
	modelSpecId: string;
	maintainedBy?: ImplementationMaintainer;
	canMaintain: boolean;
	onTransferred?: () => void;
}) {
	const [transferred, setTransferred] = useState(false);
	const [modalOpen, setModalOpen] = useState(false);
	const [reason, setReason] = useState("转为平台在线维护模型加工逻辑");
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");

	if (maintainedBy !== "OFFLINE_DBT") return null;
	if (transferred) {
		return (
			<output className="dmx-provenance-banner dmx-provenance-banner--transferred">
				<span className="dmx-provenance-banner__badge">平台维护</span>
				<span>已转为平台在线维护；后续重新导入同名 dbt 模型时将自动识别冲突，默认不覆盖平台修改。</span>
			</output>
		);
	}

	const confirmTransfer = async () => {
		const trimmed = reason.trim();
		if (!trimmed) {
			setFailure("请填写转换原因（将记录审计日志）。");
			return;
		}
		setBusy(true);
		setFailure("");
		try {
			await transferImplementationToPlatform(modelSpecId, trimmed);
			setTransferred(true);
			setModalOpen(false);
			onTransferred?.();
		} catch {
			setFailure("转为平台维护失败，请刷新后重试。");
		} finally {
			setBusy(false);
		}
	};

	return (
		<>
			<output className="dmx-provenance-banner">
				<span className="dmx-provenance-banner__badge">dbt 工程导入</span>
				<span className="dmx-provenance-banner__text">
					当前 SQL 导入自离线 dbt
					工程，您可直接在下方在线编辑；提交加工配置后将自动转为平台维护（后续重新导入同名包时自动提示冲突保护）。
				</span>
				{canMaintain ? (
					<Button
						type="link"
						disabled={busy}
						onClick={() => {
							setFailure("");
							setModalOpen(true);
						}}
					>
						立即转为平台维护
					</Button>
				) : null}
			</output>
			<Modal
				open={modalOpen}
				title="转为平台维护"
				onCancel={() => !busy && setModalOpen(false)}
				onOk={() => void confirmTransfer()}
				okText={busy ? "转换中…" : "确认转换"}
				cancelText="取消"
				okButtonProps={{ disabled: busy || !reason.trim() }}
				destroyOnClose
			>
				<div style={{ display: "grid", gap: 10 }}>
					<p style={{ margin: 0, color: "#475569", fontSize: 13, lineHeight: 1.6 }}>
						转为平台维护后，平台可直接维护该模型的字段结构与 SQL 逻辑；后续若再次导入包含该模型的离线 dbt
						包，将自动标记为冲突而不会静默覆盖。
					</p>
					<label style={{ display: "grid", gap: 6, fontSize: 13 }}>
						<span>转换原因（审计留痕）</span>
						<textarea
							aria-label="转为平台维护原因"
							rows={3}
							maxLength={500}
							value={reason}
							onChange={(event) => {
								setReason(event.target.value);
								setFailure("");
							}}
							style={{
								width: "100%",
								padding: "8px 10px",
								border: "1px solid #cbd5e1",
								borderRadius: 6,
								font: "inherit",
								resize: "vertical",
							}}
						/>
					</label>
					{failure ? (
						<p role="alert" style={{ margin: 0, color: "#cf3f3f", fontSize: 12 }}>
							{failure}
						</p>
					) : null}
				</div>
			</Modal>
		</>
	);
}
